package org.sdd.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CodexDiagnosticTest {
    @Test void onlyKnownFamiliesAndBoundedExitCodes(){
        assertTrue(LocalJsonClient.safeCodexError("codex-exit-error"));
        assertTrue(LocalJsonClient.safeCodexError("codex-exit-auth-n9"));
        assertTrue(LocalJsonClient.safeCodexError("codex-exit-quota-4294967295"));
        assertFalse(LocalJsonClient.safeCodexError("codex-exit-key-3"));
        assertFalse(LocalJsonClient.safeCodexError("codex-exit-network-1-secret"));
        assertFalse(LocalJsonClient.safeCodexError("codex-exit-auth-12345678901"));
    }
}
