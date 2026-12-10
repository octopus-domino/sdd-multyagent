package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DependencyPlannerTest {
    private static Workflow.Run gate(Workflow.Run run, UUID context) {
        if("STORY".equals(run.approvalPhase()))run=Workflow.afterArtifactApproval(run);
        while(run.status()==Workflow.Status.READY) {
            run=Workflow.claim(run);
            var step=Workflow.steps(run).get(run.step());
            String id=step.id().replace('-','_').toUpperCase(java.util.Locale.ROOT);
            String content="{\"nodes\":[{\"id\":\""+id+"\",\"links\":[]}]}";
            var validation=new Workflow.Validation("receipt",run.snapshotSha256(),"policy","bundle","PASS",List.of());
            run=Workflow.validatedSuccess(run,context,new Workflow.Draft(step.id(),step.role(),step.stage(),
                run.attempts(),content,Workflow.hash(content),"model","hash","contract",validation));
            run=Workflow.afterArtifactApproval(run);
        }
        return run;
    }
    @Test void independentDeveloperReviewCanBeRecheckedWithoutRegenerating() {
        var run=Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"author","digest");
        UUID context=UUID.randomUUID();
        run=gate(run,context);
        run=gate(Workflow.decide(run,"human",run.snapshotSha256(),"APPROVE","ref",null,null),context);
        var independent=DependencyPlanner.independent(run,"quality-review",new ObjectMapper());
        assertTrue(independent.contains("developer-review"));
        assertFalse(independent.contains("architecture-review"));
        assertFalse(independent.contains("pr-review"));
        var target=run.current().stream().filter(d->d.stepId().equals("quality-review")).findFirst().orElseThrow();
        var next=Workflow.reworkFrom(run,"human",run.snapshotSha256(),target.stepId(),target.attempt(),target.sha256(),"fix",independent);
        assertEquals(List.of("developer-review"),next.reuse().stream().map(Workflow.Draft::stepId).toList());
        assertEquals("quality-review",Workflow.steps(next).get(next.step()).id());
        assertEquals(run.history(),next.history());
    }
    @Test void missingSpecializedReceiptCannotPass() {
        var common=List.of(new Workflow.ValidationCheck("TRC-GRAPH","sdd","PASS","bundle","ok"),
                           new Workflow.ValidationCheck("TRC-SPHINX","sphinx-needs","PASS","bundle","ok"));
        assertTrue(ArtifactValidation.requiredChecks("requirements",common));
        assertTrue(ArtifactValidation.requiredChecks("architecture",common));
        assertFalse(ArtifactValidation.requiredChecks("architecture-model",common));
        assertFalse(ArtifactValidation.requiredChecks("api",common));
        assertFalse(ArtifactValidation.requiredChecks("code",common));
        assertFalse(ArtifactValidation.requiredChecks("deployment",common));
    }
}
