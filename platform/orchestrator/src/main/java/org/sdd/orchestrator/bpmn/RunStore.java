package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.function.Supplier;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Scoped SQL for run, work, publication and history reads. The caller owns the transaction. */
record RunStore(JdbcTemplate jdbc, ObjectMapper mapper, TransactionTemplate tx) {
    static final String PUB="id,draft_id,draft_version,source_sha256,definition_id,compiled_sha256,profile,author,created_at,source_members::text AS members_text";
    static final String RUN="""
        id,publication_id,engine_id,story_id,creator,state,updated_at,
        (SELECT left(split_part(w.result_data->>'story',chr(10),1),300)
           FROM orchestration.bpmn_work_order w
          WHERE w.scope=bpmn_instance.scope AND w.team_id=bpmn_instance.team_id
            AND w.instance_id=bpmn_instance.id AND w.operation='kaneo.story.read' AND w.state='COMPLETE'
          ORDER BY w.completion_no LIMIT 1) AS story_title
        """;
    static final String WORK="task_id,activity_id,operation,executor_kind,assignee,state,input_data::text,input_sha256,result_data::text,actor,attempt_count,failure_code";
    <T> T scoped(Access.Identity actor,String team,Supplier<T> operation){
        return tx.execute(status->{
            jdbc.queryForObject("SELECT set_config('sdd.scope',?,true)",String.class,actor.scope());
            jdbc.queryForObject("SELECT set_config('sdd.team',?,true)",String.class,team);
            return operation.get();
        });
    }
    void lockTeam(Access.Identity actor,String team){
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",rs->null,actor.scope()+"|bpmn|"+team);
    }
    static ApiError missing(){return new ApiError(HttpStatus.NOT_FOUND,"bpmn-runtime-not-found");}
    static ApiError conflict(){return new ApiError(HttpStatus.CONFLICT,"bpmn-runtime-conflict");}
    String encode(Object value){
        try{return mapper.writeValueAsString(value);}catch(Exception ex){throw new IllegalStateException("BPMN serialization");}
    }
    Map<String,Object> decode(String value){
        if(value==null)return Map.of();
        try{return mapper.readValue(value,new TypeReference<Map<String,Object>>(){});}catch(Exception ex){throw new IllegalStateException("BPMN result storage");}
    }
    Map<String,Node> contract(String value){
        try{return mapper.readValue(value,new TypeReference<Map<String,Node>>(){});}catch(Exception ex){throw new IllegalStateException("BPMN contract storage");}
    }
    List<SourceMember> members(String raw){
        try{return mapper.readValue(raw,new TypeReference<List<SourceMember>>(){});}catch(Exception invalid){throw new IllegalStateException("Invalid package membership");}
    }
    Publication pub(java.sql.ResultSet rs)throws java.sql.SQLException{
        return new Publication(rs.getObject("id",UUID.class),rs.getObject("draft_id",UUID.class),rs.getInt("draft_version"),
            rs.getString("source_sha256"),rs.getString("definition_id"),rs.getString("compiled_sha256"),rs.getString("profile"),
            rs.getString("author"),rs.getTimestamp("created_at").toInstant().toString(),members(rs.getString("members_text")));
    }
    Instance inst(java.sql.ResultSet rs)throws java.sql.SQLException{
        return new Instance(rs.getObject("id",UUID.class),rs.getObject("publication_id",UUID.class),rs.getString("engine_id"),
            rs.getString("story_id"),rs.getString("creator"),rs.getString("state"),rs.getTimestamp("updated_at").toInstant().toString(),rs.getString("story_title"));
    }
    Work work(java.sql.ResultSet rs,RevisionObjects refs,Map<String,String> cache)throws java.sql.SQLException{
        return new Work(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),
            refs.expand(decode(rs.getString(7)),cache),rs.getString(8),refs.expand(decode(rs.getString(9)),cache),rs.getString(10),rs.getInt(11),rs.getString(12));
    }
    Bound bound(String scope,String team,UUID id){
        var rows=jdbc.query("SELECT "+PUB+",contract::text AS contract_text FROM orchestration.bpmn_publication WHERE scope=? AND team_id=? AND id=?",
            (rs,i)->new Bound(pub(rs),contract(rs.getString("contract_text"))),scope,team,id);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    Instance instance(String scope,String team,UUID id){
        var rows=jdbc.query("SELECT "+RUN+" FROM orchestration.bpmn_instance WHERE scope=? AND team_id=? AND id=?",
            (rs,i)->inst(rs),scope,team,id);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    Work work(String scope,String team,UUID id,String taskId){
        var rows=jdbc.query("SELECT "+WORK+" FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?",
            (rs,i)->work(rs,new RevisionObjects(jdbc,mapper,scope,team,id),new HashMap<>()),scope,team,id,taskId);
        if(rows.isEmpty())throw missing();return rows.getFirst();
    }
    List<Work> history(Access.Identity actor,String team,UUID id){
        var refs=new RevisionObjects(jdbc,mapper,actor.scope(),team,id);
        var cache=new HashMap<String,String>();
        return jdbc.query("SELECT "+WORK+" FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? ORDER BY CASE WHEN state='COMPLETE' THEN 0 ELSE 1 END,completion_no NULLS FIRST,updated_at,task_id",
            (rs,i)->work(rs,refs,cache),actor.scope(),team,id);
    }
    TeamPractice practice(Access.Identity actor,String team){
        return new TeamPractice(jdbc,mapper,actor.scope(),team);
    }
    void noClaim(Access.Identity actor,String team,UUID id){
        Integer count=jdbc.queryForObject("SELECT count(*)::int FROM orchestration.bpmn_work_order WHERE scope=? AND team_id=? AND instance_id=? AND state IN ('CLAIMED','UNKNOWN')",Integer.class,actor.scope(),team,id);
        if(count==null||count>0)throw new ApiError(HttpStatus.CONFLICT,"bpmn-unresolved-work");
        noConsultation(actor,team,id);
    }
    void noConsultation(Access.Identity actor,String team,UUID id){
        Integer consultations=jdbc.queryForObject("""
            SELECT count(*)::int FROM orchestration.bpmn_consultation
            WHERE scope=? AND team_id=? AND instance_id=? AND state='CLAIMED' AND created_at>=now()-interval '5 minutes'
            """,Integer.class,actor.scope(),team,id);
        if(consultations==null||consultations>0)throw new ApiError(HttpStatus.CONFLICT,"consultation-busy");
    }
    String checkpoint(Access.Identity actor,String team,UUID id,String task){
        return jdbc.queryForObject("""
            SELECT recovery_checkpoint::text FROM orchestration.bpmn_work_order
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?
            """,String.class,actor.scope(),team,id,task);
    }
    List<Consultation> consultationRows(Access.Identity actor,String team,UUID run,String task,String hash){
        return jdbc.query("""
            SELECT id,role,question,state,answer,artifact_sha256,evidence::text,created_at
            FROM orchestration.bpmn_consultation
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND actor=? AND input_sha256=?
            ORDER BY created_at,id
            """,(rs,n)->new Consultation(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),
            rs.getString(5),rs.getString(6),decode(rs.getString(7)),rs.getTimestamp(8).toInstant().toString()),
            actor.scope(),team,run,task,actor.id(),hash);
    }
    List<Migration> migrationHistory(Access.Identity actor,String team,UUID id){
        return jdbc.query("""
            SELECT id,source_publication_id,target_publication_id,old_task_id,new_task_id,legacy_review_task_id,
              validation_task_id,artifact_sha256,actor,reason,created_at
            FROM orchestration.bpmn_instance_migration WHERE scope=? AND team_id=? AND instance_id=? ORDER BY created_at
            """,(rs,n)->new Migration(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9),rs.getString(10),
                rs.getTimestamp(11).toInstant().toString()),actor.scope(),team,id);
    }

    @Override public String toString(){return "RunStore";}
}
