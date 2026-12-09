package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Ограниченное подмножество AG-UI для индивидуальных консультаций.
 * Исполнитель модели возвращает цельный ответ; SSE-последовательность формируется после его проверки.
 */
@RestController
public final class ConsultationController {
    /** Проверенные человеческие идентичности. */
    private final Access access;
    /** Единственная допустимая область пилота. */
    private final OrchestratorSettings settings;
    /** Исполнитель без инструментов и полномочий изменения. */
    private final AgentRuntime runtime;
    /** Сериализация событий. */
    private final ObjectMapper mapper;
    /** Одна консультация одновременно; не занимает все HTTP-потоки. */
    private final Semaphore slots=new Semaphore(1);

    /** Подключает зависимости. */
    public ConsultationController(Access access,OrchestratorSettings settings,AgentRuntime runtime,ObjectMapper mapper) {
        this.access=access; this.settings=settings; this.runtime=runtime; this.mapper=mapper;
    }

    /** Проверяет каждый элемент протокола и возвращает только ограниченную последовательность событий. */
    @PostMapping(value="/v1/workspace/consult",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<String> consult(HttpServletRequest request) {
        Access.Identity actor=access.authenticate(request);
        actor.require("read");
        if(!settings.scope().equals(actor.scope())) throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        ObjectNode input=Input.read(request,mapper);
        Input.only(input,"threadId","runId","state","messages","tools","context","forwardedProps");
        UUID thread=uuid(Input.text(input,"threadId",36));
        UUID run=uuid(Input.text(input,"runId",36));
        if(!input.path("tools").isArray() || !input.path("tools").isEmpty() ||
                !input.path("context").isArray() || !input.path("context").isEmpty())
            throw ApiError.invalid("consultation-tools-or-context-forbidden");
        if(!(input.get("forwardedProps") instanceof ObjectNode props) || !(input.get("state") instanceof ObjectNode state))
            throw ApiError.invalid("invalid-consultation-state");
        Input.only(props,"role","service");
        Input.only(state,"contextPackageId");
        String role=Input.id(props,"role"), service=Input.id(props,"service");
        actor.require("consult:"+role);
        UUID packageId=state.hasNonNull("contextPackageId")?uuid(Input.text(state,"contextPackageId",36)):null;
        JsonNode raw=input.path("messages");
        if(!raw.isArray() || raw.isEmpty() || raw.size()>12) throw ApiError.invalid("invalid-consultation-messages");
        ArrayNode messages=mapper.createArrayNode();
        String latest=null;
        java.util.Set<String> ids=new java.util.HashSet<>();
        for(JsonNode entry:raw) {
            if(!(entry instanceof ObjectNode message)) throw ApiError.invalid("invalid-consultation-message");
            Input.only(message,"id","role","content");
            String id=Input.text(message,"id",128);
            if(!ids.add(id)) throw ApiError.invalid("duplicate-message");
            String kind=Input.text(message,"role",16);
            if(!List.of("user","assistant").contains(kind)) throw ApiError.invalid("invalid-consultation-role");
            String content=Input.text(message,"content","user".equals(kind)?1000:6000);
            Input.rejectKeyMaterial(content);
            messages.addObject().put("role",kind).put("content",content);
            latest="user".equals(kind)?content:null;
        }
        if(latest==null || Input.utf8Bytes(messages.toString())>18000)
            throw ApiError.invalid("consultation-history-limit");
        if(!slots.tryAcquire()) throw new ApiError(HttpStatus.TOO_MANY_REQUESTS,"consultation-busy");
        try {
            AgentRuntime.Consultation result=runtime.consult(actor.id(),role,service,thread,packageId,messages,latest);
            String messageId=UUID.randomUUID().toString();
            StringBuilder events=new StringBuilder();
            event(events,Map.of("type","RUN_STARTED","threadId",thread.toString(),"runId",run.toString()));
            event(events,Map.of("type","TEXT_MESSAGE_START","messageId",messageId,"role","assistant"));
            event(events,Map.of("type","TEXT_MESSAGE_CONTENT","messageId",messageId,"delta",result.text()));
            event(events,Map.of("type","TEXT_MESSAGE_END","messageId",messageId));
            event(events,Map.of("type","STATE_SNAPSHOT","snapshot",Map.of("contextPackageId",result.packageId().toString(),
                    "sources",result.sources(),"modelRevision",result.modelRevision(),"modelSha256",result.modelSha256(),
                    "contractSha256",result.contractSha256())));
            event(events,Map.of("type","RUN_FINISHED","threadId",thread.toString(),"runId",run.toString()));
            return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(events.toString());
        } finally { slots.release(); }
    }

    /** Формирует один SSE-блок; содержимое экранируется JSON-сериализатором. */
    private void event(StringBuilder output,Map<String,?> event) {
        try { output.append("data: ").append(mapper.writeValueAsString(event)).append("\n\n"); }
        catch(Exception error) { throw new IllegalStateException("Cannot serialize consultation event"); }
    }

    /** Канонический UUID, не произвольный путь. */
    private UUID uuid(String text) {
        try {
            UUID id=UUID.fromString(text);
            if(!id.toString().equals(text)) throw new IllegalArgumentException();
            return id;
        } catch(IllegalArgumentException error) { throw ApiError.invalid("invalid-uuid"); }
    }
}
