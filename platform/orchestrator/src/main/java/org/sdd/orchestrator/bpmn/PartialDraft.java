package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Partition only a parsed, bound reply. A file (including its fragments) or node ID
 * is one indivisible unit. A rejected resolution never certifies a partial result. */
final class PartialDraft {
    private PartialDraft(){}
    private static final Set<String> ARRAY=Set.of("chunks","sections","textEdits","replacements","nodes");
    static Map<String,List<ObjectNode>> groups(List<ObjectNode> frames){
        Map<String,List<ObjectNode>> groups=new LinkedHashMap<>();
        for(var frame:frames){
            if(frame.has("piece")||frame.has("keepOriginal")||frame.has("omitRejected")||
                frame.has("planRows")||frame.has("caseGroups")||!frame.findValues("$part").isEmpty())return Map.of();
            for(var entry:frame.properties()){
                String key=entry.getKey();
                var value=entry.getValue();
                if(key.equals("meta")||key.equals("fields")){
                    add(groups,"HEADER",frame.objectNode().set(key,value));
                }else if(key.equals("files")&&value.isObject()){
                    for(var file:value.properties()){
                        var single=frame.objectNode();
                        single.putObject("files").set(file.getKey(),file.getValue());
                        add(groups,"FILE:"+file.getKey(),single);
                    }
                }else if(ARRAY.contains(key)){
                    Iterable<JsonNode> rows=value.isObject()?List.<JsonNode>of(value):value;
                    for(JsonNode row:rows){
                        boolean node=key.equals("nodes");
                        String id=node?(row.isArray()?row.path(1):row.path("id")).asText(""):row.path("file").asText("");
                        if(id.isBlank()||id.length()>160)continue;
                        var single=frame.objectNode();
                        single.putArray(key).add(row);
                        add(groups,(node?"NODE:":"FILE:")+id,single);
                    }
                }else if(!key.equals("resolutions"))return Map.of();
            }
        }
        return groups;
    }
    private static void add(Map<String,List<ObjectNode>> groups,String id,ObjectNode row){
        groups.computeIfAbsent(id,k->new ArrayList<>()).add(row);
    }
}
