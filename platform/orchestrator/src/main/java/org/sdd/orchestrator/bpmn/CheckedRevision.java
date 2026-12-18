package org.sdd.orchestrator.bpmn;

import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonParser;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

final class CheckedRevision {
    private CheckedRevision(){}
    private static final ObjectMapper STRICT=new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    static boolean equivalent(String a,String b){
        try{
            var left=STRICT.readTree(a);
            return left.isObject()&&left.equals(STRICT.readTree(b));
        }catch(java.io.IOException malformed){return false;}
    }

    // Describe actual changes on each issue target without replaying the previous document.
    static Map<String,List<String>> fields(JsonNode before,JsonNode after,List<Issue> checks){
        var result=new LinkedHashMap<String,List<String>>();
        for(var issue:checks){
            String id=issue.target();
            JsonNode a=target(before,id),b=target(after,id);
            if(a==null||b==null){
                result.put(issue.id(),List.of(a==b?"UNKNOWN":a==null?"ADDED":"REMOVED"));
                continue;
            }
            if(a.equals(b)){result.put(issue.id(),List.of("UNCHANGED"));continue;}
            if(!a.isObject()||!b.isObject()){result.put(issue.id(),List.of("CONTENT"));continue;}
            var keys=new TreeSet<String>();
            a.fieldNames().forEachRemaining(keys::add);
            b.fieldNames().forEachRemaining(keys::add);
            var changes=new ArrayList<String>();
            for(String key:keys){
                if(a.path(key).equals(b.path(key)))continue;
                if(key.equals("facts")&&a.path(key).isObject()&&b.path(key).isObject()){
                    var names=new TreeSet<String>();
                    a.path(key).fieldNames().forEachRemaining(names::add);
                    b.path(key).fieldNames().forEachRemaining(names::add);
                    for(var name:names)if(!a.path(key).path(name).equals(b.path(key).path(name)))changes.add("facts."+name);
                }else changes.add(key);
            }
            result.put(issue.id(),List.copyOf(changes));
        }
        return result;
    }
    private static JsonNode target(JsonNode doc,String id){
        if("DOCUMENT".equals(id))return doc;
        if(id.startsWith("FILE:"))return doc.path("files").get(id.substring(5));
        for(var node:doc.path("nodes"))if(id.equals(node.path("id").asText()))return ModelFacts.project(node);
        return null;
    }

    static String cleanTitle(String old){
        // Titles only. No changes inside source code, examples or structured facts.
        return java.text.Normalizer.normalize(old,java.text.Normalizer.Form.NFC)
            .replaceAll("[\\p{Zs}\\t]+"," ").strip();
    }
    // No inference of intent. Only explicit cosmetic title edits, no other changes anywhere.
    static boolean matches(String base,String material,List<Issue> checks){
        if(checks.isEmpty())return false;
        try{
            var expected=STRICT.readTree(base);
            var pending=new HashMap<String,String>();
            for(var i:checks)if(!"MINOR".equals(i.severity())||!"SET_TITLE".equals(i.topic())||
                i.recommendation().isBlank()||pending.put(i.target(),i.recommendation())!=null)return false;
            var ids=new HashSet<String>();
            for(var n:expected.path("nodes")){
                String id=n.path("id").asText();
                if(id.isBlank()||!ids.add(id))return false;
                String replacement=pending.remove(id);
                if(replacement==null)continue;
                String old=n.path("title").asText("");
                if(old.equals(replacement)||!cleanTitle(old).equals(replacement))return false;
                ((ObjectNode)n).put("title",replacement);
            }
            return pending.isEmpty()&&expected.equals(STRICT.readTree(material));
        }catch(java.io.IOException malformed){return false;}
    }
    static boolean proven(ObjectMapper mapper,JsonNode owner,JsonNode prior,String task,String role,String type,
                          String raw,String base,String material,List<Issue> checks){
        if(checks.isEmpty()||!Workflow.hash(raw).equals(prior.path("opinionSha256").asText())||
            !Workflow.hash(base).equals(owner.path("collectiveBaseSha256").asText())||
            owner.path("producerTaskId").asText().isBlank()||!owner.path("producerTaskId").equals(prior.path("producerTaskId"))||
            !owner.path("peerReviewTaskIds").equals(mapper.valueToTree(List.of(task)))||
            !prior.path("inference").path("checks").isEmpty()||!matches(base,material,checks))return false;
        var findings=new ArrayList<>(BpmnCollectiveReview.parse(mapper,raw,base,type,role).findings());
        for(var i:checks)if(!task.equals(i.sourceTaskId())||!role.equals(i.from())||
            !findings.remove(new BpmnCollectiveReview.Finding(i.target(),i.severity(),i.observation(),i.recommendation(),i.topic())))return false;
        return findings.isEmpty();
    }

    // Compile test vectors only from the same authoritative finite programs used for code generation.
    static List<ObjectLedger.Entry> vectors(ObjectMapper mapper,List<ObjectLedger.Entry> rows,JsonNode source,String stage){
        if(!Set.of("test-plan","contract-tests","code","automated-tests","quality-review").contains(stage))return List.of();
        var result=new ArrayList<ObjectLedger.Entry>();
        int room=24000;
        for(var e:ModelContext.select(rows,source,stage)){
            if(!ModelProgram.executable(e.kind()))continue;
            var parts=e.body().split("\n",2);
            if(parts.length!=2)continue;
            ModelProgram program;
            try{program=ModelProgram.compile(e.kind(),parts[1]);}
            catch(org.sdd.common.ApiError invalid){continue;}
            var data=mapper.createObjectNode().put("schema","cases/1").put("source",e.id()).put("sha256",e.sha());
            data.set("fields",mapper.valueToTree(program.fields()));
            if(program.initial()!=null)data.put("initial",program.initial());
            data.set("cases",mapper.valueToTree(program.rows()));
            data.set("examples",mapper.valueToTree(program.examples()));
            String text=data.toString();
            if(Input.utf8Bytes(text)>room)continue;
            room-=Input.utf8Bytes(text);
            String key=Workflow.hash(e.id()).substring(0,20);
            result.add(new ObjectLedger.Entry("generated",e.version(),"FILE:model/"+key+".cases.json","SOURCE",
                text,Workflow.hash(text),List.of(e.id())));
        }
        return result;
    }
}
