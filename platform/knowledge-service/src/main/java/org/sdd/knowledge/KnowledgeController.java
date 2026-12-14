package org.sdd.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** API для явного импорта, публикации, поиска и формирования контекста.
 * Сервис не получает файлы по URL из запросов и не исполняет команды из документов. */
@RestController
public class KnowledgeController {
    /** Проверка полномочий. */
    private final Access access;
    /** Неизменяемые редакции и область доступа. */
    private final KnowledgeStore store;
    /** Векторизация через шлюз. */
    private final EmbeddingClient embeddings;
    /** JSON-парсер. */
    private final ObjectMapper mapper;

    /** Подключает зависимости через конструктор. */
    public KnowledgeController(Access access, KnowledgeStore store, EmbeddingClient embeddings, ObjectMapper mapper) {
        this.access = access;
        this.store = store;
        this.embeddings = embeddings;
        this.mapper = mapper;
    }

    /** Импортирует текстовую редакцию как неактивную; согласование выполняется отдельно. */
    @PostMapping("/v1/documents/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> create(@PathVariable String id, HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("write");
        Input.identifier(id);
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "revision", "title", "source", "sourceRevision", "service", "content");
        String revision = Input.id(input, "revision");
        String title = Input.text(input, "title", 300);
        String source = Input.text(input, "source", 1000);
        String sourceRevision = Input.text(input, "sourceRevision", 200);
        String service = Input.id(input, "service");
        String content = Input.text(input, "content", 60000);
        for (String value : List.of(title, source, sourceRevision, content)) Input.rejectKeyMaterial(value);
        if (Input.utf8Bytes(content) > 180000) throw ApiError.invalid("document-too-large");
        List<String> chunks;
        try { chunks = Chunker.split(content); }
        catch (IllegalArgumentException error) { throw ApiError.invalid("too-many-chunks"); }
        if (chunks.isEmpty()) throw ApiError.invalid("empty-document");
        List<String> vectors = embeddings.enabled() ? embeddings.vectors(chunks) : List.of();
        String sha256 = hash(content);
        store.importRevision(identity, new KnowledgeStore.Revision(id, revision, title, source, sourceRevision, service, content, sha256),
                chunks, vectors, embeddings.digest());
        return Map.of("documentId", id, "revision", revision, "sha256", sha256, "active", false, "chunks", chunks.size());
    }

    /** Уполномоченный оператор связывает конкретную редакцию с реальным подтверждением согласования. */
    @PostMapping("/v1/documents/{id}/activate")
    public Map<String,Object> activate(@PathVariable String id, HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("activate");
        Input.identifier(id);
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "revision", "expectedCurrentRevision", "approvalRef");
        String revision = Input.id(input, "revision");
        String reference = Input.text(input, "approvalRef", 300);
        Input.rejectKeyMaterial(reference);
        store.changeActive(identity, id, expected(input), revision, reference);
        return Map.of("documentId", id, "activeRevision", revision);
    }

    /** Отзывает активную редакцию; пакеты с такой ссылкой становятся недоступными. */
    @PostMapping("/v1/documents/{id}/revoke")
    public Map<String,Object> revoke(@PathVariable String id, HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("activate");
        Input.identifier(id);
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "expectedCurrentRevision", "reasonRef");
        String reference = Input.text(input, "reasonRef", 300);
        Input.rejectKeyMaterial(reference);
        store.changeActive(identity, id, expected(input), null, reference);
        return Map.of("documentId", id, "active", false);
    }

    /** Каталог документов в проверенной области. */
    @GetMapping("/v1/documents")
    public Map<String,Object> catalog(@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        Access.Identity identity=access.authenticate(request);identity.require("read");
        return store.catalog(identity,page(offset));
    }

    /** История доступна редактору или утверждающему. */
    @GetMapping("/v1/documents/{id}/history")
    public Map<String,Object> revisionPage(@PathVariable String id,@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        return store.revisionPage(reviewIdentity(request),Input.identifier(id),page(offset));
    }

    /** Полное содержимое выбранной редакции. */
    @GetMapping("/v1/documents/{id}/revisions/{revision}")
    public Map<String,Object> revision(@PathVariable String id,@PathVariable String revision,HttpServletRequest request) {
        return store.revisionDocument(reviewIdentity(request),Input.identifier(id),Input.identifier(revision));
    }

    private Access.Identity reviewIdentity(HttpServletRequest request) {
        Access.Identity identity=access.authenticate(request);identity.require("read");
        if(!identity.permissions().contains("write")&&!identity.permissions().contains("activate"))
            throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        return identity;
    }

    private int page(int offset) {
        if(offset<0||offset>100000)throw ApiError.invalid("invalid-page");
        return offset;
    }

    /** Получает подтверждённую текущую редакцию. */
    @GetMapping("/v1/documents/{id}")
    public Map<String,Object> document(@PathVariable String id, HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("read");
        return store.activeDocument(identity, Input.identifier(id));
    }

    /** Получает историю для уполномоченного редактора. */
    @GetMapping("/v1/documents/{id}/revisions")
    public List<Map<String,Object>> revisions(@PathVariable String id, HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("write");
        return store.revisions(identity, Input.identifier(id));
    }

    /** Поиск с явным режимом; при недоступности смыслового поиска не подменяет его лексическим. */
    @PostMapping("/v1/knowledge/search")
    public Map<String,Object> search(HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("read");
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "query", "service", "mode", "limit");
        String query = query(input);
        String mode = mode(input);
        String vector = vector(mode, query);
        int limit = Input.integer(input, "limit", 10, 1, 25);
        var results = store.search(identity, query, Input.id(input, "service"), vector, embeddings.digest(), limit);
        return Map.of("mode", mode, "results", results, "status", results.isEmpty() ? "NO_CANDIDATES" : "CANDIDATES");
    }

    /** Создаёт пакет ссылок с отдельным ограничением длины текста. */
    @PostMapping("/v1/context-packages")
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeStore.ContextPackage context(HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("read");
        ObjectNode input = Input.read(request, mapper);
        Input.only(input, "storyId", "query", "service", "mode", "limit", "maxChars");
        String storyId = Input.id(input, "storyId");
        String query = query(input);
        String mode = mode(input);
        String vector = vector(mode, query);
        int limit = Input.integer(input, "limit", 10, 1, 25);
        int maxChars = Input.integer(input, "maxChars", 12000, 1000, 40000);
        String key=request.getHeader("Idempotency-Key");
        if(key!=null&&!key.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))throw ApiError.invalid("invalid-operation-key");
        return store.createPackage(identity, storyId, mode, query, Input.id(input, "service"), vector, embeddings.digest(), limit, maxChars,key);
    }

    /** Повторная выдача выполняется только после проверки действующих версий. */
    @GetMapping("/v1/context-packages/{id}")
    public KnowledgeStore.ContextPackage contextById(@PathVariable UUID id, HttpServletRequest request) {
        Access.Identity identity = access.authenticate(request);
        identity.require("read");
        return store.getPackage(identity, id);
    }

    /** Явный null означает, что предыдущая активная редакция отсутствует. */
    private String expected(ObjectNode input) {
        JsonNode node = input.get("expectedCurrentRevision");
        if (node == null) throw ApiError.invalid("expected-current-revision-required");
        return node.isNull() ? null : Input.id(input, "expectedCurrentRevision");
    }

    /** Проверяет и ограничивает запрос поиска. */
    private String query(ObjectNode input) {
        String query = Input.text(input, "query", 1000);
        Input.rejectKeyMaterial(query);
        return query;
    }

    /** По умолчанию безопасный точный поиск, смысловой режим запрашивается явно. */
    private String mode(ObjectNode input) {
        String mode = input.has("mode") ? Input.text(input, "mode", 16) : "lexical";
        if (!List.of("lexical", "hybrid").contains(mode)) throw ApiError.invalid("invalid-mode");
        return mode;
    }

    /** Вызывает шлюз до входа в транзакцию базы данных. */
    private String vector(String mode, String query) {
        return "hybrid".equals(mode) ? embeddings.vectors(List.of(query)).getFirst() : null;
    }

    /** Вычисляет контрольную сумму исходного UTF-8 текста. */
    private String hash(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
