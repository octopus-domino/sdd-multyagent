package org.sdd.knowledge;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Политика векторизации. Смена редакции модели требует новой индексации. */
@ConfigurationProperties("knowledge")
public record KnowledgeSettings(boolean semanticEnabled, String gatewayEndpoint, String gatewayToken,
                                String embeddingProfile, String embeddingDigest, int dimensions) {
    /** Не раскрывает токен или адрес шлюза. */
    @Override public String toString() { return "KnowledgeSettings[semanticEnabled=" + semanticEnabled + "]"; }
}
