package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StageDocumentTest {
    final ObjectMapper mapper=new ObjectMapper();
    String message="";
    final String raw="""
        {"schemaVersion":"1.0","stepId":"requirements","title":"UI","summary":"UI","files":{},"nodes":[
        {"id":"REQ_UI","kind":"REQUIREMENT","title":"UI","statement":"Проверить UI","links":[]},
        {"id":"AC_UI","kind":"CRITERION","title":"UI","statement":"Проверить UI","links":["REQ_UI"]}]}
        """;
    final String base="a".repeat(40),next="b".repeat(40),tree="c".repeat(40);
    final UUID run=UUID.randomUUID();
    final String branch="sdd-docs/"+run;
    boolean published;
    int writes;
    ObjectNode saved=empty();
    ObjectNode empty(){
        var value=mapper.createObjectNode().put("sha",tree).put("truncated",false);
        value.putArray("tree");
        return value;
    }
    JsonNode sha(String hash){return mapper.createObjectNode().put("sha",hash);}
    JsonNode exchange(String method,String path,JsonNode body){
        if(!method.equals("GET"))writes++;
        if(path.isEmpty())return mapper.valueToTree(Map.of("id",1,"full_name","team/product","private",true,"archived",false));
        if(path.equals("/git/ref/heads/"+branch))return published?
            mapper.valueToTree(Map.of("ref","refs/heads/"+branch,"object",sha(next))):null;
        if(path.equals("/compare/"+base+"..."+next))return mapper.valueToTree(Map.of("merge_base_commit",sha(base)));
        for(var hash:List.of(base,next)){
            if(path.equals("/git/commits/"+hash))return mapper.valueToTree(Map.of("sha",hash,"message",message,"tree",sha(hash.equals(base)?base:tree)));
        }
        if(path.equals("/git/trees/"+base+"?recursive=1"))return empty().put("sha",base);
        if(path.equals("/git/trees/"+tree+"?recursive=1"))return saved;
        if(path.equals("/git/trees")){
            assertEquals(published?tree:base,body.path("base_tree").asText());
            for(var entry:body.path("tree")){
                String content=entry.path("content").asText();
                if(entry.path("path").asText().endsWith(".json"))assertEquals(published?raw.replace("requirements","architecture"):raw,content);
                assertTrue(entry.path("path").asText().startsWith("openspec/"));
                saved.withArray("tree").add(entry.<ObjectNode>deepCopy().put("sha",StageDocument.blob(content)));
            }
            return sha(tree);
        }
        if(path.equals("/git/commits")){
            message=body.path("message").asText();
            assertEquals(published?next:base,body.at("/parents/0").asText());
            return sha(next);
        }
        if(path.equals("/git/refs/heads/"+branch)){
            assertTrue(published);
            assertEquals("PATCH",method);
            assertFalse(body.path("force").asBoolean(true));
            return sha(next);
        }
        if(path.equals("/git/refs")){
            assertEquals("refs/heads/"+branch,body.path("ref").asText());
            published=true;
            return sha(next);
        }
        throw new AssertionError(path);
    }
    @Test void exactGitReadbackAndRetryAfterLostResponse(){
        var config=new BpmnGitHubExecutor.Config("team/product",1,"main",base,Set.of("peer"),BpmnGitHubExecutor.Acceptance.REVIEW);
        var git=spy(new BpmnGitHubExecutor(config,"x".repeat(30),mapper,"pom"));
        doAnswer(c->exchange(c.getArgument(0),c.getArgument(1),c.getArgument(2))).when(git).request(anyString(),anyString(),any(),anyBoolean());
        var doc=StageDocument.create(mapper,run,"calculator","requirements",Map.of("requirements",raw));
        var first=git.publishDocument(run,doc);
        assertEquals(branch,first.get("branch"));
        assertTrue(first.get("url").endsWith("/specs/calculator/spec.md"));
        assertEquals(first,git.publishDocument(run,doc));
        assertEquals(3,writes);
        var second=StageDocument.create(mapper,run,"calculator","architecture",
            Map.of("requirements",raw,"architecture",raw.replace("requirements","architecture")));
        git.publishDocument(run,second);
        assertEquals(6,saved.path("tree").size());
        assertThrows(ApiError.class,()->git.publishDocument(run,doc));
        ((ObjectNode)saved.at("/tree/0")).put("sha",base);
        assertThrows(ApiError.class,()->git.publishDocument(run,second));
        assertEquals(6,writes);
    }
    @Test void failuresIdentifyTheOperationWithoutLeakingThePath(){
        assertEquals("bpmn-git-api-tree-403",BpmnGitHubExecutor.gitFailure("POST","/git/trees","403"));
        assertEquals("bpmn-git-api-update-422",BpmnGitHubExecutor.gitFailure("PATCH","/git/refs/heads/private","422"));
        assertEquals("bpmn-git-api-read-timeout",BpmnGitHubExecutor.gitFailure("GET","/git/ref/heads/private","timeout"));
    }
    @Test void gitBlobUsesByteLength(){
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391",StageDocument.blob(""));
        assertEquals("34829c904938351a78e4287066df9b7a49465114",StageDocument.blob("ТЗ"));
    }
}
