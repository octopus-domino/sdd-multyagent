package org.sdd.orchestrator;

import java.time.Duration;
import java.time.Instant;

/** Детерминированное вычисление сроков, независимо от планировщика и БД. */
public final class ApprovalTiming {
    public record Due(boolean reminder, boolean escalation) {}
    private ApprovalTiming() {}
    public static Due due(ApprovalState.Slot slot, ApprovalPolicy.Route route, Instant now) {
        if (!"PENDING".equals(slot.status()) || slot.dueAt()==null) return new Due(false,false);
        Instant deadline=Instant.parse(slot.dueAt());
        return new Due(!slot.reminded() && !now.isBefore(deadline.minus(Duration.ofMinutes(route.reminderMinutes()))),
            !slot.escalated() && !now.isBefore(deadline.plus(Duration.ofHours(route.escalationHours()))));
    }
}
