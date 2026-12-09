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
}
