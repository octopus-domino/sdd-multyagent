package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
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
            WHERE n.nspname='orchestration' AND c.relname IN ('run','transition') AND c.relrowsecurity AND c.relforcerowsecurity
              AND c.relowner <> (SELECT oid FROM pg_roles WHERE rolname=current_user)
            """,Integer.class);
        if (!Boolean.TRUE.equals(safe) || !Integer.valueOf(2).equals(table))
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

    /** Выбирает одну готовую историю; захват происходит отдельным сравнением версии. */
    public Workflow.Run next(String scope) {
        return scoped(scope,()->{
            List<String> rows=jdbc.query("""
              SELECT state::text FROM orchestration.run WHERE scope=? AND status='READY'
              ORDER BY updated_at,id LIMIT 1
              """,(rs,i)->rs.getString(1),scope);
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
