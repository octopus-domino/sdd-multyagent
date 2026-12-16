package org.sdd.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.common.LocalJsonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Текстовое подмножество распространённого API локальных исполнителей. */
@RestController
public class GatewayController {
    /** Журнал содержит только разрешённые метаданные, не тексты запросов и ответов. */
    private static final Logger LOG = LoggerFactory.getLogger(GatewayController.class);
    /** Проверка вызывающей стороны. */
    private final Access access;
    /** Выбор модели и допуск работы. */
    private final ModelRegistry registry;
    /** Ограниченный транспорт. */
    private final LocalJsonClient client;
    /** Создание разрешённых JSON-полей. */
    private final ObjectMapper mapper;

    /** Подключает зависимости через конструктор. */
    public GatewayController(Access access, ModelRegistry registry, LocalJsonClient client, ObjectMapper mapper) {
        this.access = access;
        this.registry = registry;
        this.client = client;
        this.mapper = mapper;
    }

    /** Каталог доступных профилей без внутренних адресов и токенов. */
    @GetMapping("/v1/models")
    public Map<String,Object> models(HttpServletRequest request) {
        return Map.of("object", "list", "data", registry.list(access.authenticate(request)));
    }

    /** Проверяет только локальный адаптер пилота без запроса к модели. */
    @PostMapping("/v1/models/status")
    public Map<String,Object> status(HttpServletRequest request){
        var identity=access.authenticate(request);
        var body=Input.read(request,mapper);
        Input.only(body,"model");
        var model=registry.resolve(identity,Input.id(body,"model"),GatewaySettings.Capability.CHAT);
        if(!"http://127.0.0.1:8090".equals(model.endpoint())||!model.revision().startsWith("codex-cli-"))
            throw ApiError.invalid("not-codex-adapter");
        var result=client.post(model.endpoint(),"/v1/status",mapper.createObjectNode(),model.upstreamToken(),8).body();
        String reason=result.path("reason").asText("");
        if(!List.of("ready","login","version","timeout","disk","local","quarantined").contains(reason)||
                !result.path("available").isBoolean()||result.path("available").booleanValue()!=reason.equals("ready"))
            throw ApiError.unavailable("codex-probe-unexpected");
        return Map.of("available",reason.equals("ready"),"reason",reason);
    }

    /** Выполняет один ограниченный текстовый запрос, без инструментов и потоковой выдачи. */
    @PostMapping("/v1/chat/completions")
    public ResponseEntity<JsonNode> chat(HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "model", "messages", "max_tokens", "temperature", "stream");
        String alias = Input.id(input, "model");
        GatewaySettings.Model model = registry.resolve(identity, alias, GatewaySettings.Capability.CHAT);
        validateChat(input, model);
        ObjectNode outbound = input.deepCopy();
        outbound.put("model", model.upstreamModel());
        outbound.put("stream", false);
        outbound.put("max_tokens", Input.integer(input, "max_tokens", Math.min(1024, model.maxOutputTokens()), 1, model.maxOutputTokens()));
        if (Input.utf8Bytes(outbound.toString()) > model.maxInputBytes()) throw ApiError.invalid("model-input-limit");
        return invoke(identity, alias, model, "/v1/chat/completions", outbound, 0);
    }

    /** Выполняет векторизацию текста в рамках отдельного разрешённого профиля. */
    @PostMapping("/v1/embeddings")
    public ResponseEntity<JsonNode> embeddings(HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "model", "input");
        String alias = Input.id(input, "model");
        GatewaySettings.Model model = registry.resolve(identity, alias, GatewaySettings.Capability.EMBEDDING);
        JsonNode texts = input.get("input");
        ArrayNode array = mapper.createArrayNode();
        if (texts != null && texts.isTextual()) array.add(texts);
        else if (texts != null && texts.isArray()) texts.forEach(array::add);
        if (array.isEmpty() || array.size() > 16) throw ApiError.invalid("invalid-input");
        for (JsonNode text : array) {
            if (!text.isTextual() || text.asText().isBlank()) throw ApiError.invalid("invalid-input");
            Input.rejectKeyMaterial(text.asText());
        }
        ObjectNode outbound = mapper.createObjectNode().put("model", model.upstreamModel());
        outbound.set("input", array);
        if (Input.utf8Bytes(outbound.toString()) > model.maxInputBytes()) throw ApiError.invalid("model-input-limit");
        return invoke(identity, alias, model, "/v1/embeddings", outbound, array.size());
    }

    /** Проверяет только поддерживаемые текстовые сообщения и ограничивает параметры генерации. */
    private void validateChat(ObjectNode input, GatewaySettings.Model model) {
        JsonNode messages = input.get("messages");
        if (messages == null || !messages.isArray() || messages.isEmpty() || messages.size() > 128) {
            throw ApiError.invalid("invalid-messages");
        }
        for (JsonNode message : messages) {
            if (!(message instanceof ObjectNode object)) throw ApiError.invalid("invalid-message");
            Input.only(object, "role", "content");
            if (!List.of("system", "user", "assistant").contains(Input.text(object, "role", 16))) {
                throw ApiError.invalid("invalid-message-role");
            }
            Input.rejectKeyMaterial(Input.text(object, "content", Input.MAX_BYTES));
        }
        JsonNode stream = input.get("stream");
        if (stream != null && (!stream.isBoolean() || stream.booleanValue())) throw ApiError.invalid("stream-not-supported");
        JsonNode temperature = input.get("temperature");
        if (temperature != null && (!temperature.isNumber() || !Double.isFinite(temperature.asDouble())
                || temperature.asDouble() < 0 || temperature.asDouble() > 2)) throw ApiError.invalid("invalid-temperature");
        if (Input.utf8Bytes(input.toString()) > model.maxInputBytes()) throw ApiError.invalid("model-input-limit");
    }

    /** Выделяет слот, выполняет запрос и возвращает только проверенный ответ; без повторного вызова другой модели. */
    private ResponseEntity<JsonNode> invoke(Access.Identity identity, String alias, GatewaySettings.Model model,
                                             String path, ObjectNode outbound, int count) {
        String requestId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        String result = "error";
        try (ModelRegistry.Permit permit = registry.acquire(alias)) {
            int timeout=count==0&&"codex-chatgpt-pilot".equals(model.upstreamModel())
                ?org.sdd.common.CodexTiming.gatewayTimeout(outbound,model.sha256(),model.timeoutSeconds()):model.timeoutSeconds();
            HttpResponse<JsonNode> response = client.post(model.endpoint(), path, outbound, model.upstreamToken(), timeout);
            ObjectNode body = count == 0 ? chatResult(response.body(), alias, requestId)
                    : embeddingResult(response.body(), alias, count, model.embeddingDimensions());
            String configured=System.getenv("SDD_CODEX_MODEL");
            if(count==0&&"codex-chatgpt-pilot".equals(model.upstreamModel())&&configured!=null&&configured.matches("[A-Za-z0-9._-]{1,100}"))
                body.put("configuredModel",configured);
            result = "ok";
            return ResponseEntity.ok().header("X-Request-Id", requestId)
                    .header("X-Model-Revision", model.revision()).header("X-Model-Sha256", model.sha256()).body(body);
        } finally {
            LOG.info("inference id={} client={} profile={} result={} durationMs={}", requestId, identity.id(), alias,
                    result, (System.nanoTime() - started) / 1_000_000);
        }
    }

    /** Отбирает только текст первого варианта и безопасные метаданные результата. */
    private ObjectNode chatResult(JsonNode response, String alias, String requestId) {
        JsonNode choice = response.path("choices").path(0);
        JsonNode content = choice.path("message").path("content");
        if (!content.isTextual()) throw new ApiError(HttpStatus.BAD_GATEWAY, "invalid-chat-result");
        ObjectNode body = mapper.createObjectNode().put("id", requestId).put("object", "chat.completion")
                .put("model", alias);
        ObjectNode output = body.putArray("choices").addObject().put("index", 0);
        String reason = choice.path("finish_reason").asText("unknown");
        output.put("finish_reason", List.of("stop", "length", "content_filter").contains(reason) ? reason : "unknown");
        output.putObject("message").put("role", "assistant").set("content", content);
        copyUsage(response.path("usage"),body);
        return body;
    }

    /** Transport only measured counters, never provider-specific payloads. Cached input is a subset. */
    static void copyUsage(JsonNode source,ObjectNode body){
        JsonNode in=source.path("input_tokens"),out=source.path("output_tokens"),cache=source.path("cached_input_tokens");
        if(in.isMissingNode())in=source.path("prompt_tokens");
        if(out.isMissingNode())out=source.path("completion_tokens");
        if(cache.isMissingNode())cache=source.path("prompt_tokens_details").path("cached_tokens");
        if(!counter(in)||!counter(out))return;
        var usage=body.putObject("usage").put("input_tokens",in.longValue()).put("output_tokens",out.longValue());
        if(counter(cache)&&cache.longValue()<=in.longValue())usage.put("cached_input_tokens",cache.longValue());
    }
    private static boolean counter(JsonNode n){return n.isIntegralNumber()&&n.canConvertToInt()&&n.intValue()>=0;}

    /** Сверяет число, порядок, размерность и конечность компонент векторов. */
    private ObjectNode embeddingResult(JsonNode response, String alias, int count, int dimensions) {
        JsonNode data = response.path("data");
        if (!data.isArray() || data.size() != count) throw new ApiError(HttpStatus.BAD_GATEWAY, "invalid-embedding-result");
        ObjectNode body = mapper.createObjectNode().put("object", "list").put("model", alias);
        ArrayNode output = body.putArray("data");
        for (int i = 0; i < count; i++) {
            JsonNode item = data.get(i);
            JsonNode vector = item.path("embedding");
            if (!item.path("index").isIntegralNumber() || item.path("index").intValue() != i
                    || !vector.isArray() || vector.size() != dimensions) {
                throw new ApiError(HttpStatus.BAD_GATEWAY, "invalid-embedding-result");
            }
            double norm = 0;
            for (JsonNode value : vector) {
                if (!value.isNumber() || !Double.isFinite(value.asDouble()) || Math.abs(value.asDouble()) > Float.MAX_VALUE) {
                    throw new ApiError(HttpStatus.BAD_GATEWAY, "invalid-embedding-result");
                }
                norm += value.asDouble() * value.asDouble();
            }
            if (!Double.isFinite(norm) || norm <= 0) throw new ApiError(HttpStatus.BAD_GATEWAY, "invalid-embedding-result");
            output.addObject().put("object", "embedding").put("index", i).set("embedding", vector);
        }
        return body;
    }
}
