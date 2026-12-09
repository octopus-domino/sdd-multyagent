package org.sdd.common;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Проверяет границу конфигурируемых внутренних адресов. */
class LocalEndpointTest {
    /** Разрешены только явные локальные адреса и порт. */
    @Test void internalAddresses() {
        assertDoesNotThrow(() -> LocalEndpoint.validate("http://127.0.0.1:8080"));
        assertDoesNotThrow(() -> LocalEndpoint.validate("https://10.1.2.3:443"));
    }

    /** Недопустимые URL не могут стать адресом исполнителя. */
    @Test void rejectsExternalAndAmbiguousAddresses() {
        for (String value : new String[]{"http://8.8.8.8:80", "http://localhost:80", "http://169.254.169.254:80", "http://10.1.2.3:80/x", "http://10.1.2.3:80?q=x", "http://u@10.1.2.3:80", "http://0177.0.0.1:80"}) {
            assertThrows(IllegalArgumentException.class, () -> LocalEndpoint.validate(value), value);
        }
    }
}
