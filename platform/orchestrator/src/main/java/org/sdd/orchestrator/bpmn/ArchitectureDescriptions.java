package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.sdd.common.ApiError;

/** Keep one edge per relationship. Move only complete trailing sentences into the owning document. */
final class ArchitectureDescriptions {
    private static final String FILE="architecture-model.json";
    private static final Pattern END=Pattern.compile("[.!?](?=\\s+\\p{Lu})", Pattern.UNICODE_CHARACTER_CLASS);
    private ArchitectureDescriptions() {}

    static void repair(ObjectMapper mapper, JsonNode draft, BpmnArtifactProtection.Locks locks,
                       Predicate<String> writable, Set<String> changed) {
        if(!"architecture-model".equals(draft.path("stepId").textValue()) ||
           locks.fields().containsKey("files") || !(draft.path("files") instanceof ObjectNode files) ||
           files.size()!=1 || !files.path(FILE).isTextual()) return;
        ObjectNode owner=null;
        for(var node:draft.path("nodes")){
            if(!"ARCH_MODEL".equals(node.path("kind").textValue()))continue;
            if(owner!=null || !(node instanceof ObjectNode row))return;
            owner=row;
        }
        if(owner==null || !FILE.equals(owner.path("file").textValue()))return;
        String id=owner.path("id").asText(""), statement=owner.path("statement").asText("");
        if(id.isBlank() || !owner.path("statement").isTextual() || statement.isBlank() ||
           locks.nodes().containsKey(id) || !writable.test(id))return;
        JsonNode model;
        try {model=BpmnReviewFeedback.parse(mapper,files.path(FILE).textValue());}
        catch(ApiError malformed){return;} // Leave malformed evidence for the validator.
        if(!"1.0".equals(model.path("schemaVersion").textValue()) || !model.path("relationships").isArray())return;
        // Only a unique, explicit systemId pointing at a declared system can be renamed.
        Set<String> systems=new HashSet<>();
        for(var s:model.path("systems"))if(s.path("id").isTextual()&&!systems.add(s.path("id").asText()))return;
        boolean renamed=false;
        for(var s:model.path("services")){
            if(s instanceof ObjectNode service&&!s.has("system")&&s.path("systemId").isTextual()
                    &&systems.contains(s.path("systemId").asText())){
                service.set("system",service.remove("systemId"));
                renamed=true;
            }
        }
        StringBuilder notes=new StringBuilder(statement);
        int index=0;
        for(var item:model.path("relationships")){
            index++;
            if(!(item instanceof ObjectNode edge) || !edge.path("description").isTextual())return;
            String text=edge.path("description").textValue();
            if(text.codePointCount(0,text.length())<=500)continue;
            String from=edge.path("from").asText(""),to=edge.path("to").asText("");
            if(!from.matches("[A-Z][A-Z0-9_]{2,63}") || !to.matches("[A-Z][A-Z0-9_]{2,63}"))return;
            int limit=text.offsetByCodePoints(0,500), cut=0;
            var matcher=END.matcher(text);
            while(matcher.find() && matcher.end()<=limit)cut=matcher.end();
            if(cut==0)return;
            edge.put("description",text.substring(0,cut));
            notes.append("\nСвязь ").append(index).append(" (").append(from).append(" → ").append(to)
                 .append("):").append(text.substring(cut));
        }
        if((!renamed&&notes.length()==statement.length()) || notes.codePointCount(0,notes.length())>1500)return;
        String value=model.toString();
        if(value.length()>12000)return;
        var candidate=draft.deepCopy();
        ((ObjectNode)candidate.path("files")).put(FILE,value);
        for(var row:candidate.path("nodes"))if(id.equals(row.path("id").textValue()))((ObjectNode)row).put("statement",notes.toString());
        if(candidate.toString().length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)return;
        files.put(FILE,value);
        owner.put("statement",notes.toString());
        changed.add(id);
        changed.add("FILE:"+FILE);
    }
}
