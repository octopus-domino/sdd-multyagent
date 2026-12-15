package org.sdd.common;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** Единая ограниченная обработка недоверенных JSON-запросов. */
public final class Input {
    /** Общий предел размера тела, в байтах UTF-8. */
    public static final int MAX_BYTES = 262144;

    /** Вспомогательный класс не имеет состояния. */
    private Input() {}

    /** Читает не более установленного предела; одинаково для Content-Length и chunked. */
    public static ObjectNode read(HttpServletRequest request, ObjectMapper mapper) {
        return read(request,mapper,MAX_BYTES);
    }

    /** Larger body only after authentication on the artifact editing route. */
    public static ObjectNode read(HttpServletRequest request, ObjectMapper mapper, int limit) {
        if(limit<1||limit>(64<<20))throw new IllegalArgumentException("Invalid body budget");
        String contentType = request.getContentType();
        if (contentType == null || !contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/json")) {
            throw new ApiError(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "json-required");
        }
        if (request.getContentLengthLong() > limit) {
            throw new ApiError(HttpStatus.PAYLOAD_TOO_LARGE, "body-too-large");
        }
        try {
            byte[] data = request.getInputStream().readNBytes(limit + 1);
            if (data.length > limit) throw new ApiError(HttpStatus.PAYLOAD_TOO_LARGE, "body-too-large");
            try (JsonParser parser = mapper.getFactory().createParser(data)) {
                parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
                JsonNode node = mapper.readTree(parser);
                if (!(node instanceof ObjectNode object) || parser.nextToken() != null) {
                    throw ApiError.invalid("invalid-json-object");
                }
                return object;
            }
        } catch (IOException error) {
            throw ApiError.invalid("invalid-json");
        }
    }

    /** Отклоняет поля, отсутствующие в контракте, вместо их неявной пересылки. */
    public static void only(ObjectNode object, String... allowed) {
        Set<String> names = Set.of(allowed);
        object.fieldNames().forEachRemaining(name -> {
            if (!names.contains(name)) throw ApiError.invalid("unknown-field");
        });
    }

    /** Получает обязательную непустую строку с ограничением длины. */
    public static String text(JsonNode node, String key, int maxLength) {
        JsonNode value = node.get(key);
        if (value == null || !value.isTextual() || value.asText().isBlank() || value.asText().length() > maxLength) {
            throw ApiError.invalid("invalid-" + key);
        }
        return value.asText();
    }

    /** Получает идентификатор без управляющих символов и путей. */
    public static String id(JsonNode node, String key) {
        return identifier(text(node, key, 128));
    }

    /** Проверяет также идентификаторы из URL. */
    public static String identifier(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw ApiError.invalid("invalid-identifier");
        }
        return value;
    }

    /** Получает целое число в заданном диапазоне. */
    public static int integer(JsonNode node, String key, int fallback, int min, int max) {
        JsonNode value = node.get(key);
        if (value == null) return fallback;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max) {
            throw ApiError.invalid("invalid-" + key);
        }
        return value.intValue();
    }

    /** Дополнительная проверка очевидных закрытых ключей; не является полноценным DLP. */
    public static void rejectKeyMaterial(String value) {
        if (value.matches("(?s).*-----BEGIN [^-\\r\\n]*PRIVATE KEY-----.*")) {
            throw ApiError.invalid("private-key-material");
        }
    }

    /** Измеряет размер данных, а не количество токенов модели. */
    public static int utf8Bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
