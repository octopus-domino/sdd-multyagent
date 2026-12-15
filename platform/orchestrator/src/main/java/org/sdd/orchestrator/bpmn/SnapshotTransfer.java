package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import org.sdd.common.*;

/** Immutable ordered file index. Only the authenticated host stages content, never the container. */
record SnapshotTransfer(LocalJsonClient client,String endpoint,String token,String resource) {
    static final Map<String,Integer> CAPACITY=Map.of("small",2<<20,"standard",8<<20,"large",32<<20);
    private ArrayNode upload(ObjectNode request,byte[] content,Set<String> seen){
        var hashes=request.arrayNode();
        var stage=request.objectNode().put("runId",request.required("runId").asText()).put("profile",request.required("profile").asText());
        String path="artifact-verify".equals(stage.get("profile").asText())?"/v1/tools/stage-validation":"/v1/tools/stage";
        for(int start=0;start<content.length;start+=131072){
            byte[] chunk=Arrays.copyOfRange(content,start,Math.min(start+131072,content.length));
            String sha;
            try{sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chunk));}
            catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
            hashes.add(sha);
            if(!seen.add(sha))continue;
            stage.put("sha256",sha).putNull("data");
            var result=client.post(endpoint,path,stage.deepCopy(),token,30).body();
            if(!result.path("present").asBoolean()){
                stage.put("data",Base64.getEncoder().encodeToString(chunk));
                result=client.post(endpoint,path,stage.deepCopy(),token,30).body();
            }
            if(!sha.equals(result.path("sha256").asText())||!result.path("present").asBoolean())
                throw ApiError.unavailable("snapshot-stage-unconfirmed");
        }
        return hashes;
    }
    void stage(ObjectNode request){
        var files=(ObjectNode)request.required("files");
        long bytes=0;
        for(var item:files)bytes+=Input.utf8Bytes(item.asText());
        if(files.size()>8192||bytes>CAPACITY.getOrDefault(resource,0))throw ApiError.invalid("snapshot-capacity");
        var seen=new HashSet<String>();
        var index=request.objectNode();
        files.fields().forEachRemaining(e->index.set(e.getKey(),upload(request,e.getValue().asText().getBytes(StandardCharsets.UTF_8),seen)));
        request.remove("files");
        request.put("resource",resource).set("manifest",upload(request,index.toString().getBytes(StandardCharsets.UTF_8),seen));
    }
}
