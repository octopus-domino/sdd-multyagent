package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class InferenceRecoveryTest {
    static final String CHECK="bpmn-collective-reply-checks";
    static final String EXIT="model-gateway-http-502-codex-adapter-http-502-codex-exit-error";
    static final String HASH="a".repeat(64);
    static final BpmnAgentRetry.Policy POLICY=BpmnAgentRetry.Policy.read(Map.of());
    static Map<String,Object> history(){
        var auto=BpmnAgentRetry.rejection(Map.of(),1,CHECK,HASH,Map.of("checks",1),true);
        var second=BpmnAgentRetry.record(work(2,CHECK,auto),"operator","confirmed");
        return BpmnAgentRetry.record(work(3,EXIT,second),"operator","CLI exited");
    }
    static Work work(int attempt,String code,Map<String,Object> result){
        return new Work("review","a","collective.review","AGENT","worker","UNKNOWN",
            Map.of("revision",2),HASH,result,null,attempt,code);
    }
    @Test void existingReviewCanRecoverOnceAndPreservesHistory(){
        var w=work(4,CHECK,history());
        var v=BpmnAgentRetry.view(w,POLICY);
        assertEquals(new BpmnAgentRetry.Counts(1,3,3,""),v.counts());
        assertFalse(v.canRetry());
        assertTrue(v.canRebuild());
        var reopened=BpmnAgentRetry.rebuild(w,POLICY,"operator");
        assertTrue(BpmnAgentRetry.correction(reopened).contains("verifyIds"));
        assertEquals(4,((List<?>)((Map<?,?>)reopened.get("_sdd")).get("agentRetryHistory")).size());
        for(int i=5;i<=7;i++){
            var next=work(i,CHECK,reopened);
            assertFalse(BpmnAgentRetry.canRebuild(next,POLICY));
            assertEquals(i<7,BpmnAgentRetry.allowed(next));
            if(i<7)reopened=BpmnAgentRetry.record(next,"operator","confirmed");
        }
        assertFalse(BpmnAgentRetry.canRebuild(work(4,"bpmn-agent-protected-human-content",history()),POLICY));
    }
    @Test void outagesDoNotChargeTheCorrectionAllowance(){
        for(String code:List.of(EXIT,EXIT.replace("error","quota-1"),"model-gateway-http-429","codex-timeout")){
            var v=BpmnAgentRetry.view(work(4,code,history()),POLICY);
            assertEquals(new BpmnAgentRetry.Counts(2,2,3,""),v.counts());
            assertTrue(v.canRetry());assertFalse(v.canRebuild());
        }
        var prior=BpmnAgentRetry.record(work(1,EXIT,Map.of()),"operator","confirmed");
        var failure=new ModelResponseProcessor.Rejected(ApiError.invalid(CHECK),"{}",null,List.of());
        assertTrue(BpmnAgentRetry.correct(work(2,null,prior),POLICY,failure));
    }
    @Test void compactSnapshotWithoutGatewayUsesOnlyLegacyRepair(){
        var policy=new SharedStoryContext.Policy("COMPACT",48000,2048,true,true);
        var story=new SharedStoryContext(policy,"saved",Map.of());
        var metrics=new HashMap<String,Object>();
        String ambiguous="{\"a\":1 \"b\":2}";
        assertEquals(ambiguous,FormatRepair.apply(null,story,null,ambiguous,"qa","code",null,null,metrics));
        assertTrue(metrics.isEmpty());
        assertEquals("{\"a\":1}",FormatRepair.apply(null,story,null,"{\"a\":1,}","qa","code",null,null,metrics));
        assertTrue(metrics.containsKey("beforeFormatSha256"));
    }
    @Test void oldRunsRepairOnlyUnambiguousShapes(){
        var json=new ObjectMapper();
        var expected=List.of(new BpmnCollectiveReview.Issue("qa-1","first","qa","lead","AAA","MAJOR","Missing","Fix"));
        var raw="""
            {"checks":{"issueId":"qa-1","status":"open","target":"AAA","reason":"remaining"}}
            """;
        var metrics=new HashMap<String,Object>();
        String normalized=FormatRepair.apply(null,null,null,"\u0060\u0060\u0060json\n"+raw+"\u0060\u0060\u0060",
            "qa","implementation-plan",null,null,metrics);
        assertTrue(metrics.containsKey("beforeFormatSha256"));
        assertEquals("OPEN",CollaborationEngine.verify(json,FormatRepair.checks(normalized,expected),expected).checks().getFirst().get("status"));
        for(String bad:List.of(raw.replace("qa-1","unknown"),raw.replace("AAA","BBB"),raw.replace("open","APPLIED"),
                raw.replace("issueId","id\":\"different\",\"issueId"))){
            assertEquals(bad,FormatRepair.checks(bad,expected));
            assertThrows(ApiError.class,()->CollaborationEngine.verify(json,bad,expected));
        }
    }
}
