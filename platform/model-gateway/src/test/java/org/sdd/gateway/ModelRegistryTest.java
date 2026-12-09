package org.sdd.gateway;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import static org.junit.jupiter.api.Assertions.*;

/** Проверяет полномочия и общее ограничение нескольких профилей одного исполнителя. */
class ModelRegistryTest {
    /** Создаёт только синтетическую конфигурацию. */
    private GatewaySettings.Model model(String endpoint) {
        return new GatewaySettings.Model(endpoint, "fixture", "demo", "a".repeat(64), "TEST",
                GatewaySettings.Capability.CHAT, 1, 1000, 100, 0, 1, null);
    }

    /** Второй профиль не обходит лимит; повторное закрытие не увеличивает предел. */
    @Test void sharedLimit() {
        ModelRegistry registry = new ModelRegistry(new GatewaySettings(3,
                Map.of("a", model("http://127.0.0.1:9999"), "b", model("http://127.0.0.1:9999/"))));
        ModelRegistry.Permit first = registry.acquire("a");
        assertEquals(429, assertThrows(ApiError.class, () -> registry.acquire("b")).status().value());
        first.close();
        first.close();
        try (ModelRegistry.Permit second = registry.acquire("b")) {
            assertThrows(ApiError.class, () -> registry.acquire("a"));
        }
    }

    /** Роль не может выбрать недопущенный ей профиль. */
    @Test void unauthorizedProfile() {
        ModelRegistry registry = new ModelRegistry(new GatewaySettings(2, Map.of("a", model("http://127.0.0.1:9999"))));
        Access.Identity identity = new Access.Identity("x", "scope", Set.of("chat"));
        assertEquals(403, assertThrows(ApiError.class,
                () -> registry.resolve(identity, "a", GatewaySettings.Capability.CHAT)).status().value());
    }

    /** Внешний адрес запрещён до запуска. */
    @Test void publicRuntimeRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new ModelRegistry(new GatewaySettings(2, Map.of("a", model("http://8.8.8.8:80")))));
    }
}
