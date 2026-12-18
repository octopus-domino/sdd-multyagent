package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.jdbc.core.JdbcTemplate;

/** Immutable object versions. This class always runs inside the existing team-scoped transaction. */
record ObjectLedger(JdbcTemplate db,ObjectMapper json,String scope,String team,UUID run) {
    record Entry(String stage,int version,String id,String kind,String body,String sha,List<String> links){}
    static Map<String,String> bodies(JsonNode doc){
        Map<String,String> rows=new TreeMap<>();
        for(var node:doc.path("nodes")){
            String id=node.path("id").asText("");
            if(!id.isBlank())rows.put(id,TeamObjectMemory.canonical(node));
        }
        doc.path("files").fields().forEachRemaining(e->rows.put("FILE:"+e.getKey(),e.getValue().asText()));
        return rows;
    }
    void append(UUID revision,String raw){
        JsonNode doc=BpmnReviewFeedback.parse(json,raw);
        var values=bodies(doc);
        var objects=new HashMap<String,JsonNode>();
        for(var node:doc.path("nodes"))objects.put(node.path("id").asText(),node);
        var args=new ArrayList<Object[]>();
        values.forEach((id,body)->{
            var node=objects.get(id);
            if(node!=null)body=node.toString();
            args.add(new Object[]{scope,team,run,revision,id,node==null?"FILE":node.path("kind").asText(),body,
                Workflow.hash(body),node!=null&&node.path("links").isArray()?node.path("links").toString():"[]"});
        });
        if(!args.isEmpty())db.batchUpdate("""
            INSERT INTO orchestration.bpmn_memory_object(scope,team_id,instance_id,revision_id,object_id,kind,body,sha256,links)
            VALUES(?,?,?,?,?,?,?,?,CAST(? AS jsonb)) ON CONFLICT DO NOTHING
            """,args);
    }
    void backfill(){
        db.query("""
            SELECT r.id,r.content FROM orchestration.bpmn_artifact_revision r
            WHERE scope=? AND team_id=? AND instance_id=? AND NOT EXISTS (
              SELECT FROM orchestration.bpmn_memory_object o WHERE (o.scope,o.team_id,o.instance_id,o.revision_id)
              =(r.scope,r.team_id,r.instance_id,r.id))
            """,rs->{append(rs.getObject(1,UUID.class),rs.getString(2));},scope,team,run);
    }
    /** Lives only inside a single claimed operation. Never cache mutable work, grants or review data. */
    final class Claim {
        private record Verified(String task,String digest,List<Entry> entries){}
        private final Map<String,Verified> checked=new HashMap<>();
        synchronized List<Entry> read(String stage,String task,JsonNode projection){
            String digest=Workflow.hash(projection.toString());
            var hit=checked.get(stage);
            if(hit!=null&&hit.task.equals(task)&&hit.digest.equals(digest))return hit.entries;
            var rows=ObjectLedger.this.read(stage,task,projection);
            checked.put(stage,new Verified(task,digest,rows));
            return rows;
        }
        List<Entry> snapshot(SharedStoryContext context,JsonNode source){
            return ObjectLedger.this.snapshot(context,source,this);
        }
    }
    // Never select "latest": an in-flight call must keep its exact dependency pins.
    List<Entry> snapshot(SharedStoryContext context,JsonNode source){
        return snapshot(context,source,null);
    }
    private List<Entry> snapshot(SharedStoryContext context,JsonNode source,Claim claim){
        var pins=json.valueToTree(context.board().get("acceptedRevisions"));
        var result=new ArrayList<Entry>();
        var docs=new ArrayList<JsonNode>();
        source.path("acceptedDependencies").forEach(docs::add);
        for(String key:List.of("artifact","previousArtifact"))
            if(source.path(key).isObject()&&context.board().containsKey("currentProducer"))docs.add(source.get(key));
        for(var dep:docs){
            String stage=dep.path("stepId").asText();
            String task=stage.equals(context.board().get("stage"))?
                Objects.toString(context.board().get("currentProducer"),""):pins.path(stage).asText("");
            if(task.isBlank())throw new IllegalStateException("Missing dependency pin");
            boolean reusable=claim!=null&&context.product().stages().contains(stage);
            result.addAll(reusable?claim.read(stage,task,dep):read(stage,task,dep));
        }
        for(String key:List.of("originalStory","reviewRemarks","verifyIds")){
            if(source.hasNonNull(key))addFact(result,key,source.get(key));
        }
        for(String key:List.of("priorDecisions","humanDecisions","openDecisions"))
            if(context.board().containsKey(key))addFact(result,key,json.valueToTree(context.board().get(key)));
        return List.copyOf(result);
    }
    private List<Entry> read(String stage,String task,JsonNode dep){
        var result=new ArrayList<Entry>();
        var expected=bodies(dep);
        db.query("""
            SELECT r.revision_no,o.object_id,o.kind,o.body,o.sha256,o.links::text,(r.metadata->'modelV1'->o.object_id)::text
            FROM orchestration.bpmn_artifact_revision r JOIN orchestration.bpmn_memory_object o
            ON (o.scope,o.team_id,o.instance_id,o.revision_id)=(r.scope,r.team_id,r.instance_id,r.id)
            WHERE r.scope=? AND r.team_id=? AND r.instance_id=? AND r.source_task_id=? AND r.artifact_type=?
            ORDER BY o.object_id
            """,rs->{
                String id=rs.getString(2),body=rs.getString(4);
                if(!expected.containsKey(id))return; // Transitive dependencies exclude source files.
                if(!Workflow.hash(body).equals(rs.getString(5)))throw new IllegalStateException("Object digest mismatch");
                if(!id.startsWith("FILE:")){
                    var node=(com.fasterxml.jackson.databind.node.ObjectNode)BpmnReviewFeedback.parse(json,body);
                    String typed=rs.getString(7);
                    if(typed!=null){
                        String rendered=ModelFacts.render(node.path("kind").asText(),BpmnReviewFeedback.parse(json,typed));
                        if(!rendered.equals(node.path("statement").asText()))throw new IllegalStateException("Model projection mismatch");
                    }
                    body=TeamObjectMemory.canonical(node);
                }
                if(!body.equals(expected.remove(id)))
                    throw new IllegalStateException("Memory object mismatch");
                var links=new ArrayList<String>();
                for(var ref:BpmnReviewFeedback.parse(json,"{\"links\":"+rs.getString(6)+"}").path("links"))links.add(ref.asText());
                result.add(new Entry(stage,rs.getInt(1),id,rs.getString(3),body,Workflow.hash(body),List.copyOf(links)));
            },scope,team,run,task,stage);
        if(!expected.isEmpty())throw new IllegalStateException("Missing object version");
        return List.copyOf(result);
    }
    private static void addFact(List<Entry> rows,String key,JsonNode value){
        String body=value.isTextual()?value.asText():value.toString();
        rows.add(new Entry("context",0,key,"CONTEXT",body,Workflow.hash(body),List.of()));
    }
}
