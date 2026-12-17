package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import static org.junit.jupiter.api.Assertions.*;

class ReworkTraceTest {
    private final ObjectMapper json=new ObjectMapper();
    private final ObjectNode base=json.createObjectNode().put("a.js","// 🚀"+" ".repeat(600)+"\nlet a=1;let b=2;")
        .put("a.json","{\"n\":1}");
    private final ReworkReview review=new ReworkReview(json,new BpmnReviewFeedback.Scope("base","lead","op",
        List.of(new BpmnReviewFeedback.Remark("DOCUMENT","fix")),false),null,null,json.createObjectNode(),8,"key");
    private static class Store implements DocumentAssembly.Store{
        String raw;
        public String load(){return raw;}
        public void save(String s){raw=s;}
    }
    private final Store store=new Store();
    private static final String DONE="""
        {"resolutions":[{"id":"HUMAN-1","status":"APPLIED","rationale":"changed"}],"done":true}
        """;
    private DocumentAssembly.Result run(ObjectWorkspace.Send send){
        var body=json.createObjectNode();
        var rows=body.putArray("messages");
        rows.addObject().put("content","root");
        rows.addObject().put("content","{}");
        return ObjectWorkspace.run(json,store,send,body,"pin","code",true,"agent.rework",new HashMap<>(),base,
            new ObjectWorkspace.Pin("v","sha",Map.of()),review);
    }
    @Test void timerOnlyShowsAcknowledgedWritesAndNeverRawSources(){
        var key=new AgentTiming.Key("scope","team",UUID.randomUUID(),"task");
        run((req,op,w)->{
            var stop=AgentTiming.start(key,new CodexTiming(600,300));
            try{
                AgentTiming.observe(stop,w::progress);
                var first=AgentTiming.progress(key).rework();
                assertEquals(1,first.path("issues").intValue());
                assertEquals("HUMAN-1",first.at("/checklist/0/id").asText());
                assertFalse(first.has("delivered"));
                assertThrows(ApiError.class,()->w.stage("{\"files\":{\"a.js\":\"denied\"}}"));
                assertEquals(first,AgentTiming.progress(key).rework());
                w.stage("""
                    {"textEdits":[{"file":"a.js","before":"a=1","after":"a=123"}],
                     "replacements":[{"file":"a.json","pointer":"/n","value":2}],"files":{"b.js":"private draft"}}
                    """);
                var live=AgentTiming.progress(key).rework();
                assertEquals(1,live.path("delivered").asInt());
                assertEquals(0,live.path("answered").asInt(-1));
                assertEquals(2,live.path("edits").asInt());
                assertEquals(0,live.path("full").asInt(-1));
                assertEquals(1,live.path("created").asInt());
                assertEquals("/n",live.at("/paths/a.json/ops/0/pointer").asText());
                assertFalse(live.toString().contains("private draft"));
                assertFalse(live.toString().contains("a=123"));
                assertTrue(live.path("bytes").asInt()>0&&live.path("bytes").asInt()<live.path("equivalent").asInt());
                return new DocumentAssembly.Reply(DONE,"v","sha");
            }finally{stop.run();}
        });
        assertNull(AgentTiming.progress(key));
        assertEquals(1,review.transfers.path("answered").asInt());
        assertFalse(review.transfers.has("checklist"));
        assertEquals(2,review.transfers.path("edits").asInt());
    }
    @Test void recoveredFullFileIsNotNewTransportAndOffsetsIncludeEarlierEdits(){
        var old=json.createObjectNode();
        old.putObject("files").put("a.js",base.path("a.js").asText().replace("a=1","a=100"));
        store.raw=json.createObjectNode().put("protocol","objects-1").put("filled",1).put("revision","v").put("sha","sha")
            .put("binding",org.sdd.orchestrator.Workflow.hash("objects-1|pin")).put("draft",old.toString())
            .put("hash",org.sdd.orchestrator.Workflow.hash(old.toString())).toString();
        assertThrows(IllegalStateException.class,()->run((req,op,w)->{
            assertEquals(1,w.progress().path("converted").asInt());
            assertEquals(0,w.progress().path("edits").asInt(-1));
            w.stage("{\"textEdits\":[{\"file\":\"a.js\",\"before\":\"b=2\",\"after\":\"b=333\"}]}");
            throw new IllegalStateException("interrupted");
        }));
        run((req,op,w)->new DocumentAssembly.Reply(DONE,"v","sha"));
        var result=review.transfers;
        assertEquals(0,result.path("full").asInt(-1));
        assertEquals(1,result.path("edits").asInt());
        assertEquals(1,result.path("batchCount").asInt());
        assertEquals(2,result.path("restored").asInt());
        var edit=result.at("/paths/a.js/ops/0");
        assertEquals(edit.path("offset").asInt()+2,edit.path("newOffset").asInt());
    }
    @Test void chunksCountOnceAndRewritesAreExplicit(){
        review.rewrites.add("a.js");
        run((req,op,w)->{
            w.stage("{\"chunks\":[{\"file\":\"a.js\",\"text\":\"part1\",\"last\":false}]}");
            assertEquals(1,w.progress().path("open").asInt());
            assertFalse(w.progress().has("equivalent"));
            w.stage("{\"chunks\":[{\"file\":\"a.js\",\"text\":\"part2\",\"last\":true}]}");
            return new DocumentAssembly.Reply(DONE,"v","sha");
        });
        assertEquals(1,review.transfers.path("full").asInt());
        assertEquals(2,review.transfers.at("/paths/a.js/chunks").asInt());
    }
    @Test void partialPageReadIsNotDelivery(){
        var paged=new ReworkReview(json,new BpmnReviewFeedback.Scope("base","lead","op",
            List.of(new BpmnReviewFeedback.Remark("DOCUMENT","a".repeat(1850)),
            new BpmnReviewFeedback.Remark("REQ_ONE","b".repeat(1850))),false),null,null,json.createObjectNode(),8,"key");
        var wire=json.createObjectNode();
        var messages=wire.putArray("messages");
        messages.addObject().put("content","root");
        messages.addObject().put("content","{}");
        var delivery=paged.attach(json,wire,json.createObjectNode());
        delivery.accept("assignment","requiredReview",delivery.entry.sha(),0);
        var report=paged.progress(json.createObjectNode(),delivery,false);
        assertEquals(1,report.path("read").asInt());
        assertFalse(report.has("delivered"));
        delivery.accept("assignment","requiredReview",delivery.entry.sha(),3500);
        assertEquals(2,paged.progress(json.createObjectNode(),delivery,false).path("delivered").asInt());
    }
}
