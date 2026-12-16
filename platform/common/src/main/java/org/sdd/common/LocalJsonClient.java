package org.sdd.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;

/** Ограниченный клиент внутреннего HTTP API: без внешнего прокси, redirects и автоматических повторов приложения. */
public final class LocalJsonClient {
    /** Максимум байтов ответа, включая ошибочные ответы. */
    private static final int RESPONSE_LIMIT = 4 * 1024 * 1024;
    /** Один общий клиент с запретом redirects. */
    private final HttpClient client = HttpClient.newBuilder().proxy(ProxySelector.of(null))
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    /** JSON-парсер, используемый приложением. */
    private final ObjectMapper mapper;

    /** Подключает парсер. */
    public LocalJsonClient(ObjectMapper mapper) { this.mapper = mapper; }

    /** Возвращает JSON и заголовки только успешного ответа, с ограниченным временем ожидания. */
    public HttpResponse<JsonNode> post(String endpoint, String path, JsonNode body, String token, int seconds) {
        URI base = LocalEndpoint.validate(endpoint);
        if (!List.of("/v1/chat/completions", "/v1/status", "/v1/embeddings", "/v1/context-packages", "/v1/tools/evidence", "/v1/tools/validate", "/v1/tools/stage", "/v1/tools/stage-validation").contains(path)) {
            throw new IllegalArgumentException("Unsupported internal path");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(Duration.ofSeconds(seconds)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return execute(request, token, seconds);
    }

    /** Повтор закрепления знаний использует ключ конкретной операции BPMN. */
    public JsonNode pinContext(String endpoint, JsonNode body, String token, int seconds, java.util.UUID operation) {
        var request=HttpRequest.newBuilder(LocalEndpoint.validate(endpoint).resolve("/v1/context-packages"))
                .timeout(Duration.ofSeconds(seconds)).header("Content-Type","application/json")
                .header("Idempotency-Key",operation.toString())
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return execute(request,token,seconds).body();
    }

    /** Ограниченный интерфейс управления знаниями; адрес и операции не задаются пользователем. */
    public JsonNode knowledge(String endpoint,String path,JsonNode body,String token) {
        String id="[A-Za-z0-9][A-Za-z0-9._-]{0,127}";
        boolean get=body==null;
        boolean allowed=get?(path.matches("/v1/documents[?]offset=[0-9]{1,6}")
            ||path.matches("/v1/documents/"+id)
            ||path.matches("/v1/documents/"+id+"/history[?]offset=[0-9]{1,6}")
            ||path.matches("/v1/documents/"+id+"/revisions/"+id)):
            (path.equals("/v1/knowledge/search")||path.matches("/v1/documents/"+id+"/(revisions|activate|revoke)"));
        if(!allowed)throw new IllegalArgumentException("Unsupported knowledge path");
        HttpRequest.Builder request=HttpRequest.newBuilder(LocalEndpoint.validate(endpoint).resolve(path))
            .timeout(Duration.ofSeconds(30));
        if(get)request.GET();
        else request.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return execute(request,token,30,true).body();
    }

    /**
     * Kaneo's local HTTP endpoint uses HTTP/1.1. Avoid the JDK's implicit h2c upgrade and
     * request JSON explicitly, matching the independently verified Python client.
     */
    static HttpRequest.Builder kaneoRequest(String path,int seconds) {
        if(!path.startsWith("/api/")||path.contains("#")||path.contains("\\"))
            throw new IllegalArgumentException("Invalid Kaneo path");
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:8095"+path))
            .version(HttpClient.Version.HTTP_1_1).header("Accept","application/json")
            .timeout(Duration.ofSeconds(seconds));
    }

    /** Read-only Kaneo directory. Fixed loopback endpoint and path, never a browser-provided URL. */
    public JsonNode kaneoAreas(String token) {
        HttpRequest.Builder request=kaneoRequest("/api/workspace",15).GET();
        return execute(request,token,15,false,true).body();
    }

    /** Read project directory and one bounded board page. No arbitrary URL or method. */
    public JsonNode kaneoProjects(String team,String token) {
        Input.identifier(team);
        var request=kaneoRequest("/api/project?workspaceId="+team,15).GET();
        return execute(request,token,15,false,true).body();
    }
    public JsonNode kaneoBoard(String project,int page,String token) {
        Input.identifier(project);
        if(page<1||page>10000)throw new IllegalArgumentException("Invalid board page");
        var request=kaneoRequest("/api/task/tasks/"+project+"?page="+page+"&limit=30",15).GET();
        return execute(request,token,15).body();
    }

    /** Read one Kaneo task detail or project. Fixed host and resource path. */
    public JsonNode kaneoRead(String resource,String id,String token) {
        if(!List.of("task","project").contains(resource))throw new IllegalArgumentException("Invalid Kaneo resource");
        Input.identifier(id);
        HttpRequest.Builder request=kaneoRequest("/api/"+resource+"/"+id,15).GET();
        return execute(request,token,15).body();
    }

    /** Narrow, explicitly admitted Kaneo write methods; no user-controlled path or URL. */
    public JsonNode kaneoWrite(String operation,String id,JsonNode body,String token) {
        Input.identifier(id);
        String path=switch(operation){
            case "create"->"/api/task/"+id;
            case "status"->"/api/task/status/"+id;
            case "assignee"->"/api/task/assignee/"+id;
            case "comment"->"/api/comment/"+id;
            case "relation"->"/api/task-relation";
            default->throw new IllegalArgumentException("Invalid Kaneo operation");
        };
        var request=kaneoRequest(path,20).header("Content-Type","application/json");
        if(operation.equals("status")||operation.equals("assignee"))request.PUT(HttpRequest.BodyPublishers.ofString(body.toString()));
        else request.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return execute(request,token,20).body();
    }
    public JsonNode kaneoRelated(String resource,String taskId,String token){
        Input.identifier(taskId);
        if(!List.of("task-relation","comment").contains(resource))throw new IllegalArgumentException("Invalid relation resource");
        var request=kaneoRequest("/api/"+resource+"/"+taskId,20).GET();
        return execute(request,token,20,false,true).body();
    }
    public HttpResponse<JsonNode> executeSandbox(String endpoint,JsonNode body,String token,int seconds){
        var base=LocalEndpoint.validate(endpoint);
        var request=HttpRequest.newBuilder(base.resolve("/v1/tools/execute")).timeout(Duration.ofSeconds(seconds))
            .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        return execute(request,token,seconds);
    }

    /** Читает только пакет контекста по UUID через настроенный внутренний адрес. */
    public HttpResponse<JsonNode> getContextPackage(String endpoint, java.util.UUID id, String token, int seconds) {
        URI base = LocalEndpoint.validate(endpoint);
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve("/v1/context-packages/" + id))
                .timeout(Duration.ofSeconds(seconds)).GET();
        return execute(request, token, seconds);
    }

    /** Выполняет ограниченный запрос, сформированный только разрешённым методом. */
    private HttpResponse<JsonNode> execute(HttpRequest.Builder request, String token, int seconds) {
        return execute(request,token,seconds,false);
    }

    private HttpResponse<JsonNode> execute(HttpRequest.Builder request, String token, int seconds,boolean knowledge) {
        return execute(request,token,seconds,knowledge,false);
    }

    private HttpResponse<JsonNode> execute(HttpRequest.Builder request,String token,int seconds,boolean knowledge,boolean array) {
        if (token != null && !token.isBlank()) request.header("Authorization", "Bearer " + token);
        HttpRequest built=request.build();
        boolean kaneo="127.0.0.1".equals(built.uri().getHost())&&built.uri().getPort()==8095;
        boolean tool=java.util.Set.of("/v1/tools/validate","/v1/tools/evidence").contains(built.uri().getPath());
        boolean gateway="127.0.0.1".equals(built.uri().getHost())&&built.uri().getPort()==8088&&"/v1/chat/completions".equals(built.uri().getPath());
        boolean codex="127.0.0.1".equals(built.uri().getHost())&&built.uri().getPort()==8090&&"/v1/chat/completions".equals(built.uri().getPath());
        CompletableFuture<HttpResponse<JsonNode>> pending = client.sendAsync(built,
                info -> HttpResponse.BodySubscribers.mapping(new LimitedBody(), bytes -> {
                    if (info.statusCode() < 200 || info.statusCode() >= 300) {
                        var safe=mapper.createObjectNode();
                        if((gateway||codex)&&bytes.length<=4096){
                            try{
                                String code=mapper.readTree(bytes).path("code").asText("");
                                if((gateway&&safeGatewayError(code))||(codex&&safeCodexError(code)))safe.put("code",code);
                            }catch(Exception ignored){/* Never expose raw upstream errors. */}
                        }
                        return safe;
                    }
                    final JsonNode result;
                    try {
                        result = mapper.readTree(bytes);
                    } catch (Exception failure) {
                        throw new ResponseFault("invalid-json");
                    }
                    if (result == null || (array ? !result.isArray() : !result.isObject()))
                        throw new ResponseFault("unexpected-json-shape");
                    return result;
                }));
        try {
            HttpResponse<JsonNode> response = pending.get(seconds, TimeUnit.SECONDS);
            if(tool&&(response.statusCode()<200||response.statusCode()>=300))
                throw new ApiError(HttpStatus.BAD_GATEWAY,"tool-http-"+response.statusCode());
            if(codex&&(response.statusCode()<200||response.statusCode()>=300)){
                String safe=response.body().path("code").asText("");
                HttpStatus status=response.statusCode()==503?HttpStatus.SERVICE_UNAVAILABLE:response.statusCode()==504?HttpStatus.GATEWAY_TIMEOUT:HttpStatus.BAD_GATEWAY;
                throw new ApiError(status,"codex-adapter-http-"+response.statusCode()+(safe.isBlank()?"":"-"+safe));
            }
            if(gateway&&(response.statusCode()<200||response.statusCode()>=300)){
                String safe=response.body().path("code").asText("");
                HttpStatus status=HttpStatus.resolve(response.statusCode());
                throw new ApiError(status==null?HttpStatus.BAD_GATEWAY:status,
                    "model-gateway-http-"+response.statusCode()+(safe.isBlank()?"":"-"+safe));
            }
            if (response.statusCode() == 429) throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, kaneo?"kaneo-upstream-http-429":knowledge?"knowledge-busy":"runtime-busy");
            if (response.statusCode() == 503) throw ApiError.unavailable("runtime-unavailable");
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                if(knowledge) {
                    HttpStatus status=HttpStatus.resolve(response.statusCode());
                    if(status!=null&&List.of(400,401,403,404,409,413,415).contains(response.statusCode()))
                        throw new ApiError(status,"knowledge-request-rejected");
                }
                throw new ApiError(HttpStatus.BAD_GATEWAY, kaneo?"kaneo-upstream-http-"+response.statusCode():"runtime-rejected");
            }
            return response;
        } catch (java.util.concurrent.TimeoutException timeout) {
            pending.cancel(true);
            throw new ApiError(HttpStatus.GATEWAY_TIMEOUT, tool?"tool-transport-timeout":gateway?"model-gateway-timeout":codex?"codex-timeout":"runtime-timeout");
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw ApiError.unavailable("request-interrupted");
        } catch (java.util.concurrent.ExecutionException failure) {
            String source=kaneo?"kaneo":tool?"tool":gateway?"model-gateway":codex?"codex":knowledge?"knowledge":"runtime";
            throw new ApiError(HttpStatus.BAD_GATEWAY,kaneoFailureCode(failure).replace("kaneo-",source+"-"));
        }
    }

    /** Only the known local gateway's machine codes may appear in diagnostic evidence. */
    private static final java.util.Set<String> SetOfGatewayErrors=java.util.Set.of(
        "gateway-busy","model-busy","unauthorized","forbidden","model-input-limit","invalid-message","invalid-message-content","invalid-messages",
        "invalid-token-request","runtime-rejected","runtime-unavailable","runtime-busy","runtime-timeout","runtime-unavailable-or-invalid",
        "invalid-chat-result","internal-error","invalid-model","invalid-input","invalid-json","invalid-body","body-limit","invalid-length");
    private static final java.util.Set<String> CODEX_ERRORS=java.util.Set.of(
        "unauthorized","unsupported-chat-fields","unsupported-profile","invalid-messages","invalid-message","invalid-message-content",
        "invalid-token-request","input-limit","codex-timeout","codex-idle-timeout","codex-output-limit","codex-exit-error","codex-answer-missing-or-oversized",
        "invalid-codex-answer","invalid-codex-events","unexpected-codex-tool-event","unexpected-codex-event","codex-result-unconfirmed",
        "adapter-quarantined","io-unavailable","internal-error","invalid-length","body-limit","json-required","invalid-json",
        "codex-answer-empty","codex-answer-too-long","codex-answer-invalid-utf8","codex-answer-key-material");
    /** Never forward stderr, event text or unbounded exit metadata. */
    static boolean safeCodexError(String code){
        return CODEX_ERRORS.contains(code)||code.matches("codex-exit-(auth|disk|quota|rate|context|model|memory|network|provider|mcp|unknown)-n?[0-9]{1,10}");
    }
    private static boolean safeGatewayError(String code){
        if(SetOfGatewayErrors.contains(code))return true;
        var match=java.util.regex.Pattern.compile("^codex-adapter-http-([45][0-9]{2})(?:-([a-z0-9-]+))?$").matcher(code);
        return match.matches()&&(match.group(2)==null||safeCodexError(match.group(2)));
    }
    /** Classify failures without exposing any raw HTTP body, token, or exception message. */
    static String kaneoFailureCode(Throwable failure){
        for(int depth=0;failure!=null&&depth<12;depth++,failure=failure.getCause()){
            if(failure instanceof ResponseFault fault)return "kaneo-"+fault.code;
            if(failure instanceof java.net.ConnectException)return "kaneo-connect-failed";
            if(failure instanceof java.net.http.HttpTimeoutException)return "kaneo-transport-timeout";
            if(failure instanceof java.net.ProtocolException)return "kaneo-protocol-error";
            if(failure instanceof java.io.EOFException)return "kaneo-response-ended";
            if(failure instanceof java.io.IOException)return "kaneo-transport-error";
        }
        return "kaneo-client-failed";
    }
    private static final class ResponseFault extends RuntimeException{
        private final String code;
        ResponseFault(String code){super(code);this.code=code;}
    }

    /** Потоковый подписчик ограничивает размер ответа до выделения чрезмерной памяти. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        /** Буфер ограничен RESPONSE_LIMIT. */
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();
        /** Будущий итог чтения. */
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        /** Подписка нужна для отмены чтения при превышении лимита. */
        private Flow.Subscription subscription;

        /** Возвращает результат чтения. */
        @Override public java.util.concurrent.CompletionStage<byte[]> getBody() { return result; }
        /** Запрашивает первую часть потока. */
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            value.request(1);
        }
        /** Проверяет длину до копирования и запрашивает следующую часть. */
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > RESPONSE_LIMIT - data.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new ResponseFault("response-limit-exceeded"));
                    return;
                }
                byte[] part = new byte[buffer.remaining()];
                buffer.get(part);
                data.writeBytes(part);
            }
            subscription.request(1);
        }
        /** Завершает запрос при ошибке транспорта. */
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        /** Возвращает полный ограниченный ответ. */
        @Override public void onComplete() { result.complete(data.toByteArray()); }
    }
}
