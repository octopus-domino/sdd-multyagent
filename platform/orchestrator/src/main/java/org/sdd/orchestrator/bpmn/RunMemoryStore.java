package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sdd.orchestrator.bpmn.RunPassport.*;

/** All calls execute inside the runtime's team-scoped transaction. */
final class RunMemoryStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    RunMemoryStore(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
    // One BPMN work order, including all its attempts, parts and format repairs.
    void checkOperation(String scope,String team,UUID run,String task,int limit){
        if(limit==0)return;
        Long used=db.queryForObject("""
            SELECT CASE WHEN count(*)<>count(u.input_tokens+u.output_tokens) THEN -1
                ELSE coalesce(sum(u.input_tokens::bigint+u.output_tokens),0) END
            FROM orchestration.bpmn_model_dispatch d LEFT JOIN orchestration.bpmn_model_usage u
                USING(scope,team_id,instance_id,dispatch_id)
            WHERE d.scope=? AND d.team_id=? AND d.instance_id=? AND d.task_id IS NOT DISTINCT FROM ?
            """,Long.class,scope,team,run,task);
        if(used==null||used<0)throw new BudgetPause("missing-token-usage");
        if(used>=limit)throw new BudgetPause("operation-token-limit");
    }
    Activation read(String scope,String team,UUID run){
        return db.query("""
            SELECT context_id,policy,actor,created_at,checkpoint FROM (
              SELECT scope,team_id,instance_id,context_id,policy,actor,created_at,checkpoint,version FROM orchestration.bpmn_context_policy
              UNION ALL SELECT scope,team_id,instance_id,context_id,policy,actor,created_at,checkpoint,0 FROM orchestration.bpmn_run_memory
            ) versions
            WHERE scope=? AND team_id=? AND instance_id=? ORDER BY version DESC LIMIT 1
            """,(rs,n)->{
                try{
                    Map<String,String> policy=json.readValue(rs.getString(2),new TypeReference<>(){});
                    return new Activation(rs.getObject(1,UUID.class),RunPassport.validate(policy),rs.getString(3),
                        rs.getTimestamp(4).toInstant().toString(),rs.getString(5));
                }catch(java.io.IOException e){throw new IllegalStateException("Invalid stored memory policy",e);}
            },scope,team,run).stream().findFirst().orElse(null);
    }
    void enable(String scope,String team,UUID run,UUID publication,String actor,View current,Map<String,String> policy){
        db.update("""
            INSERT INTO orchestration.bpmn_context_policy(scope,team_id,instance_id,context_id,publication_id,actor,policy,checkpoint)
            VALUES(?,?,?,?,?,?,CAST(? AS jsonb),?)
            """,scope,team,run,current.contextId(),publication,actor,json.valueToTree(policy).toString(),current.checkpoint());
    }
    Map<String,List<BpmnArtifactVerifier.Evidence>> checks(String scope,String team,UUID run){
        var rows=new LinkedHashMap<String,List<BpmnArtifactVerifier.Evidence>>();
        db.query("""
            SELECT task_id,receipt FROM orchestration.bpmn_validation_retry
            WHERE scope=? AND team_id=? AND instance_id=? ORDER BY attempt
            """,rs->{
                try{rows.computeIfAbsent(rs.getString(1),key->new ArrayList<>()).add(
                    json.readValue(rs.getString(2),BpmnArtifactVerifier.Evidence.class));}
                catch(java.io.IOException invalid){throw new IllegalStateException(invalid);}
            },scope,team,run);
        return rows;
    }
    void checked(String scope,String team,UUID run,String task,String hash,int attempt,String actor,BpmnArtifactVerifier.Evidence report){
        db.update("""
            INSERT INTO orchestration.bpmn_validation_retry(scope,team_id,instance_id,task_id,input_sha,attempt,actor,receipt)
            VALUES(?,?,?,?,?,?,?,CAST(? AS jsonb)) ON CONFLICT DO NOTHING
            """,scope,team,run,task,hash,attempt,actor,json.valueToTree(report).toString());
    }
    void dispatch(String scope,String team,UUID run,String task,UUID id,String role,String stage,String op,String epoch,String strategy,int bytes){
        db.update("""
            INSERT INTO orchestration.bpmn_model_dispatch(scope,team_id,instance_id,task_id,dispatch_id,
             role_key,stage,operation,epoch,strategy,request_bytes) VALUES(?,?,?,?,?,?,?,?,?,?,?)
            """,scope,team,run,task,id,role,stage,op,epoch,strategy,bytes);
    }
    void record(String scope,String team,UUID run,Meter meter){
        db.update("""
            INSERT INTO orchestration.bpmn_model_usage(scope,team_id,instance_id,request_id,role_key,stage,operation,
              model_name,input_tokens,output_tokens,cached_tokens,dispatch_id,mcp_calls,mcp_bytes) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
            """,scope,team,run,meter.request(),meter.role(),meter.stage(),meter.operation(),meter.model(),meter.input(),meter.output(),meter.cached(),meter.dispatch(),meter.mcpCalls(),meter.mcpBytes());
    }
    void trace(String scope,String team,UUID run,UUID dispatch,Trace t,String pages){
        db.update("""
            INSERT INTO orchestration.bpmn_inference_trace(scope,team_id,instance_id,dispatch_id,
            calls,payload_bytes,batches,reads,repeats,omitted_bytes,writes,page_hashes) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT DO NOTHING
            """,scope,team,run,dispatch,t.calls(),t.bytes(),t.batches(),t.reads(),t.repeats(),t.omittedBytes(),t.writes(),pages);
    }
    private static int earlier(Set<String> seen,String pages){
        int count=0;
        if(!pages.isEmpty())for(String hash:pages.split(","))if(!seen.add(hash))count++;
        return count;
    }
    List<Usage> usage(String scope,String team,UUID run){
        // Scope to one run. Hashes never leave the store.
        var seen=new HashSet<String>();
        return db.query("""
            SELECT coalesce(d.role_key,u.role_key),coalesce(d.stage,u.stage),coalesce(d.operation,u.operation),
                u.model_name,u.input_tokens,u.output_tokens,u.cached_tokens,1,d.epoch,d.strategy,d.request_bytes,
                coalesce(t.calls,u.mcp_calls),coalesce(t.payload_bytes,u.mcp_bytes),
                CASE WHEN u.request_id IS NULL THEN 1 ELSE 0 END,coalesce(d.created_at,u.created_at),
                t.batches,t.reads,t.repeats,t.omitted_bytes,t.writes,t.page_hashes,d.task_id
            FROM (SELECT * FROM orchestration.bpmn_model_usage WHERE scope=? AND team_id=? AND instance_id=?) u
            FULL JOIN (SELECT * FROM orchestration.bpmn_model_dispatch WHERE scope=? AND team_id=? AND instance_id=?) d
              USING(scope,team_id,instance_id,dispatch_id)
            LEFT JOIN orchestration.bpmn_inference_trace t
              USING(scope,team_id,instance_id,dispatch_id)
            ORDER BY coalesce(d.created_at,u.created_at),d.dispatch_id,u.request_id
            """,(rs,n)->new Usage(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                rs.getObject(5,Long.class),rs.getObject(6,Long.class),rs.getObject(7,Long.class),rs.getLong(8),
                rs.getString(9),rs.getString(10),rs.getLong(11),rs.getLong(12),rs.getLong(13),rs.getLong(14),
                rs.getTimestamp(15).toInstant().toString(),rs.getObject(16)==null?null:
                new Trace(rs.getInt(12),rs.getInt(13),rs.getInt(16),rs.getInt(17),rs.getInt(18),rs.getInt(19),rs.getInt(20),earlier(seen,rs.getString(21))),
                rs.getString(22)==null?null:org.sdd.orchestrator.Workflow.hash(run+"|"+rs.getString(22))),
                scope,team,run,scope,team,run);
    }
}
