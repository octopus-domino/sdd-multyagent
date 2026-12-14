package org.sdd.knowledge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PackageKeyTest {
    @Test void retryIsStableAndScopedToCallerOperationAndInputs() {
        var key=KnowledgeStore.packageKey("team","actor","op","a|b","c");
        assertEquals(key,KnowledgeStore.packageKey("team","actor","op","a|b","c"));
        assertNotEquals(key,KnowledgeStore.packageKey("team","actor","op","a","b|c"));
        assertNotEquals(key,KnowledgeStore.packageKey("team","other","op","a|b","c"));
        assertNotEquals(key,KnowledgeStore.packageKey("team","actor","next","a|b","c"));
    }
}
