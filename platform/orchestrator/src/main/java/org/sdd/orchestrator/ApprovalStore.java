package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.sdd.orchestrator.ApprovalState.*;

/** PostgreSQL, RLS и оптимистическая версия; запись выполняется в общей транзакции с Flowable. */
@Repository
public class ApprovalStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    /** Не допускает запуск на привилегированной роли или без обязательного RLS. */
    public ApprovalStore(JdbcTemplate jdbc,ObjectMapper mapper) {
        this.jdbc=jdbc;this.mapper=mapper;
        Integer tables=jdbc.queryForObject("""
            SELECT count(*)::int FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname='orchestration' AND c.relname IN ('approval_policy','approval_active','approval_state','approval_event')
             AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner<>(SELECT oid FROM pg_roles WHERE rolname=current_user)
            """,Integer.class);
        if(!Integer.valueOf(4).equals(tables))throw new IllegalStateException("Approval schema with forced RLS required");
    }
    /** Область RLS должна существовать исключительно в транзакции. */
    public void scope(String scope) {
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("Transaction required");
        jdbc.queryForObject("SELECT set_config('sdd.scope',?,true)",String.class,scope);
    }
    /** Блокирует указатель публикации. */
    public UUID lockActive(String scope) {
        jdbc.update("INSERT INTO orchestration.approval_active(scope) VALUES (?) ON CONFLICT DO NOTHING",scope);
        return jdbc.queryForObject("SELECT policy_id FROM orchestration.approval_active WHERE scope=? FOR UPDATE",UUID.class,scope);
    }
    /** Активная политика без изменения. */
    public UUID active(String scope) {
        List<UUID> rows=jdbc.query("SELECT policy_id FROM orchestration.approval_active WHERE scope=?",(r,i)->r.getObject(1,UUID.class),scope);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** Создаёт новую неизменяемую редакцию и меняет только указатель. */
    public void publish(String scope,Policy policy,String dmn,String parallel,String sequential) {
        jdbc.update("INSERT INTO orchestration.approval_policy(scope,id,version,config,sha256,author,dmn_xml,parallel_xml,sequential_xml) VALUES (?,?,?,CAST(? AS jsonb),?,?,?,?,?)",
                scope,policy.id(),policy.version(),json(policy.config()),policy.sha256(),policy.author(),dmn,parallel,sequential);
        jdbc.update("UPDATE orchestration.approval_active SET policy_id=? WHERE scope=?",policy.id(),scope);
    }
    /** Версии политики не редактируются. */
    public Policy policy(String scope,UUID id) {
        List<Policy> rows=jdbc.query("""
            SELECT id,version,sha256,config::text,author,created_at FROM orchestration.approval_policy WHERE scope=? AND id=?
            """,(r,i)->new Policy(r.getObject(1,UUID.class),r.getInt(2),r.getString(3),
            parse(r.getString(4),ApprovalPolicy.Config.class),r.getString(5),r.getTimestamp(6).toInstant().toString()),scope,id);
        if(rows.isEmpty())throw new ApiError(HttpStatus.NOT_FOUND,"approval-policy-not-found");
        return rows.getFirst();
    }
    /** Хранит именно опубликованные определения, а не заново сгенерированные XML. */
    public record Definitions(String dmn,String parallelBpmn,String sequentialBpmn) {}
    public Definitions definitions(String scope,UUID id) {
        return jdbc.queryForObject("SELECT dmn_xml,parallel_xml,sequential_xml FROM orchestration.approval_policy WHERE scope=? AND id=?",
            (r,i)->new Definitions(r.getString(1),r.getString(2),r.getString(3)),scope,id);
    }
    /** Ограниченная история публикаций; старую версию можно получить по UUID. */
    public List<Map<String,Object>> policies(String scope,int offset) {
        return jdbc.query("""
            SELECT id,version,sha256,author,created_at FROM orchestration.approval_policy WHERE scope=?
            ORDER BY version DESC LIMIT 50 OFFSET ?
            """,(r,i)->Map.of("id",r.getObject(1,UUID.class),"version",r.getInt(2),"sha256",r.getString(3),
            "author",r.getString(4),"createdAt",r.getTimestamp(5).toInstant().toString()),scope,offset);
    }
    /** Состояние сохраняется под блокировкой соответствующей истории. */
    public Stored state(String scope,UUID run) {
        List<Stored> rows=jdbc.query("SELECT version,synced_run_version,state::text FROM orchestration.approval_state WHERE scope=? AND run_id=?",
            (r,i)->new Stored(r.getInt(1),r.getInt(2),parse(r.getString(3),State.class)),scope,run);
        return rows.isEmpty()?null:rows.getFirst();
    }
    /** CAS защищает от двойной записи даже при ошибочном повторе. */
    public void save(String scope,UUID run,Stored old,State next,int runVersion) {
        if(old!=null&&old.syncedRunVersion()==runVersion&&old.state().equals(next)) {
            jdbc.update("UPDATE orchestration.approval_state SET checked_at=now() WHERE scope=? AND run_id=? AND version=?",scope,run,old.version());
            return;
        }
        if(old==null) {
            jdbc.update("INSERT INTO orchestration.approval_state(scope,run_id,version,synced_run_version,state) VALUES (?,?,0,?,CAST(? AS jsonb))",
                scope,run,runVersion,json(next));
        } else if(jdbc.update("""
            UPDATE orchestration.approval_state SET version=version+1,synced_run_version=?,state=CAST(? AS jsonb),checked_at=now()
            WHERE scope=? AND run_id=? AND version=?
            """,runVersion,json(next),scope,run,old.version())!=1)throw new ApiError(HttpStatus.CONFLICT,"approval-version-conflict");
    }
    /** История действий только дополняется; получатель используется для локальной очереди уведомлений. */
    public void event(String scope,UUID run,UUID round,String kind,String actor,String recipient,Map<String,?> details) {
        jdbc.update("""
            INSERT INTO orchestration.approval_event(scope,id,run_id,round_id,kind,actor,recipient,details)
            VALUES (?,?,?,?,?,?,?,CAST(? AS jsonb))
            """,scope,UUID.randomUUID(),run,round,kind,actor,recipient,json(details));
    }
    /** История конкретной задачи либо уведомления конкретного человека. */
    public List<Event> events(String scope,UUID run,String recipient,int offset) {
        return jdbc.query("""
            SELECT id,run_id,round_id,kind,actor,recipient,details::text,created_at
            FROM orchestration.approval_event WHERE scope=?
             AND (CAST(? AS uuid) IS NULL OR run_id=?) AND (CAST(? AS text) IS NULL OR recipient=?)
            ORDER BY created_at DESC,id DESC LIMIT 100 OFFSET ?
            """,(r,i)->new Event(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                r.getString(4),r.getString(5),r.getString(6),parseMap(r.getString(7)),r.getTimestamp(8).toInstant().toString()),
            scope,run,run,recipient,recipient,offset);
    }
    /** Отрицательные решения для обратной связи, максимум 100 записей. */
    public List<Event> negativeDecisions(String scope,UUID run) {
        return jdbc.query("""
            SELECT id,run_id,round_id,kind,actor,recipient,details::text,created_at FROM orchestration.approval_event
            WHERE scope=? AND run_id=? AND kind='DECISION' AND details->>'decision' IN ('REWORK','REJECT')
            ORDER BY created_at DESC,id DESC LIMIT 100
            """,(r,i)->new Event(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
              r.getString(4),r.getString(5),r.getString(6),parseMap(r.getString(7)),r.getTimestamp(8).toInstant().toString()),scope,run);
    }
    /** Только актуальные назначенные задачи; постранично по историям, без глобального доступа к Flowable. */
    public List<UUID> inboxRuns(String scope,String actor,int offset,String digest) {
        return jdbc.query("""
            SELECT a.run_id FROM orchestration.approval_state a
             JOIN orchestration.run r ON r.scope=a.scope AND r.id=a.run_id
            WHERE a.scope=? AND r.status='WAITING_HUMAN' AND r.version=a.synced_run_version AND r.state->>'workflowSha256'=?
             AND EXISTS (SELECT 1 FROM jsonb_array_elements(a.state->'rounds') x
                CROSS JOIN LATERAL jsonb_array_elements(x->'slots') s
                WHERE x->>'status'='PENDING' AND s->>'status'='PENDING' AND s->>'assignee'=?)
            ORDER BY a.run_id LIMIT 30 OFFSET ?
            """,(r,i)->r.getObject(1,UUID.class),scope,digest,actor,offset);
    }
    /** Exact pending review, restricted to assigned analyst and current workflow. */
    public List<UUID> initialReviewRuns(String scope,String actor,String digest,int offset) {
        return jdbc.query("""
            SELECT r.id FROM orchestration.run r
            JOIN orchestration.approval_state a ON a.scope=r.scope AND a.run_id=r.id
            JOIN orchestration.approval_policy p ON p.scope=a.scope AND p.id=CAST(a.state->>'policyId' AS uuid)
            WHERE r.scope=? AND r.status='WAITING_HUMAN' AND r.version=a.synced_run_version
              AND r.state->>'workflowSha256'=? AND r.state->>'graphVersion'='4'
              AND r.state->>'step'='0' AND r.state->>'stageGate'='false'
              AND r.state->'current'->0->>'stepId'='requirements'
              AND p.config->'assignees'->>'analyst'=?
              AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(r.state->'decisions') d
                  WHERE d->>'decision'='REVIEWED' AND d->>'evidenceRef'=
                    'artifact:requirements:'||(r.state->'current'->0->>'attempt')||':'||(r.state->'current'->0->>'sha256'))
            ORDER BY r.id LIMIT 30 OFFSET ?
            """,(row,i)->row.getObject(1,UUID.class),scope,digest,actor,offset);
    }
    /** Очередь восстановления/таймеров; старые проверенные записи постепенно сдвигаются. */
    public List<UUID> dueRuns(String scope,UUID after,String digest) {
        return jdbc.query("""
            SELECT r.id FROM orchestration.run r LEFT JOIN orchestration.approval_state a ON a.scope=r.scope AND a.run_id=r.id
            WHERE r.scope=? AND r.state->>'workflowSha256'=? AND (r.status='WAITING_HUMAN' OR (a.run_id IS NOT NULL AND a.synced_run_version<>r.version))
              AND (CAST(? AS uuid) IS NULL OR r.id>?)
            ORDER BY r.id LIMIT 30
            """,(r,i)->r.getObject(1,UUID.class),scope,digest,after,after);
    }
    /** Стабильная сериализация. */
    public String json(Object value) {
        try{return mapper.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException("approval-json",e);}
    }
    private <T> T parse(String json,Class<T> type) {
        try{return mapper.readValue(json,type);}catch(Exception e){throw new IllegalStateException("approval-state-invalid",e);}
    }
    private Map<String,Object> parseMap(String json) {
        try{return mapper.readValue(json,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});}
        catch(Exception e){throw new IllegalStateException("approval-event-invalid",e);}
    }
}
