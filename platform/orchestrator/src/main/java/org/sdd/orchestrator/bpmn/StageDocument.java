package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;

/** Append-only paths. Preserve the exact approved bytes alongside a readable GitHub view. */
record StageDocument(String type,String digest,String path,Map<String,String> files) {
    static StageDocument create(ObjectMapper mapper,String type,String raw) {
        if(!BpmnProductOperations.artifactType(type))throw ApiError.invalid("bpmn-document-type");
        Input.rejectKeyMaterial(raw);
        JsonNode value=BpmnReviewFeedback.parse(mapper,raw);
        if(!type.equals(value.path("stepId").asText()))throw ApiError.invalid("bpmn-document-type");
        String digest=Workflow.hash(raw),path="docs/"+type+"/"+digest;
        StringBuilder text=new StringBuilder("# ").append("requirements".equals(type)?"Требования / ТЗ":type)
            .append("\n\n[JSON](artifact.json) · SHA-256 `").append(digest).append("`\n");
        // Indentation makes user-supplied Markdown, images, links and HTML inert.
        for(JsonNode node:value.path("nodes")){
            text.append("\n---\n\n");
            for(String key:List.of("id","title","statement","links")){
                JsonNode field=node.get(key);
                if(field!=null)block(text,field.isTextual()?field.asText():field.toString());
            }
        }
        try{block(text.append("\n## Полная редакция\n\n"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(value));}
        catch(Exception invalid){throw ApiError.invalid("bpmn-document-format");}
        return new StageDocument(type,digest,path,Map.of(path+"/README.md",text.toString(),path+"/artifact.json",raw));
    }
    private static void block(StringBuilder out,String input){
        input.lines().forEach(line->out.append("    ").append(line).append('\n'));
        out.append('\n');
    }
    static String blob(String content){
        byte[] bytes=content.getBytes(StandardCharsets.UTF_8);
        try{
            var hash=MessageDigest.getInstance("SHA-1");
            hash.update(("blob "+bytes.length+"\0").getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(hash.digest(bytes));
        }catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    boolean present(JsonNode tree){
        int found=0;
        for(var entry:tree.path("tree")){
            String name=entry.path("path").asText();
            if(!name.startsWith(path+"/"))continue;
            if(!files.containsKey(name)||!"100644".equals(entry.path("mode").asText())||
                !"blob".equals(entry.path("type").asText())||!blob(files.get(name)).equals(entry.path("sha").asText()))
                throw ApiError.invalid("bpmn-document-conflict");
            found++;
        }
        if(found!=0&&found!=files.size())throw ApiError.invalid("bpmn-document-conflict");
        return found>0;
    }
}
