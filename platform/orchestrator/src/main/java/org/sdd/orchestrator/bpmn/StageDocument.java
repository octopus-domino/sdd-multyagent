package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;

/** One cumulative OpenSpec change per run. Git commits preserve prior accepted revisions. */
record StageDocument(String type,String digest,String path,Map<String,String> files) {
    static StageDocument create(ObjectMapper mapper,UUID run,String service,String type,Map<String,String> completed){
        if(!completed.containsKey(type))throw ApiError.invalid("bpmn-document-type");
        var files=new BpmnOpenSpec(mapper,service).stages(run,completed);
        String target=switch(type){
            case "requirements" -> "specs/"+service+"/spec.md";
            case "implementation-plan" -> "tasks.md";
            default -> BpmnOpenSpec.DESIGN.contains(type)?"design.md":"evidence/"+type+".md";
        };
        return new StageDocument(type,Workflow.hash(completed.get(type)),BpmnOpenSpec.root(run)+target,files);
    }
    static String blob(String content){
        byte[] bytes=content.getBytes(StandardCharsets.UTF_8);
        try{
            var hash=MessageDigest.getInstance("SHA-1");
            hash.update(("blob "+bytes.length+"\0").getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(hash.digest(bytes));
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    static String signature(Map<String,String> blobs){
        return Workflow.hash(new TreeMap<>(blobs).toString());
    }
    String signature(){
        Map<String,String> blobs=new TreeMap<>();
        files.forEach((path,value)->blobs.put(path,blob(value)));
        return signature(blobs);
    }
    static Map<String,String> existing(JsonNode tree){
        Map<String,String> blobs=new TreeMap<>();
        for(var entry:tree.path("tree")){
            String name=entry.path("path").asText();
            if(!name.startsWith("openspec/")||"tree".equals(entry.path("type").asText()))continue;
            if(!"100644".equals(entry.path("mode").asText())||!"blob".equals(entry.path("type").asText()))
                throw ApiError.invalid("bpmn-document-conflict");
            blobs.put(name,entry.path("sha").asText());
        }
        return blobs;
    }
}
