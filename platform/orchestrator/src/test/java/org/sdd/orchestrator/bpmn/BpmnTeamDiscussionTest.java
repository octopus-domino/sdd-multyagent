package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Consultation;
import static org.junit.jupiter.api.Assertions.*;

class BpmnTeamDiscussionTest {
    private Consultation turn(String role,String question,String state,String mode){
        return new Consultation(UUID.randomUUID(),role,question,state,"Real answer from "+role,"a".repeat(64),Map.of("mode",mode),"2026-01-01T00:00:00Z");
    }
    @Test void ownTwinAndExplicitTeamModeHaveDifferentRecipientRules(){
        assertEquals("analyst",BpmnTeamDiscussion.recipient("analyst","",false));
        assertEquals("qa",BpmnTeamDiscussion.recipient("analyst","qa",true));
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.recipient("analyst","qa",false));
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.recipient("analyst","developer",true));
    }
    @Test void completeRoundUsesConfiguredOwnerAndVerifiedPredecessors(){
        var roles=List.of("analyst","developer","sdet","qa");
        var turns=new ArrayList<Consultation>();String hash="a".repeat(64);
        for(String role:roles){
            var predecessors=turns.stream().map(t->t.id().toString()).toList();
            turns.add(new Consultation(UUID.randomUUID(),role,"q","COMPLETE","actual answer",hash,
                Map.of("mode","TEAM_DISCUSSION","inputConsultationIds",predecessors),"2026-01-01T00:00:00Z"));
        }
        assertEquals(4,BpmnTeamDiscussion.completedRound(turns,roles,turns.getLast().id(),hash).size());
        assertEquals(3,BpmnTeamDiscussion.context(turns.subList(0,3),"q","qa",true,roles).size());
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.completedRound(turns,roles,turns.getLast().id(),"b".repeat(64)));
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.completedRound(turns,roles,turns.getFirst().id(),hash));
    }
    @Test void actualPriorRepliesAreRequiredAndPassedInOrder(){
        var architect=turn("architect","question","COMPLETE","TEAM_DISCUSSION");
        var qa=turn("qa","question","COMPLETE","TEAM_DISCUSSION");
        assertTrue(BpmnTeamDiscussion.context(List.of(),"question","architect",true).isEmpty());
        var first=BpmnTeamDiscussion.context(List.of(architect),"question","qa",true);
        assertEquals(architect.answer(),first.getFirst().get("answer"));
        var synthesis=BpmnTeamDiscussion.context(List.of(architect,qa),"question","analyst",true);
        assertEquals(List.of("architect","qa"),synthesis.stream().map(x->x.get("role")).toList());
        assertEquals(List.of(architect.id().toString(),qa.id().toString()),synthesis.stream().map(x->x.get("id")).toList());
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.context(List.of(architect),"other","qa",true));
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.context(List.of(qa,architect),"question","analyst",true));
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.context(List.of(turn("architect","question","UNKNOWN","TEAM_DISCUSSION")),"question","qa",true));
        assertThrows(ApiError.class,()->BpmnTeamDiscussion.context(List.of(turn("architect","question","COMPLETE","CONSULTATION")),"question","qa",true));
    }
}
