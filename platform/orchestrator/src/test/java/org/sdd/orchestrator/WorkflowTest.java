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
        assertEquals(Workflow.Status.READY,run.status());
    }

    /** Сбой не запускает повтор автоматически и не сбрасывает бюджет. */
    @Test void explicitRetry() {
        var run=Workflow.create(UUID.randomUUID(),"US","service","story","query",false,"author","digest");
        var blocked=Workflow.block(Workflow.claim(run),"failure");
        assertEquals(Workflow.Status.BLOCKED,blocked.status());
        assertThrows(IllegalStateException.class,()->Workflow.claim(blocked));
        assertEquals(1,Workflow.retry(blocked).attempts());
    }
    /** Адресная доработка не удаляет предыдущий проверенный материал и историю. */
    @Test void targetedReworkPreservesPrefix() {
        var run=Workflow.create(UUID.randomUUID(),"US","calculator","story","query",false,"author","digest");
        UUID context=UUID.randomUUID();
        for(int i=0;i<7;i++){
            run=Workflow.claim(run);
            var step=Workflow.STEPS.get(i);
            String content="draft "+i;
            run=Workflow.succeed(run,context,new Workflow.Draft(step.id(),step.role(),step.stage(),
                run.attempts(),content,Workflow.hash(content),"model","hash","contract"));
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
        for(int i=0;i<3;i++){
            run=Workflow.claim(run);var step=Workflow.STEPS.get(i);String content="draft "+i;
            run=Workflow.succeed(run,context,new Workflow.Draft(step.id(),step.role(),step.stage(),
                run.attempts(),content,Workflow.hash(content),"model","hash","contract"));
        }
        var blocked=Workflow.block(Workflow.claim(run),"api-invalid");
        assertEquals("api",Workflow.steps(blocked).get(blocked.step()).id());
        var next=Workflow.retry(blocked);
        assertEquals(3,next.current().size());
        assertEquals(run.current(),next.current());
        assertEquals("api",Workflow.steps(next).get(next.step()).id());
    }
}
