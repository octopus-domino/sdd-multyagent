package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Представления рабочего места поверх существующего процесса, без собственного механизма утверждения. */
@RestController
@RequestMapping("/v1/workspace")
public final class WorkspaceController {
    /** Проверка личности человека. */
    private final Access access;
    /** Разрешённая область пилота. */
    private final OrchestratorSettings settings;
    /** Данные процесса и замечания. */
    private final RunStore store;
    /** Проверка действующих знаний и квитанций. */
    private final AgentRuntime runtime;
    /** Ролевые инструкции. */
    private final RoleRegistry roles;
    /** Разбор ограниченных JSON-запросов. */
    private final ObjectMapper mapper;

    /** Подключает зависимости через конструктор. */
    public WorkspaceController(Access access,OrchestratorSettings settings,RunStore store,
                               AgentRuntime runtime,RoleRegistry roles,ObjectMapper mapper) {
        this.access=access; this.settings=settings; this.store=store; this.runtime=runtime;
        this.roles=roles; this.mapper=mapper;
    }

    @org.springframework.beans.factory.annotation.Value("${sdd.bpmn.cutover.enabled:false}")
    private boolean bpmnCutover;

    /** Полномочия берутся из проверенного токена; не из выбора роли в браузере. */
    @GetMapping("/me")
    public Map<String,Object> me(HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        return Map.of("id",actor.id(),"scope",actor.scope(),"permissions",actor.permissions(),
                "roles",roles.list(),"workerEnabled",settings.workerEnabled(),"processMode",bpmnCutover?"BPMN":"LEGACY",
                "steps",Workflow.STEPS.stream().map(s->Map.of("id",s.id(),"role",s.role(),"stage",s.stage().name(),
                    "inputs",s.inputs())).toList());
    }

    /** Последние истории и счётчики по всей разрешённой области. */
    @GetMapping("/runs")
    public RunStore.Page list(@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="ALL") String status,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        if(offset<0 || offset>10000 || !List.of("ALL","READY","RUNNING","WAITING_HUMAN","BLOCKED","COMPLETE").contains(status))
            throw ApiError.invalid("invalid-page");
        return store.page(actor.scope(),offset,30,status);
    }

    /** Один согласованный снимок содержимого; ранее отозванные знания не выдаются. */
    @GetMapping("/runs/{id}")
    public Map<String,Object> details(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        Workflow.Run run=store.get(actor.scope(),id);
        JsonNode sources=run.contextPackageId()==null?mapper.createArrayNode():runtime.sources(run);
        Map<String,Object> result=new java.util.LinkedHashMap<>();
        result.put("summary",OrchestratorController.summary(run));result.put("story",run.story());
        result.put("service",run.service());result.put("creator",run.creator());
        result.put("externalApprovalRequired",run.externalApprovalRequired());result.put("drafts",run.current());
        result.put("history",run.history());result.put("notes",store.notes(actor.scope(),id));result.put("sources",sources);
        result.put("decisions",run.decisions());result.put("workflowCurrent",roles.digest().equals(run.workflowSha256()));
        result.put("steps",Workflow.steps(run).stream().map(s->Map.of("id",s.id(),"role",s.role(),"stage",s.stage().name(),"inputs",s.inputs())).toList());
        return result;
    }

    /** Сохраняет неизменяемое замечание; оно не является решением контрольной точки. */
    @PostMapping("/runs/{id}/notes")
    @ResponseStatus(HttpStatus.CREATED)
    public RunStore.Note note(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"note");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedVersion","stepId","attempt","sha256","line","body");
        Workflow.Run run=store.get(actor.scope(),id);
        int version=Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE);
        if(run.version()!=version) throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
        runtime.verifyContext(run);
        String hash=Input.text(body,"sha256",64);
        if(!hash.matches("[a-f0-9]{64}")) throw ApiError.invalid("invalid-sha256");
        String text=Input.text(body,"body",1500);
        Input.rejectKeyMaterial(text);
        Integer line=body.has("line")?Input.integer(body,"line",-1,1,6001):null;
        if(line!=null && line<1) throw ApiError.invalid("invalid-line");
        int attempt=Input.integer(body,"attempt",-1,1,Workflow.MAX_ATTEMPTS);
        if(attempt<1) throw ApiError.invalid("invalid-attempt");
        return store.addNote(actor.scope(),id,version,Input.id(body,"stepId"),attempt,hash,line,actor.id(),text);
    }

    /** Выдаёт фактическую квитанцию; не выполняет инструмент и не принимает статус от клиента. */
    @PostMapping("/runs/{id}/evidence")
    public JsonNode evidence(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"receiptId","snapshotSha256","expectedVersion");
        Workflow.Run run=store.get(actor.scope(),id);
        if(run.version()!=Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE))
            throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
        runtime.verifyContext(run);
        return runtime.toolReceipt(run,Input.text(body,"receiptId",36),Input.text(body,"snapshotSha256",64));
    }

    /** Привязка запросов к единственной области и действительным полномочиям. */
    private Access.Identity identity(HttpServletRequest request,String permission) {
        Access.Identity actor=access.authenticate(request);
        actor.require("read");
        actor.require(permission);
        if(!settings.scope().equals(actor.scope())) throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        return actor;
    }
}
