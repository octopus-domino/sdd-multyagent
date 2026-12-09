package org.sdd.orchestrator;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Настройки единственной области пилота и разрешённых локальных зависимостей. */
@ConfigurationProperties("orchestrator")
public record OrchestratorSettings(String scope, String knowledgeEndpoint, String knowledgeToken,
        String gatewayEndpoint, String gatewayToken, String searchMode, int maxOutputTokens,
        int timeoutSeconds, Map<String,String> profiles, boolean workerEnabled, String toolEndpoint, String toolEvidenceToken, String artifactValidateToken, String validationPolicySha256) {
    /** Не раскрывает секреты в диагностике конфигурации. */
    @Override public String toString() { return "OrchestratorSettings[scope="+scope+"]"; }
}
