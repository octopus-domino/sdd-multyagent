package org.sdd.orchestrator;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Проверяет человеческие границы чистого автомата. */
class WorkflowTest {
    /** Запуск не может перескочить непосредственно к утверждению. */
    @Test void cannotApproveBeforeGate() {
        var run=Workflow.create(UUID.randomUUID(),"US","service","story","query",true,"author","digest");
        assertThrows(IllegalStateException.class,()->Workflow.decide(run,"reviewer",run.snapshotSha256(),"APPROVE","ref","ref",null));
        assertEquals(Workflow.Status.WAITING_HUMAN,run.status());
        assertEquals("STORY",run.approvalPhase());
        assertThrows(IllegalStateException.class,()->Workflow.claim(run));
    }

    /** Сбой не запускает повтор автоматически и не сбрасывает бюджет. */
    @Test void explicitRetry() {
        var run=Workflow.create(UUID.randomUUID(),"US","service","story","query",false,"author","digest");
        var blocked=Workflow.block(Workflow.claim(Workflow.afterArtifactApproval(run)),"failure");
        assertEquals(Workflow.Status.BLOCKED,blocked.status());
        assertThrows(IllegalStateException.class,()->Workflow.claim(blocked));
        assertEquals(1,Workflow.retry(blocked).attempts());
    }
    /** Адресная доработка не удаляет предыдущий проверенный материал и историю. */
    @Test void targetedReworkPreservesPrefix() {
        var run=Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"author","digest");
        UUID context=UUID.randomUUID();
        run=Workflow.afterArtifactApproval(run);
        for(int i=0;i<7;i++){
            run=Workflow.claim(run);
            var step=Workflow.STEPS.get(i);
            String content="draft "+i;
            run=Workflow.succeed(run,context,new Workflow.Draft(step.id(),step.role(),step.stage(),
                run.attempts(),content,Workflow.hash(content),"model","hash","contract"));
            run=Workflow.afterArtifactApproval(run);
        }
        var gate=run;var target=gate.current().get(1);
        assertThrows(IllegalStateException.class,()->Workflow.reworkFrom(gate,"author",gate.snapshotSha256(),
            target.stepId(),target.attempt(),target.sha256(),"fix"));
        assertThrows(IllegalStateException.class,()->Workflow.reworkFrom(gate,"reviewer",gate.snapshotSha256(),
            target.stepId(),target.attempt(),"wrong","fix"));
        var next=Workflow.reworkFrom(gate,"reviewer",gate.snapshotSha256(),target.stepId(),target.attempt(),target.sha256(),"fix");
        assertEquals(Workflow.Status.READY,next.status());
        assertEquals(1,next.step());assertEquals(1,next.current().size());
        assertEquals(gate.history(),next.history());assertEquals(gate.attempts(),next.attempts());
        assertEquals("fix",next.decisions().getLast().feedback());
    }
    @Test void apiFailureDoesNotInvalidateRequirementsAdrOrModel() {
        var run=Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"author","digest");
        UUID context=UUID.randomUUID();
        run=Workflow.afterArtifactApproval(run);
        for(int i=0;i<3;i++){
            run=Workflow.claim(run);var step=Workflow.STEPS.get(i);String content="draft "+i;
            run=Workflow.succeed(run,context,new Workflow.Draft(step.id(),step.role(),step.stage(),
                run.attempts(),content,Workflow.hash(content),"model","hash","contract"));
            run=Workflow.afterArtifactApproval(run);
        }
        var blocked=Workflow.block(Workflow.claim(run),"api-invalid");
        assertEquals("api",Workflow.steps(blocked).get(blocked.step()).id());
        var next=Workflow.retry(blocked);
        assertEquals(3,next.current().size());
        assertEquals(run.current(),next.current());
        assertEquals("api",Workflow.steps(next).get(next.step()).id());
    }
    @Test void eachArtifactStopsUntilHumanApprovalAndGateIsSeparate() {
        var story=Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"author","digest");
        assertEquals("STORY",story.approvalPhase());
        var claimed=Workflow.claim(Workflow.afterArtifactApproval(story));
        UUID context=UUID.randomUUID();String content="requirements";
        var receipt=new Workflow.Validation("receipt",claimed.snapshotSha256(),"policy","bundle","PASS",java.util.List.of());
        var requirements=Workflow.validatedSuccess(claimed,context,new Workflow.Draft("requirements","analyst",Workflow.Stage.DESIGN,
            claimed.attempts(),content,Workflow.hash(content),"model","hash","contract",receipt));
        assertEquals("ARTIFACT",requirements.approvalPhase());assertEquals(0,requirements.step());
        assertThrows(IllegalStateException.class,()->Workflow.claim(requirements));
        assertThrows(IllegalStateException.class,()->Workflow.decide(requirements,"architect",requirements.snapshotSha256(),"APPROVE","ref",null,null));
        var next=Workflow.afterArtifactApproval(requirements);
        assertEquals(Workflow.Status.READY,next.status());assertEquals("architecture",Workflow.steps(next).get(next.step()).id());
    }

    @Test void analystEditCreatesNewRevisionAndReopensApproval() {
        var run=Workflow.afterArtifactApproval(Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"author","digest"));
        run=Workflow.claim(run);UUID context=UUID.randomUUID();
        var original=new Workflow.Draft("requirements","analyst",Workflow.Stage.DESIGN,run.attempts(),"old",Workflow.hash("old"),"model","hash","contract",
            new Workflow.Validation("receipt1",run.snapshotSha256(),"policy","bundle","PASS",java.util.List.of()));
        var waiting=Workflow.validatedSuccess(run,context,original);
        var edited=new Workflow.Draft("requirements","analyst",Workflow.Stage.DESIGN,waiting.attempts()+1,"new",Workflow.hash("new"),
            original.modelRevision(),original.modelSha256(),original.contractSha256(),
            new Workflow.Validation("receipt2",waiting.snapshotSha256(),"policy","bundle","PASS",java.util.List.of()),null,"human-analyst",original.attempt());
        var next=Workflow.editRequirements(waiting,"human-analyst",original,edited,"correct requirement");
        assertEquals("ARTIFACT",next.approvalPhase());assertEquals(0,next.step());
        assertEquals(java.util.List.of(edited),next.current());assertEquals(java.util.List.of(original,edited),next.history());
        assertEquals("EDIT",next.decisions().getLast().decision());assertNotEquals(waiting.snapshotSha256(),next.snapshotSha256());
        assertThrows(IllegalStateException.class,()->Workflow.claim(next));
        assertEquals(1,Workflow.afterArtifactApproval(next).step());
    }

    @Test void productStoryRequiresAnalystReviewOfExactRevisionBeforeApproval() {
        var story=Workflow.createProductStory(UUID.randomUUID(),"US","calculator","story","query",false,"product","digest");
        assertEquals(4,story.graphVersion());
        var claimed=Workflow.claim(story);
        var receipt=new Workflow.Validation("receipt",claimed.snapshotSha256(),"policy","bundle","PASS",java.util.List.of());
        String sha=Workflow.hash("requirements");
        var waiting=Workflow.validatedSuccess(claimed,UUID.randomUUID(),new Workflow.Draft("requirements","analyst",
            Workflow.Stage.DESIGN,claimed.attempts(),"requirements",sha,"model","hash","contract",receipt));
        assertEquals("REVIEW",waiting.approvalPhase());
        assertThrows(IllegalStateException.class,()->Workflow.afterArtifactApproval(waiting));
        assertThrows(IllegalStateException.class,()->Workflow.submitRequirementsReview(waiting,"product",waiting.snapshotSha256(),1,sha,null));
        assertThrows(IllegalStateException.class,()->Workflow.submitRequirementsReview(waiting,"analyst",waiting.snapshotSha256(),1,"wrong",null));
        var reviewed=Workflow.submitRequirementsReview(waiting,"analyst",waiting.snapshotSha256(),claimed.attempts(),sha,null);
        assertEquals("ARTIFACT",reviewed.approvalPhase());
        assertThrows(IllegalStateException.class,()->Workflow.claim(reviewed));
        assertEquals(1,Workflow.afterArtifactApproval(reviewed).step());
    }
}
