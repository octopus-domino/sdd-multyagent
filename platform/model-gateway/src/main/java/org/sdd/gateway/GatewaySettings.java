package org.sdd.gateway;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Настройки оператора: профиль связывается с одной конкретной допущенной редакцией модели. */
@ConfigurationProperties("gateway")
public record GatewaySettings(int maxParallel, Map<String, Model> models) {
    /** Тип задачи определяет допустимый интерфейс исполнителя. */
    public enum Capability { CHAT, EMBEDDING }

    /** Метаданные допуска проверяются до запуска. Хеш и подтверждение задаёт оператор.
     * Они не являются удалённой аттестацией фактически загруженных весов. */
    public record Model(String endpoint, String upstreamModel, String revision, String sha256,
                        String approvalRef, Capability capability, int maxParallel, int maxInputBytes,
                        int maxOutputTokens, int embeddingDimensions, int timeoutSeconds, String upstreamToken) {
        /** Не включать токен и внутренний адрес в журнал конфигурации. */
        @Override public String toString() { return "Model[revision=" + revision + "]"; }
    }
}
