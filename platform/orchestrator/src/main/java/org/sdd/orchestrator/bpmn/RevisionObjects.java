package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.jdbc.core.JdbcTemplate;

/** Flowable carries a scoped revision pin. Original wire bytes remain authoritative for old signatures. */
record RevisionObjects(JdbcTemplate db,ObjectMapper json,String scope,String team,UUID run) {
    private static final String PREFIX="sdd:revision:1:";
    static String cards(String task,String text){return "sdd:cards:1:"+task+":"+Workflow.hash(text);}
    private String readCards(String value,Map<String,String> cache){
        if(!value.startsWith("sdd:cards:1:"))return value;
        return cache.computeIfAbsent(value,key->{
            var fields=key.split(":",-1);
            if(fields.length!=5)throw mismatch();
            var text=db.queryForObject("""
                SELECT result_data->>'taskIds' FROM orchestration.bpmn_work_order
                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=?
                AND operation='kaneo.task.createMany' AND state='COMPLETE'
                """,String.class,scope,team,run,fields[3]);
            if(text==null||!key.equals(cards(fields[3],text)))throw mismatch();
            return text;
        });
    }
    static String pin(UUID revision,String sha){return PREFIX+revision+":"+sha;}
    static String manifest(ObjectMapper json,String raw){
        JsonNode parsed=BpmnReviewFeedback.parse(json,raw);
        if(!(parsed instanceof ObjectNode doc)||!doc.path("nodes").isArray()||!doc.path("files").isObject()
                ||!raw.equals(doc.toString()))return raw; // retain exact historical whitespace and escaping
        var root=json.createObjectNode();
        var template=doc.deepCopy();
        var ids=template.putArray("nodes");
        for(var node:doc.path("nodes")){
            if(node.path("id").asText().isBlank())return raw;
            ids.add(node.path("id").asText());
        }
        var files=template.putObject("files");
        doc.path("files").fieldNames().forEachRemaining(path->files.putNull(path));
        root.set("revisionTemplateV1",template);
        return root.toString();
    }
    String resolve(String value,Map<String,String> cache){
        if(!value.startsWith(PREFIX))return value;
        return cache.computeIfAbsent(value,key->{
            String[] parts=key.substring(PREFIX.length()).split(":",-1);
            if(parts.length!=2||!parts[1].matches("[0-9a-f]{64}"))throw mismatch();
            UUID id=UUID.fromString(parts[0]);
            String raw=db.queryForObject("""
                SELECT content FROM orchestration.bpmn_artifact_revision
                WHERE scope=? AND team_id=? AND instance_id=? AND id=? AND sha256=?
                """,String.class,scope,team,run,id,parts[1]);
            if(raw==null)throw mismatch();
            if(Workflow.hash(raw).equals(parts[1]))return raw;
            var doc=(ObjectNode)BpmnReviewFeedback.parse(json,raw).required("revisionTemplateV1");
            var values=new HashMap<String,String>();
            db.query("""
                SELECT object_id,body,sha256 FROM orchestration.bpmn_memory_object
                WHERE scope=? AND team_id=? AND instance_id=? AND revision_id=?
                """,rs->{
                    String body=rs.getString(2);
                    if(!Workflow.hash(body).equals(rs.getString(3)))throw mismatch();
                    values.put(rs.getString(1),body);
                },scope,team,run,id);
            var ids=doc.required("nodes");
            var nodes=doc.putArray("nodes");
            for(var item:ids)nodes.add(BpmnReviewFeedback.parse(json,Objects.requireNonNull(values.remove(item.asText()))));
            var files=(ObjectNode)doc.required("files");
            files.fieldNames().forEachRemaining(path->files.put(path,Objects.requireNonNull(values.remove("FILE:"+path))));
            String rendered=doc.toString();
            if(!values.isEmpty()||!Workflow.hash(rendered).equals(parts[1]))throw mismatch();
            return rendered;
        });
    }
    private static IllegalStateException mismatch(){return new IllegalStateException("Revision object digest mismatch");}
    Map<String,Object> expand(Map<String,Object> row,Map<String,String> cache){
        var result=new LinkedHashMap<>(row);
        result.replaceAll((k,v)->v instanceof String s&&Set.of("artifact","artifactRevision","resultRef","previousRevision",
            "decomposition","inputs","revision","changes","tests").contains(k)?resolve(s,cache):v);
        if(row.get("taskIds") instanceof String cards)result.put("taskIds",readCards(cards,cache));
        return result;
    }
}
