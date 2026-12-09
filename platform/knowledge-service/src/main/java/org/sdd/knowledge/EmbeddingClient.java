package org.sdd.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.common.LocalEndpoint;
import org.sdd.common.LocalJsonClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Векторизация выполняется только через внутренний шлюз и закреплённую редакцию модели. */
@Component
public final class EmbeddingClient {
    /** Настройки неизменны на время работы процесса. */
    private final KnowledgeSettings settings;
    /** Ограниченный клиент внутреннего API. */
    private final LocalJsonClient client;
    /** Формирует запросы без произвольных полей. */
    private final ObjectMapper mapper;

    /** Проверяет конфигурацию до запуска. В лексическом режиме не требуется модель. */
    public EmbeddingClient(KnowledgeSettings settings, LocalJsonClient client, ObjectMapper mapper) {
        this.settings = settings;
        this.client = client;
        this.mapper = mapper;
        if (settings.semanticEnabled()) {
            LocalEndpoint.validate(settings.gatewayEndpoint());
            Input.identifier(settings.embeddingProfile());
            if (settings.gatewayToken() == null || settings.gatewayToken().length() < 32
                    || settings.embeddingDigest() == null || !settings.embeddingDigest().matches("[a-f0-9]{64}")
                    || settings.dimensions() < 1 || settings.dimensions() > 2000) {
                throw new IllegalArgumentException("Invalid embedding configuration");
            }
        }
    }

    /** Возвращает признак допущенного смыслового поиска. */
    public boolean enabled() { return settings.semanticEnabled(); }
    /** Контрольная сумма редакции, с которой сравнимы векторы. */
    public String digest() { return enabled() ? settings.embeddingDigest() : null; }

    /** Ограниченная пакетная векторизация. Сетевой вызов выполняется вне транзакции БД. */
    public List<String> vectors(List<String> texts) {
        if (!enabled()) throw ApiError.unavailable("semantic-search-disabled");
        List<String> result = new ArrayList<>();
        // Четыре фрагмента помещаются в ограниченный запрос даже для многобайтового текста.
        for (int start = 0; start < texts.size(); start += 4) {
            List<String> batch = texts.subList(start, Math.min(start + 4, texts.size()));
            ObjectNode request = mapper.createObjectNode().put("model", settings.embeddingProfile());
            request.set("input", mapper.valueToTree(batch));
            var response = client.post(settings.gatewayEndpoint(), "/v1/embeddings", request, settings.gatewayToken(), 45);
            if (!settings.embeddingDigest().equals(response.headers().firstValue("X-Model-Sha256").orElse(""))) {
                throw ApiError.unavailable("embedding-revision-mismatch");
            }
            JsonNode data = response.body().path("data");
            if (!data.isArray() || data.size() != batch.size()) throw invalidVector();
            for (int i = 0; i < batch.size(); i++) {
                JsonNode entry = data.get(i);
                JsonNode vector = entry.path("embedding");
                if (!entry.path("index").isIntegralNumber() || entry.path("index").intValue() != i
                        || !vector.isArray() || vector.size() != settings.dimensions()) throw invalidVector();
                StringJoiner joined = new StringJoiner(",", "[", "]");
                double norm = 0;
                for (JsonNode part : vector) {
                    if (!part.isNumber() || !Double.isFinite(part.asDouble()) || Math.abs(part.asDouble()) > Float.MAX_VALUE) throw invalidVector();
                    float number = (float) part.asDouble();
                    norm += (double) number * number;
                    joined.add(Float.toString(number));
                }
                if (!Double.isFinite(norm) || norm <= 0) throw invalidVector();
                result.add(joined.toString());
            }
        }
        return List.copyOf(result);
    }

    /** Возвращает безопасную ошибку вместо некорректного вектора. */
    private ApiError invalidVector() { return new ApiError(HttpStatus.BAD_GATEWAY, "invalid-embedding-result"); }
}
