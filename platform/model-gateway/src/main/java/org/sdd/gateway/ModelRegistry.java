package org.sdd.gateway;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.common.LocalEndpoint;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Реестр допущенных профилей и локальное управление параллельностью. */
@Component
public final class ModelRegistry {
    /** Ресурсы одного профиля. */
    private record Entry(GatewaySettings.Model model, Semaphore slots) {}

    /** Общий предел работы одного экземпляра шлюза. */
    private final Semaphore global;
    /** Профили, неизменяемые в рамках запуска процесса. */
    private final Map<String, Entry> entries;

    /** Проверяет параметры и не допускает неподтверждённые или внешние модели. */
    public ModelRegistry(GatewaySettings settings) {
        if (settings.maxParallel() < 1 || settings.maxParallel() > 64) {
            throw new IllegalArgumentException("Invalid gateway parallelism");
        }
        global = new Semaphore(settings.maxParallel(), true);
        Map<String, Entry> configured = new HashMap<>();
        Map<String, Semaphore> endpointSlots = new HashMap<>();
        Map<String, Integer> endpointLimits = new HashMap<>();
        if (settings.models() != null) settings.models().forEach((alias, model) -> {
            Input.identifier(alias);
            String endpoint = LocalEndpoint.validate(model.endpoint()).resolve("/").toString();
            if (model.upstreamModel() == null || model.upstreamModel().isBlank()
                    || model.revision() == null || !model.revision().matches("[A-Za-z0-9._-]{1,128}")
                    || model.sha256() == null || !model.sha256().matches("[a-f0-9]{64}")
                    || model.approvalRef() == null || model.approvalRef().isBlank()
                    || model.capability() == null || model.maxParallel() < 1 || model.maxParallel() > 64
                    || model.maxInputBytes() < 1 || model.maxInputBytes() > Input.MAX_BYTES
                    || model.timeoutSeconds() < 1 || model.timeoutSeconds() > 300
                    || (model.capability() == GatewaySettings.Capability.CHAT
                        && (model.maxOutputTokens() < 1 || model.maxOutputTokens() > 32768))
                    || (model.capability() == GatewaySettings.Capability.EMBEDDING
                        && (model.embeddingDimensions() < 1 || model.embeddingDimensions() > 2000))) {
                throw new IllegalArgumentException("Invalid approved model configuration");
            }
            Integer previous = endpointLimits.putIfAbsent(endpoint, model.maxParallel());
            if (previous != null && previous != model.maxParallel()) {
                throw new IllegalArgumentException("Conflicting limits on shared runtime");
            }
            // Профили одного исполнителя делят лимит, иначе ресурс был бы выделен дважды.
            Semaphore slots = endpointSlots.computeIfAbsent(endpoint, key -> new Semaphore(model.maxParallel(), true));
            configured.put(alias, new Entry(model, slots));
        });
        entries = Map.copyOf(configured);
    }

    /** Возвращает только профили, разрешённые конкретной идентичности. */
    public List<Map<String,Object>> list(Access.Identity identity) {
        identity.require("model:list");
        List<Map<String,Object>> models = new ArrayList<>();
        entries.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            if (identity.permissions().contains("profile:" + entry.getKey())) {
                GatewaySettings.Model model = entry.getValue().model();
                models.add(Map.of("id", entry.getKey(), "object", "model", "revision", model.revision(),
                        "sha256", model.sha256(), "capability", model.capability().name(),
                        "maxInputBytes", model.maxInputBytes(), "maxOutputTokens", model.maxOutputTokens(),
                        "embeddingDimensions", model.embeddingDimensions()));
            }
        });
        return models;
    }

    /** Проверяет видимость профиля и назначение, не выделяя вычислительный ресурс. */
    public GatewaySettings.Model resolve(Access.Identity identity, String alias, GatewaySettings.Capability capability) {
        identity.require(capability == GatewaySettings.Capability.CHAT ? "chat" : "embedding");
        identity.require("profile:" + alias);
        Entry entry = entries.get(alias);
        if (entry == null || entry.model().capability() != capability) {
            throw new ApiError(HttpStatus.NOT_FOUND, "model-not-available");
        }
        return entry.model();
    }

    /** Захватывает ресурс без очереди; превышение лимита возвращает 429 до вызова исполнителя. */
    public Permit acquire(String alias) {
        Entry entry = entries.get(alias);
        if (entry == null) throw new ApiError(HttpStatus.NOT_FOUND, "model-not-available");
        if (!global.tryAcquire()) throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, "gateway-busy");
        if (!entry.slots().tryAcquire()) {
            global.release();
            throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, "model-busy");
        }
        return new Permit(global, entry.slots());
    }

    /** Владение двумя разрешениями. Повторное закрытие не увеличивает число доступных слотов. */
    public static final class Permit implements AutoCloseable {
        /** Общий лимит. */
        private final Semaphore global;
        /** Лимит конкретного исполнителя. */
        private final Semaphore runtime;
        /** Признак завершения работы. */
        private boolean closed;

        /** Создаётся только после успешного захвата обоих ресурсов. */
        private Permit(Semaphore global, Semaphore runtime) { this.global = global; this.runtime = runtime; }
        /** Освобождает ресурсы на успешном и ошибочном пути. */
        @Override public synchronized void close() {
            if (!closed) {
                closed = true;
                runtime.release();
                global.release();
            }
        }
    }
}
