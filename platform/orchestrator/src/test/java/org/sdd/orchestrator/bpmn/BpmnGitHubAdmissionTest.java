package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BpmnGitHubAdmissionTest {
    private static final String REPO="octopus-domino/sdd-calculator-pilot";
    private static final long ID=1492867049L;
    private static BpmnGitHubExecutor.Config config(boolean allowPublic){
        return new BpmnGitHubExecutor.Config(REPO,ID,"main","a".repeat(40),Set.of("reviewer"),BpmnGitHubExecutor.Acceptance.REVIEW,allowPublic);
    }
    @Test void publicRequiresExplicitExactAdmission(){
        var row=new ObjectMapper().createObjectNode().put("id",ID).put("full_name",REPO).put("private",false).put("archived",false);
        assertFalse(BpmnGitHubExecutor.repositoryAdmitted(config(false),row));
        assertTrue(BpmnGitHubExecutor.repositoryAdmitted(config(true),row));
        row.put("id",ID+1);
        assertFalse(BpmnGitHubExecutor.repositoryAdmitted(config(true),row));
        row.put("id",ID).put("archived",true);
        assertFalse(BpmnGitHubExecutor.repositoryAdmitted(config(true),row));
        row.put("archived",false).remove("private");
        assertFalse(BpmnGitHubExecutor.repositoryAdmitted(config(true),row));
    }
    @Test void otherRepositoriesCannotOptIntoPublic(){
        assertThrows(IllegalArgumentException.class,()->new BpmnGitHubExecutor.Config("other/project",ID,"main","a".repeat(40),Set.of("reviewer"),BpmnGitHubExecutor.Acceptance.REVIEW,true));
        assertThrows(IllegalArgumentException.class,()->new BpmnGitHubExecutor.Config(REPO,ID+1,"main","a".repeat(40),Set.of("reviewer"),BpmnGitHubExecutor.Acceptance.REVIEW,true));
    }
    @Test void privateDefaultStillWorks(){
        var row=new ObjectMapper().createObjectNode().put("id",ID).put("full_name",REPO).put("private",true).put("archived",false);
        assertTrue(BpmnGitHubExecutor.repositoryAdmitted(config(false),row));
    }
}
