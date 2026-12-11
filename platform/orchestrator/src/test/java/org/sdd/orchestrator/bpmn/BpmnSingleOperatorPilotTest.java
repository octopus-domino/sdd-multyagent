package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BpmnSingleOperatorPilotTest {
    private static final String HEAD="a".repeat(40);
    private static final String OLD="b".repeat(40);
    private static final ObjectMapper M=new ObjectMapper();
    private static BpmnGitHubExecutor.Config config(){
        return new BpmnGitHubExecutor.Config("octopus-domino/sdd-calculator-pilot",1492867049L,"main",OLD,Set.of("octopus-domino"),BpmnGitHubExecutor.Acceptance.SINGLE_OPERATOR_PILOT,true);
    }
    private static JsonNode pr(String state){return M.createObjectNode().put("state",state).put("merged",false);}
    private static JsonNode comment(long id,String actor,String association,String body){
        var c=M.createObjectNode().put("id",id).put("author_association",association).put("body",body);
        c.putObject("user").put("login",actor);return c;
    }
    @Test void ownerDecisionBoundToCurrentHead(){
        var rows=List.of(comment(1,"octopus-domino","OWNER","SDD-PILOT ACCEPT "+OLD),
            comment(2,"outsider","NONE","SDD-PILOT ACCEPT "+HEAD),
            comment(3,"octopus-domino","NONE","SDD-PILOT ACCEPT "+HEAD));
        assertEquals("WAITING",BpmnGitHubExecutor.pilotDecision(config(),pr("open"),rows,HEAD).decision());
        var decision=BpmnGitHubExecutor.pilotDecision(config(),pr("open"),List.of(comment(4,"octopus-domino","OWNER","SDD-PILOT ACCEPT "+HEAD)),HEAD);
        assertEquals("APPROVE",decision.decision());
        assertTrue(decision.feedback().contains("НЕ независимое ревью"));
    }
    @Test void reworkAndNewRevision(){
        var ok=comment(1,"octopus-domino","OWNER","SDD-PILOT ACCEPT "+HEAD);
        var rework=comment(2,"octopus-domino","OWNER","SDD-PILOT REWORK "+HEAD+"\nFix error handling");
        var decision=BpmnGitHubExecutor.pilotDecision(config(),pr("open"),List.of(ok,rework),HEAD);
        assertEquals("REWORK",decision.decision());
        assertTrue(decision.feedback().contains("Fix error handling"));
        assertEquals("WAITING",BpmnGitHubExecutor.pilotDecision(config(),pr("open"),List.of(ok,rework),OLD).decision());
        assertEquals("WAITING",BpmnGitHubExecutor.pilotDecision(config(),pr("closed"),List.of(ok),HEAD).decision());
    }
    @Test void cannotUseOutsideExplicitOwnerAndRepo(){
        assertThrows(IllegalArgumentException.class,()->new BpmnGitHubExecutor.Config("other/project",1492867049L,"main",OLD,Set.of("octopus-domino"),BpmnGitHubExecutor.Acceptance.SINGLE_OPERATOR_PILOT,true));
        assertThrows(IllegalArgumentException.class,()->new BpmnGitHubExecutor.Config("octopus-domino/sdd-calculator-pilot",1492867049L,"main",OLD,Set.of("other"),BpmnGitHubExecutor.Acceptance.SINGLE_OPERATOR_PILOT,true));
        assertThrows(IllegalArgumentException.class,()->new BpmnGitHubExecutor.Config("octopus-domino/sdd-calculator-pilot",1492867049L,"main",OLD,Set.of("octopus-domino"),BpmnGitHubExecutor.Acceptance.SINGLE_OPERATOR_PILOT,false));
    }
}
