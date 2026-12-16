package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.springframework.jdbc.core.JdbcTemplate;

/** Append-only revision and control evidence. All calls run inside the scoped engine transaction. */
public final class BpmnArtifactJournal {
    private static final Set<String> PRODUCERS=Set.of("agent.execute","agent.rework","agent.integrate","collective.integrate","human.produce","human.rework","human.review");
    private static final Set<String> CONTROLS=Set.of("artifact.validate","approval.plan","human.decide","artifact.accept","kaneo.task.publish","kaneo.task.completePr");
    public record Pin(UUID revisionId,String sha256){}
    public record Revision(UUID id,String type,int version,String sha256,String author,String sourceTaskId,String createdAt){}
    public record Control(UUID revisionId,long sequence,String kind,String actor,Map<String,Object> evidence,Map<String,Pin> dependencies){}
    public record View(Revision revision,String status,List<Control> controls){}
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public BpmnArtifactJournal(JdbcTemplate jdbc,ObjectMapper mapper){this.jdbc=jdbc;this.mapper=mapper;}
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(Exception invalid){throw new IllegalStateException("Artifact journal serialization");}}
    private static ApiError invalid(){return ApiError.invalid("bpmn-artifact-journal-mismatch");}
    private Revision revision(java.sql.ResultSet row)throws java.sql.SQLException{
        return new Revision(row.getObject("id",UUID.class),row.getString("artifact_type"),row.getInt("revision_no"),
            row.getString("sha256"),row.getString("author"),row.getString("source_task_id"),row.getTimestamp("created_at").toInstant().toString());
    }
    private Revision latest(String scope,String team,UUID run,String type){
        var rows=jdbc.query("""
            SELECT id,artifact_type,revision_no,sha256,author,source_task_id,created_at FROM orchestration.bpmn_artifact_revision
            WHERE scope=? AND team_id=? AND instance_id=? AND artifact_type=? ORDER BY revision_no DESC LIMIT 1
            """,(rs,n)->revision(rs),scope,team,run,type);
        if(rows.isEmpty())throw invalid();return rows.getFirst();
    }
    public void append(String scope,String team,UUID run,Work work,String actor,long sequence,Map<String,Object> outputs,Map<String,Object> evidence){
        if(!PRODUCERS.contains(work.operation())&&!CONTROLS.contains(work.operation()))return;
        if(!evidence.containsKey("artifactType"))return;
        JsonNode meta=mapper.valueToTree(evidence);
        String type=meta.path("artifactType").asText(),sha=meta.path("artifactSha256").asText();
        if(!BpmnProductOperations.artifactType(type)||!sha.matches("[a-f0-9]{64}"))throw invalid();
        if(PRODUCERS.contains(work.operation())){
            if(!(outputs.get("artifact") instanceof String content)||!sha.equals(Workflow.hash(content)))throw invalid();
            Integer version=jdbc.queryForObject("""
                SELECT coalesce(max(revision_no),0)+1 FROM orchestration.bpmn_artifact_revision
                WHERE scope=? AND team_id=? AND instance_id=? AND artifact_type=?
                """,Integer.class,scope,team,run,type);
            if(version==null)throw invalid();
            String author=actor;
            if("agent.rework".equals(work.operation())&&meta.path("humanEditApplied").asBoolean(false)){
                author=meta.path("humanEditAuthor").asText("");
                if(author.isBlank()||meta.path("humanEditSourceTaskId").asText("").isBlank()||
                    !"EXACT_HUMAN_EDIT_NO_MODEL".equals(meta.path("executionMode").asText()))throw invalid();
            }
            var indexed=new LinkedHashMap<>(evidence);
            var document=BpmnReviewFeedback.parse(mapper,content);
            indexed.put("objectVersions",TeamObjectMemory.versions(document));
            var typed=mapper.createObjectNode();
            for(var node:document.path("nodes")){
                var facts=ModelFacts.parse(node.path("kind").asText(),node.path("statement").asText());
                if(facts!=null)typed.set(node.path("id").asText(),facts);
            }
            if(!typed.isEmpty())indexed.put("modelV1",typed);
            jdbc.update("""
                INSERT INTO orchestration.bpmn_artifact_revision(scope,team_id,instance_id,id,artifact_type,revision_no,source_task_id,content,sha256,author,metadata)
                VALUES(?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb))
                """,scope,team,run,BpmnProductRuntimeSupport.operationId(run,work.taskId()),type,version,work.taskId(),RevisionObjects.manifest(mapper,content),sha,author,json(indexed));
            new ObjectLedger(jdbc,mapper,scope,team,run).append(BpmnProductRuntimeSupport.operationId(run,work.taskId()),content);
            return;
        }
        Revision latest=latest(scope,team,run,type);
        if(!latest.sha256().equals(sha))throw invalid();
        if(work.inputs().get("artifact") instanceof String material&&!sha.equals(Workflow.hash(material)))throw invalid();
        Map<String,Pin> pins=new TreeMap<>();
        meta.path("dependencies").fields().forEachRemaining(entry->{
            Revision dependency=latest(scope,team,run,entry.getKey());
            if(!dependency.sha256().equals(entry.getValue().asText()))throw invalid();
            pins.put(entry.getKey(),new Pin(dependency.id(),dependency.sha256()));
        });
        if(Set.of("artifact.validate","approval.plan","artifact.accept").contains(work.operation())&&
            !pins.keySet().equals(Set.copyOf(BpmnArtifactPolicy.current().dependencies(type))))throw invalid();
        Map<String,Object> data=new LinkedHashMap<>(evidence);
        for(String field:List.of("decision","verdict","receipt","taskRevision","nextRole"))if(outputs.containsKey(field)&&!data.containsKey(field))data.put(field,outputs.get(field));
        jdbc.update("""
            INSERT INTO orchestration.bpmn_artifact_event(scope,team_id,instance_id,task_id,revision_id,completion_no,kind,actor,evidence,dependency_pins)
            VALUES(?,?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb))
            """,scope,team,run,work.taskId(),latest.id(),sequence,work.operation(),actor,json(data),json(pins));
    }
    private Control control(java.sql.ResultSet row)throws java.sql.SQLException{
        try{return new Control(row.getObject("revision_id",UUID.class),row.getLong("completion_no"),row.getString("kind"),row.getString("actor"),
            mapper.readValue(row.getString("evidence"),new TypeReference<Map<String,Object>>(){}),
            mapper.readValue(row.getString("dependency_pins"),new TypeReference<Map<String,Pin>>(){}));}
        catch(Exception invalid){throw new IllegalStateException("Artifact journal readback",invalid);}
    }
    public List<View> views(String scope,String team,UUID run){
        List<Revision> revisions=jdbc.query("""
            SELECT id,artifact_type,revision_no,sha256,author,source_task_id,created_at FROM orchestration.bpmn_artifact_revision
            WHERE scope=? AND team_id=? AND instance_id=? ORDER BY artifact_type,revision_no
            """,(rs,n)->revision(rs),scope,team,run);
        List<Control> controls=jdbc.query("""
            SELECT revision_id,completion_no,kind,actor,evidence::text AS evidence,dependency_pins::text AS dependency_pins
            FROM orchestration.bpmn_artifact_event WHERE scope=? AND team_id=? AND instance_id=? ORDER BY completion_no
            """,(rs,n)->control(rs),scope,team,run);
        return project(revisions,controls);
    }
    /** Status projection is deterministic and recursively invalidates accepted dependent revisions. */
    public static List<View> project(List<Revision> revisions,List<Control> controls){
        Map<String,Revision> current=new HashMap<>();
        for(Revision r:revisions)current.merge(r.type(),r,(a,b)->a.version()>b.version()?a:b);
        Map<UUID,List<Control>> byRevision=new HashMap<>();
        for(Control c:controls)byRevision.computeIfAbsent(c.revisionId(),k->new ArrayList<>()).add(c);
        Map<UUID,Map<String,Pin>> pins=new HashMap<>();
        Map<UUID,String> states=new HashMap<>();
        for(Revision r:revisions){
            String state="DRAFT";
            for(Control c:byRevision.getOrDefault(r.id(),List.of())){
                switch(c.kind()){
                    case "artifact.validate"->{state="PASS".equals(c.evidence().get("verdict"))?"VALIDATED":"VALIDATION_FAILED";pins.put(r.id(),c.dependencies());}
                    case "human.decide"->{
                        String decision=String.valueOf(c.evidence().get("decision"));
                        state="APPROVE".equals(decision)?"AWAITING_APPROVALS":"REWORK".equals(decision)?"REWORK":"REJECTED";
                    }
                    case "approval.plan"->{state="AWAITING_APPROVALS";pins.put(r.id(),c.dependencies());}
                    case "artifact.accept"->{state="ACCEPTED";pins.put(r.id(),c.dependencies());}
                    case "kaneo.task.publish","kaneo.task.completePr"->state="PUBLISHED";
                    default->{}
                }
            }
            states.put(r.id(),current.get(r.type()).id().equals(r.id())?state:"SUPERSEDED");
        }
        boolean changed;
        do{
            changed=false;
            for(Revision r:current.values()){
                if("STALE".equals(states.get(r.id())))continue;
                for(var entry:pins.getOrDefault(r.id(),Map.of()).entrySet()){
                    Revision actual=current.get(entry.getKey());
                    if(actual==null||!actual.id().equals(entry.getValue().revisionId())||!actual.sha256().equals(entry.getValue().sha256())||"STALE".equals(states.get(actual.id()))){
                        states.put(r.id(),"STALE");changed=true;break;
                    }
                }
            }
        }while(changed);
        return revisions.stream().map(r->new View(r,states.get(r.id()),List.copyOf(byRevision.getOrDefault(r.id(),List.of())))).toList();
    }
}
