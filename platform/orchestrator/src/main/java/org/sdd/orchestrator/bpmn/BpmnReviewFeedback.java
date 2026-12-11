package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Versioned, revision-bound remarks carried by the existing BPMN feedback port. */
public final class BpmnReviewFeedback {
    private static final String VERSION="sdd-review-1";
    private BpmnReviewFeedback(){}
    public record Remark(String target,String text){}
    public record Scope(String baseSha256,String role,String actor,List<Remark> remarks,boolean legacy){
        public Scope{remarks=List.copyOf(remarks);}
        public boolean whole(){return remarks.stream().anyMatch(r->"DOCUMENT".equals(r.target()));}
        public Set<String> targets(){
            var ids=new TreeSet<String>();remarks.forEach(r->ids.add(r.target()));return Set.copyOf(ids);
        }
    }
    private static ApiError invalid(){return ApiError.invalid("bpmn-review-remarks-invalid");}
    static JsonNode parse(ObjectMapper mapper,String raw){
        try(var parser=mapper.getFactory().createParser(raw)){
            parser.enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            JsonNode value=mapper.readTree(parser);
            if(value==null||!value.isObject()||parser.nextToken()!=null)throw invalid();
            return value;
        }catch(java.io.IOException e){throw invalid();}
    }
    private static boolean structured(String raw){
        // Only our explicitly versioned envelope is interpreted; legacy plain feedback remains supported.
        return raw.stripLeading().startsWith("{\"schemaVersion\":\"sdd-review-1\"");
    }
    private static List<Remark> remarks(JsonNode root,JsonNode artifact){
        var rows=root.path("remarks");
        if(!rows.isArray()||rows.isEmpty()||rows.size()>20)throw invalid();
        Set<String> targets=new HashSet<>();targets.add("DOCUMENT");
        artifact.path("nodes").forEach(n->targets.add(n.path("id").asText()));
        artifact.path("files").fieldNames().forEachRemaining(f->targets.add("FILE:"+f));
        List<Remark> result=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(var row:rows){
            if(!row.isObject()||row.size()!=2||!row.path("target").isTextual()||!row.path("text").isTextual())throw invalid();
            String target=row.path("target").asText(),text=row.path("text").asText().strip();
            if(!targets.contains(target)||!seen.add(target)||text.isBlank()||text.length()>2000)throw invalid();
            Input.rejectKeyMaterial(text);result.add(new Remark(target,text));
        }
        return List.copyOf(result);
    }
    /** Server derives the author and exact input revision; client cannot set them. */
    public static String bind(ObjectMapper mapper,String raw,String artifact,String role,String actor){
        if(!structured(raw))return raw;
        var root=parse(mapper,raw);
        if(root.size()!=2||!VERSION.equals(root.path("schemaVersion").asText()))throw invalid();
        var rows=remarks(root,parse(mapper,artifact));
        var out=mapper.createObjectNode().put("schemaVersion",VERSION).put("baseSha256",Workflow.hash(artifact))
            .put("role",role).put("actor",actor);
        out.set("remarks",mapper.valueToTree(rows));
        String value=out.toString();
        if(value.length()>6000)throw invalid();
        return value;
    }
    public static Scope read(ObjectMapper mapper,String raw,String artifact){
        if(raw==null||raw.isBlank())throw invalid();
        if(!structured(raw))return new Scope(Workflow.hash(artifact),"","",List.of(new Remark("DOCUMENT",raw)),true);
        var root=parse(mapper,raw);
        if(root.size()!=5||!VERSION.equals(root.path("schemaVersion").asText())||
            !Workflow.hash(artifact).equals(root.path("baseSha256").asText())||
            !root.path("role").isTextual()||root.path("role").asText().isBlank()||
            !root.path("actor").isTextual()||root.path("actor").asText().isBlank())throw invalid();
        return new Scope(root.path("baseSha256").asText(),root.path("role").asText(),root.path("actor").asText(),
            remarks(root,parse(mapper,artifact)),false);
    }
}
