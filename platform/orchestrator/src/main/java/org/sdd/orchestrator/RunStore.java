package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.sdd.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Сохраняет каждую принятую версию и историю; внешние вызовы не держат транзакцию. */
@Repository
public class RunStore {
    /** Клиент SQL. */
    private final JdbcTemplate jdbc;
    /** Транзакционная установка области доступа. */
    private final TransactionTemplate tx;
    /** Сериализация состояния. */
    private final ObjectMapper mapper;

    /** Проверяет непривилегированную роль и обязательный RLS. */
    public RunStore(JdbcTemplate jdbc, PlatformTransactionManager manager,ObjectMapper mapper) {
        this.jdbc=jdbc;
        this.tx=new TransactionTemplate(manager);
        this.tx.setTimeout(15);
        this.mapper=mapper;
        Boolean safe=jdbc.queryForObject("""
            SELECT NOT (rolsuper OR rolbypassrls) FROM pg_roles WHERE rolname=current_user
            """,Boolean.class);
        Integer table=jdbc.queryForObject("""
            SELECT count(*)::int FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname='orchestration' AND c.relname IN ('run','transition','workspace_note') AND c.relrowsecurity AND c.relforcerowsecurity
              AND c.relowner <> (SELECT oid FROM pg_roles WHERE rolname=current_user)
            """,Integer.class);
        if (!Boolean.TRUE.equals(safe) || !Integer.valueOf(3).equals(table))
            throw new IllegalStateException("Restricted orchestration schema required");
    }

    /** Область действует только до окончания транзакции. */
    private <T> T scoped(String scope,Supplier<T> action) {
        return tx.execute(status->{
            jdbc.queryForObject("SELECT set_config('sdd.scope', ?, true)",String.class,scope);
            return action.get();
        });
    }

    /** Сохраняет новую историю. */
    public void insert(String scope,Workflow.Run run) {
        scoped(scope,()->{
            jdbc.update("INSERT INTO orchestration.run(scope,id,version,status,state) VALUES (?,?,?,?,CAST(? AS jsonb))",
                    scope,run.id(),run.version(),run.status().name(),encode(run));
            record(scope,run);
            return null;
        });
    }

    /** Получает только запись разрешённой области. */
    public Workflow.Run get(String scope,UUID id) {
        return scoped(scope,()->{
            List<String> rows=jdbc.query("SELECT state::text FROM orchestration.run WHERE scope=? AND id=?",
                    (rs,i)->rs.getString(1),scope,id);
            if(rows.isEmpty()) throw new ApiError(HttpStatus.NOT_FOUND,"run-not-found");
            return decode(rows.getFirst());
        });
    }

    /** Строка рабочего стола: только безопасные метаданные, без содержимого истории или результатов. */
    public record Row(UUID id,String storyId,String service,int version,String status,int step,int attempts,String updatedAt) {}
    /** Страница списка и фактические количества по всей разрешённой области. */
    public record Page(List<Row> rows,Map<String,Long> counts,boolean hasNext,int offset) {}
    /** Неизменяемое замечание по точному черновику; не является формальным согласованием. */
    public record Note(UUID id,String stepId,int attempt,String sha256,Integer line,String author,String body,String createdAt) {}

    /** Список последних историй без загрузки больших JSONB-материалов в память приложения. */
    public Page page(String scope,int offset,int limit,String status) {
        return scoped(scope,()->{
            Map<String,Long> counts=new LinkedHashMap<>();
            jdbc.query("SELECT status,count(*) FROM orchestration.run WHERE scope=? GROUP BY status",
                (org.springframework.jdbc.core.RowCallbackHandler) rs->counts.put(rs.getString(1),rs.getLong(2)),scope);
            List<Row> rows=jdbc.query("""
              SELECT id,state->>'storyId',state->>'service',version,status,(state->>'step')::int,
                (state->>'attempts')::int,updated_at
              FROM orchestration.run WHERE scope=? AND (?='ALL' OR status=?)
              ORDER BY updated_at DESC,id LIMIT ? OFFSET ?
              """,(rs,i)->new Row(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),
                    rs.getInt(4),rs.getString(5),rs.getInt(6),rs.getInt(7),
                    rs.getTimestamp(8).toInstant().toString()),scope,status,status,limit+1,offset);
            return new Page(List.copyOf(rows.subList(0,Math.min(rows.size(),limit))),Map.copyOf(counts),rows.size()>limit,offset);
        });
    }

    /** Возвращает замечания только для истории разрешённой области. */
    public List<Note> notes(String scope,UUID runId) {
        return scoped(scope,()->jdbc.query("""
          SELECT id,step_id,attempt,draft_sha256,line_number,author,body,created_at
          FROM orchestration.workspace_note WHERE scope=? AND run_id=? ORDER BY created_at,id
          """,(rs,i)->new Note(rs.getObject(1,UUID.class),rs.getString(2),rs.getInt(3),rs.getString(4),
            rs.getObject(5,Integer.class),rs.getString(6),rs.getString(7),rs.getTimestamp(8).toInstant().toString()),scope,runId));
    }

    /** Сохраняет замечание лишь к актуальному черновику в ожидаемой версии процесса.
     * Блокировка строки сериализует запись с переходами и ограничивает количество замечаний.
     */
    public Note addNote(String scope,UUID runId,int expectedVersion,String step,int attempt,String sha,
                        Integer line,String author,String body) {
        return scoped(scope,()->{
            List<String> rows=jdbc.query("SELECT state::text FROM orchestration.run WHERE scope=? AND id=? FOR UPDATE",
                (rs,i)->rs.getString(1),scope,runId);
            if(rows.isEmpty()) throw new ApiError(HttpStatus.NOT_FOUND,"run-not-found");
            Workflow.Run run=decode(rows.getFirst());
            if(run.version()!=expectedVersion) throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
            Workflow.Draft draft=run.current().stream().filter(d->d.stepId().equals(step) && d.attempt()==attempt
                && d.sha256().equals(sha)).findFirst().orElseThrow(()->new ApiError(HttpStatus.CONFLICT,"draft-changed"));
            if(line!=null && line>draft.content().split("\\R",-1).length) throw ApiError.invalid("invalid-line");
            Long count=jdbc.queryForObject("SELECT count(*) FROM orchestration.workspace_note WHERE scope=? AND run_id=?",
                Long.class,scope,runId);
            if(count==null || count>=100) throw ApiError.unavailable("note-limit");
            UUID id=UUID.randomUUID();
            return jdbc.queryForObject("""
              INSERT INTO orchestration.workspace_note(scope,run_id,id,step_id,attempt,draft_sha256,line_number,author,body)
              VALUES (?,?,?,?,?,?,?,?,?) RETURNING id,step_id,attempt,draft_sha256,line_number,author,body,created_at
              """,(rs,i)->new Note(rs.getObject(1,UUID.class),rs.getString(2),rs.getInt(3),rs.getString(4),
                rs.getObject(5,Integer.class),rs.getString(6),rs.getString(7),rs.getTimestamp(8).toInstant().toString()),
                scope,runId,id,step,attempt,sha,line,author,body);
        });
    }

    /** Блокировка инженерного снимка для согласований и изменений этапа в одной транзакции. */
    public Workflow.Run lock(String scope,UUID id) {
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Transaction required");
        return scoped(scope,()->{
            List<String> rows=jdbc.query("SELECT state::text FROM orchestration.run WHERE scope=? AND id=? FOR UPDATE",
                (r,i)->r.getString(1),scope,id);
            if(rows.isEmpty())throw new ApiError(HttpStatus.NOT_FOUND,"run-not-found");
            return decode(rows.getFirst());
        });
    }

    /** Выбирает одну готовую историю; захват происходит отдельным сравнением версии. */
    public Workflow.Run next(String scope,String workflowDigest) {
        return scoped(scope,()->{
            List<String> rows=jdbc.query("""
              SELECT state::text FROM orchestration.run WHERE scope=? AND status='READY' AND state->>'workflowSha256'=?
              ORDER BY updated_at,id LIMIT 1
              """,(rs,i)->rs.getString(1),scope,workflowDigest);
            return rows.isEmpty()?null:decode(rows.getFirst());
        });
    }

    /** Поздний результат не может перезаписать более новую версию. */
    public boolean replace(String scope,Workflow.Run old,Workflow.Run next) {
        if(!old.id().equals(next.id()) || next.version()!=old.version()+1)
            throw new IllegalArgumentException("Invalid transition revision");
        return Boolean.TRUE.equals(scoped(scope,()->{
            boolean changed=jdbc.update("""
             UPDATE orchestration.run SET version=?,status=?,state=CAST(? AS jsonb),updated_at=now()
             WHERE scope=? AND id=? AND version=? AND status=?
             """,next.version(),next.status().name(),encode(next),scope,old.id(),old.version(),old.status().name())==1;
            if(changed) record(scope,next);
            return changed;
        }));
    }

    /** Добавляет неизменяемую запись перехода в той же транзакции. */
    private void record(String scope,Workflow.Run run) {
        jdbc.update("""
          INSERT INTO orchestration.transition(scope,run_id,version,status,step,attempts,reason)
          VALUES (?,?,?,?,?,?,?)
          """,scope,run.id(),run.version(),run.status().name(),run.step(),run.attempts(),run.failure());
    }

    /** Сериализует без записи содержимого в журнал. */
    private String encode(Workflow.Run run) {
        try { return mapper.writeValueAsString(run); }
        catch(Exception error) { throw new IllegalStateException("Invalid workflow state"); }
    }

    /** Восстанавливает точное состояние после перезапуска. */
    private Workflow.Run decode(String json) {
        try { return mapper.readValue(json,Workflow.Run.class); }
        catch(Exception error) { throw new IllegalStateException("Invalid stored workflow state"); }
    }
}
