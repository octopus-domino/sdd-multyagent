package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.springframework.http.HttpStatus;
import static org.junit.jupiter.api.Assertions.*;

class BpmnDecisionTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private Work row(String id,String op,Map<String,Object> meta){
        return new Work(id,id,op,"AGENT","worker","COMPLETE",Map.of("artifact","raw"),"hash",
            Map.of("artifact","raw","reviewAction","HUMAN","_sdd",meta),"worker");
    }
    @Test void decisionsKeepEachSourceWithoutRepeatingProposalsOrTurningQuestionsIntoTechnicalTasks(){
        var evidence=new BpmnProductEvidence(mapper);
        var qa=new BpmnCollectiveReview.Issue("qa-1","t1","qa","analyst","DOC","QUESTION","When?","After tests","DATE");
        var peer=new BpmnCollectiveReview.Issue("architect-1","t2","architect","analyst","DOC","QUESTION","When?","After tests","DATE");
        var other=new BpmnCollectiveReview.Issue("qa-2","t1","qa","analyst","DOC","QUESTION","When?","Before tests","DATE");
        var risk=new BpmnCollectiveReview.Issue("qa-3","t1","qa","analyst","DOC","BLOCKER","Risk","After tests","RISK");
        var tech=new BpmnCollectiveReview.Issue("qa-4","t1","qa","analyst","DOC","MINOR","Typo","Correct","TEXT");
        var issues=List.of(qa,peer,other,risk,tech);
        var round=new BpmnCollectiveReview.Round(row("owner","agent.execute",Map.of()),List.of(),issues,0,false,0,false,false);
        var decisions=BpmnCollectiveReview.decisions(mapper,evidence,List.of(),round);
        assertEquals(4,decisions.size());
        var packet=DecisionConsolidation.prepare(decisions,issues);
        assertEquals(2,packet.questions().size());
        var options=packet.questions().getFirst().options();
        assertEquals(2,options.size());
        assertEquals(List.of("qa","architect"),options.getFirst().roles());
        assertEquals(List.of(tech),packet.technical());
    }
    @Test void ownerOpenSurvivesSilentReviewAndApprovalCannotCarry(){
        var evidence=new BpmnProductEvidence(mapper);
        var open=new BpmnCollectiveReview.Issue("qa-1","t","qa","analyst","REQ_UI","QUESTION","Which UI?","Web","SCOPE");
        var fixed=new BpmnCollectiveReview.Issue("qa-2","t","qa","analyst","REQ_NUM","MAJOR","Limit","21","SIZE");
        var owner=row("owner","collective.integrate",Map.of("artifactType","requirements","issues",List.of(open,fixed),
            "inference",Map.of("resolutions",List.of(Map.of("id","qa-1","status","OPEN"),Map.of("id","qa-2","status","APPLIED")))));
        var round=new BpmnCollectiveReview.Round(owner,List.of(),List.of(),1,false,1,false,false);
        var decisions=BpmnCollectiveReview.decisions(mapper,evidence,List.of(owner),round);
        assertEquals(List.of(open),decisions);
        var plan=row("plan","collective.plan",Map.of("producerTaskId","owner","artifactType","requirements","decisions",decisions));
        assertTrue(BpmnCollectiveReview.pending(evidence,List.of(owner,plan),"requirements","raw"));
        assertFalse(BpmnCollectiveReview.pending(evidence,List.of(owner,plan,row("new","agent.rework",Map.of("artifactType","requirements"))),"requirements","raw"));
    }
    @Test void boundedBackoffOnlyForExplicitRefusal(){
        var count=new AtomicInteger();var delays=new ArrayList<Long>();
        String result=BpmnCapacity.bounded(()->{
            if(count.incrementAndGet()<3)throw new ApiError(HttpStatus.TOO_MANY_REQUESTS,"busy");
            return "OK";
        },Set.of("busy"),delays::add);
        assertEquals("OK",result);assertEquals(List.of(750L,1500L),delays);
        assertThrows(ApiError.class,()->BpmnCapacity.bounded(()->{throw new ApiError(HttpStatus.BAD_GATEWAY,"busy");},Set.of("busy"),delays::add));
        assertEquals(2,delays.size());
    }
    @Test void longCommentRequiresEveryExactPartAndNoDuplicate(){
        UUID run=UUID.randomUUID(),op=UUID.randomUUID();
        String body="я".repeat(8999)+"😀"+"@".repeat(3000);
        var parts=KaneoTaskExecutor.comments(run,op,"Title",body);
        assertTrue(parts.size()>1);
        var rows=mapper.createArrayNode();
        StringBuilder reconstructed=new StringBuilder();
        for(String text:parts){
            assertTrue(text.length()<=10000);assertFalse(text.contains("@"));
            reconstructed.append(text.substring(text.indexOf("\n\n")+2));
            rows.addObject().put("taskId","t").put("content",text);
        }
        assertEquals(body.replace("@","\\u0040"),reconstructed.toString());
        KaneoTaskExecutor.verifyComments(rows,"t",parts,Map.of());
        rows.add(rows.get(0));
        assertThrows(ApiError.class,()->KaneoTaskExecutor.verifyComments(rows,"t",parts,Map.of()));
        rows.remove(0);rows.remove(0);
        assertThrows(ApiError.class,()->KaneoTaskExecutor.verifyComments(rows,"t",parts,Map.of()));
    }
}
