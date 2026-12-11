package org.sdd.orchestrator;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import static org.junit.jupiter.api.Assertions.*;

class BpmnArtifactPolicyTest {
    @Test void dependenciesAreDeterministicAndDoNotIncludeDownstreamReviews(){
        var policy=BpmnArtifactPolicy.current();
        assertTrue(policy.dependencies("requirements").isEmpty());
        assertEquals(List.of("requirements"),policy.dependencies("implementation-plan"));
        var code=policy.dependencies("code");
        assertTrue(code.containsAll(List.of("requirements","api","contract-tests")));
        assertFalse(code.contains("automated-tests"));assertFalse(code.contains("pr-review"));
        assertTrue(policy.dependencies("release-review").containsAll(List.of("code","automated-tests","runbook","pr-review")));
        assertTrue(policy.rule("requirements").requiredRoles().contains("product"));
        assertTrue(policy.digest().matches("[a-f0-9]{64}"));
    }
}
