package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Единственная внешняя граница управления Flowable. Движок не предоставляет браузеру прямой REST API. */
@RestController
@RequestMapping("/v1/approvals")
public final class ApprovalController {
    private final ApprovalEngine engine;
    private final Access access;
    private final OrchestratorSettings settings;
    private final ObjectMapper mapper;
    public ApprovalController(ApprovalEngine engine,Access access,OrchestratorSettings settings,ObjectMapper mapper) {
        this.engine=engine;this.access=access;this.settings=settings;this.mapper=mapper;
    }
    /** Матрица и история версий. */
    @GetMapping("/config")
    public Map<String,Object> config(@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        return engine.config(identity(request).scope(),page(offset));
    }
    /** Версия политики, BPMN и DMN. */
    @GetMapping("/policies/{id}")
    public Map<String,Object> policy(@PathVariable UUID id,HttpServletRequest request) {
        return engine.policy(identity(request).scope(),id);
    }
    /** Создаёт новую редакцию; произвольные XML/скрипты не принимаются. */
    @PostMapping("/policies")
    @ResponseStatus(HttpStatus.CREATED)
    public ApprovalState.Policy publish(HttpServletRequest request) {
        Access.Identity actor=identity(request);actor.require("approval:admin");
        ObjectNode body=Input.read(request,mapper);Input.only(body,"expectedActive","config");
        UUID expected=body.hasNonNull("expectedActive")?uuid(Input.text(body,"expectedActive",36)):null;
        if(!body.has("expectedActive"))throw ApiError.invalid("approval-expected-active-required");
        JsonNode node=body.path("config");
        if(!(node instanceof ObjectNode object))throw ApiError.invalid("approval-config-required");
        Input.only(object,"rules","assignees");
        if(!object.path("rules").isObject()||!object.path("assignees").isObject())throw ApiError.invalid("approval-config-required");
        for(JsonNode rule:object.path("rules")) {
            if(!(rule instanceof ObjectNode r))throw ApiError.invalid("approval-rule-invalid");
            Input.only(r,"owner","reviewers","architectureReviewer","externalReviewer","securityReviewer","mode","dueHours","reminderMinutes","escalationHours","escalationRole","delegation");
            if(r.size()!=11||!r.path("owner").isTextual()||!r.path("reviewers").isArray()||
                !r.path("architectureReviewer").isBoolean()||!r.path("externalReviewer").isBoolean()||!r.path("securityReviewer").isBoolean()||
                !r.path("mode").isTextual()||!r.path("dueHours").isIntegralNumber()||!r.path("dueHours").canConvertToInt()||
                !r.path("reminderMinutes").isIntegralNumber()||!r.path("reminderMinutes").canConvertToInt()||
                !r.path("escalationHours").isIntegralNumber()||!r.path("escalationHours").canConvertToInt()||
                !r.path("escalationRole").isTextual()||!r.path("delegation").isBoolean())throw ApiError.invalid("approval-rule-invalid");
            for(JsonNode role:r.path("reviewers"))if(!role.isTextual())throw ApiError.invalid("approval-rule-invalid");
        }
        for(JsonNode value:object.path("assignees"))if(!value.isTextual())throw ApiError.invalid("approval-assignee-invalid");
        ApprovalPolicy.Config config;
        try{config=mapper.treeToValue(object,ApprovalPolicy.Config.class);}catch(Exception e){throw ApiError.invalid("approval-config-invalid");}
        return engine.publish(actor,expected,config);
    }
    /** Персональная очередь и уведомления. */
    @GetMapping("/inbox")
    public Map<String,Object> inbox(@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="0") int eventOffset,HttpServletRequest request) {
        return engine.inbox(identity(request),page(offset),page(eventOffset));
    }
    /** Personal primary review queue, separate from Flowable approval tasks. */
    @GetMapping("/reviews")
    public Map<String,Object> reviews(@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        var rows=engine.initialReviews(identity(request),page(offset));
        return Map.of("rows",rows,"hasNext",rows.size()==30);
    }
    /** Состояние согласования истории. */
    @GetMapping("/runs/{id}")
    public Map<String,Object> view(@PathVariable UUID id,@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        return engine.view(identity(request).scope(),id,page(offset));
    }
    /** Ручная актуализация без произвольного изменения маршрута. */
    @PostMapping("/runs/{id}/sync")
    public Map<String,Object> sync(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request);
        ObjectNode body=Input.read(request,mapper);Input.only(body);
        engine.synchronize(actor.scope(),id);return engine.view(actor.scope(),id,0);
    }
    /** Явный перевод истории на опубликованную текущую политику. */
    @PostMapping("/runs/{id}/rebind")
    public Map<String,Object> rebind(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request);actor.require("approval:admin");
        ObjectNode body=Input.read(request,mapper);Input.only(body,"expectedVersion","expectedApprovalVersion","policyId","reason");
        String reason=Input.text(body,"reason",1000);Input.rejectKeyMaterial(reason);
        engine.rebind(actor,id,Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE),Input.integer(body,"expectedApprovalVersion",-1,0,Integer.MAX_VALUE),uuid(Input.text(body,"policyId",36)),reason);
        return engine.view(actor.scope(),id,0);
    }
    /** Явная классификация влияния на безопасность. */
    @PostMapping("/runs/{id}/classify")
    public Map<String,Object> classify(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request);ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedVersion","expectedApprovalVersion","securityImpact","reason");
        if(!body.path("securityImpact").isBoolean())throw ApiError.invalid("security-impact-required");
        String reason=Input.text(body,"reason",1000);Input.rejectKeyMaterial(reason);
        engine.classify(actor,id,Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE),Input.integer(body,"expectedApprovalVersion",-1,0,Integer.MAX_VALUE),body.path("securityImpact").booleanValue(),reason);
        return engine.view(actor.scope(),id,0);
    }
    /** Принятие человеческого решения, а не утверждение со стороны модели. */
    @PostMapping("/runs/{id}/tasks/{taskId}/decision")
    public Map<String,Object> decide(@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request) {
        Access.Identity actor=identity(request);ObjectNode body=Input.read(request,mapper);
        Input.only(body,"revisionSha256","decision","comment","externalRef");
        String comment=optional(body,"comment",1500);
        String external=optional(body,"externalRef",300);
        if(comment==null)comment="";
        engine.decide(actor,id,task(taskId),hash(body),Input.text(body,"decision",16),comment,external);
        return engine.view(actor.scope(),id,0);
    }
    /** Делегирование, включая контролируемое переназначение при эскалации. */
    @PostMapping("/runs/{id}/tasks/{taskId}/delegate")
    public Map<String,Object> delegate(@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request) {
        Access.Identity actor=identity(request);ObjectNode body=Input.read(request,mapper);
        Input.only(body,"revisionSha256","assignee","reason");
        String reason=Input.text(body,"reason",1000);Input.rejectKeyMaterial(reason);
        engine.delegate(actor,id,task(taskId),hash(body),Input.id(body,"assignee"),reason);
        return engine.view(actor.scope(),id,0);
    }
    private Access.Identity identity(HttpServletRequest request) {
        Access.Identity actor=access.authenticate(request);actor.require("read");
        if(!settings.scope().equals(actor.scope()))throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        return actor;
    }
    private int page(int value){if(value<0||value>100000)throw ApiError.invalid("approval-page-invalid");return value;}
    private String task(String value){if(!value.matches("[A-Za-z0-9._-]{1,128}"))throw ApiError.invalid("approval-task-id");return value;}
    private UUID uuid(String text){try{UUID id=UUID.fromString(text);if(!id.toString().equals(text))throw new IllegalArgumentException();return id;}catch(IllegalArgumentException e){throw ApiError.invalid("invalid-uuid");}}
    private String hash(ObjectNode body){String value=Input.text(body,"revisionSha256",64);if(!value.matches("[a-f0-9]{64}"))throw ApiError.invalid("invalid-sha256");return value;}
    private String optional(ObjectNode body,String field,int limit){
        if(!body.has(field))return null;
        if(!body.path(field).isTextual()||body.path(field).asText().length()>limit)throw ApiError.invalid("approval-text-invalid");
        String value=body.path(field).asText();Input.rejectKeyMaterial(value);return value.isBlank()?null:value;
    }
}
