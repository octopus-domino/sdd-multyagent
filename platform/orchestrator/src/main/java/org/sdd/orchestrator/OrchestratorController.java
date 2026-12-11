package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** API человека и трекера: запуск истории, наблюдение, получение черновиков и явные решения. */
@RestController
public class OrchestratorController {
    /** Проверенные человеческие идентичности. */
    private final Access access;
    /** Единственная допустимая область пилота. */
    private final OrchestratorSettings settings;
    /** Реестр ролей и редакции графа. */
    private final RoleRegistry roles;
    /** Хранилище процессов. */
    private final RunStore store;
    /** Повторная проверка знаний перед выдачей и утверждением. */
    private final AgentRuntime runtime;
    /** Управляемое восстановление. */
    private final WorkflowWorker worker;
    /** Обязательное специализированное согласование. */
    private final ApprovalEngine approvals;
    /** Ограниченный разбор JSON. */
    private final ObjectMapper mapper;

    /** Подключает зависимости. */
    public OrchestratorController(Access access,OrchestratorSettings settings,RoleRegistry roles,RunStore store,
                                  AgentRuntime runtime,WorkflowWorker worker,ObjectMapper mapper,ApprovalEngine approvals) {
        this.access=access;
        this.settings=settings;
        this.roles=roles;
        this.store=store;
        this.runtime=runtime;
        this.worker=worker;
        this.mapper=mapper;
        this.approvals=approvals;
    }

    /** Выдаёт метаданные восьми цифровых ролей. */
    @GetMapping("/v1/agents")
    public List<Map<String,String>> agents(HttpServletRequest request) {
        identity(request,"read");
        return roles.list();
    }

    /** Создаёт новую пользовательскую историю, готовую к автоматической обработке. */
    @PostMapping("/v1/runs")
    @ResponseStatus(HttpStatus.CREATED)
    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> create(HttpServletRequest request) {
        Access.Identity actor=identity(request,"create");actor.require("approve:product");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"storyId","service","story","query","externalApprovalRequired");
        JsonNode external=body.get("externalApprovalRequired");
        if(external==null || !external.isBoolean()) throw ApiError.invalid("external-approval-flag-required");
        String story=Input.text(body,"story",4000);
        String query=Input.text(body,"query",1000);
        Input.rejectKeyMaterial(story);
        Input.rejectKeyMaterial(query);
        Workflow.Run run=Workflow.createProductStory(UUID.randomUUID(),Input.id(body,"storyId"),Input.id(body,"service"),
                story,query,external.booleanValue(),actor.id(),roles.digest());
        store.insert(actor.scope(),run);
        approvals.bindNew(actor.scope(),run);
        return summary(run);
    }

    /** Состояние доступно даже при недоступности модели или источника знаний. */
    @GetMapping("/v1/runs/{id}")
    public Map<String,Object> get(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        return summary(store.get(actor.scope(),id));
    }

    /** Черновики не выдаются без актуального пакета знаний. */
    @GetMapping("/v1/runs/{id}/drafts")
    public List<Workflow.Draft> drafts(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        Workflow.Run run=store.get(actor.scope(),id);
        if(run.current().isEmpty()) return List.of();
        runtime.sources(run);
        return run.current();
    }

    /** Утверждение или возврат: отдельные полномочия для каждой контрольной точки. */
    @PostMapping("/v1/runs/{id}/decision")
    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> decision(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedVersion","snapshotSha256","decision","evidenceRef","externalRef","feedback","architectureReviewRequired");
        Workflow.Run current=store.lock(actor.scope(),id);
        String action=Input.text(body,"decision",16);
        actor.require(action.startsWith("QA_")?"qa:IMPLEMENT":"gate:"+current.stage().name());
        checkVersion(current,body);
        if(current.status()!=Workflow.Status.WAITING_HUMAN||(current.graphVersion()>=3&&!current.stageGate()))
            throw new ApiError(HttpStatus.CONFLICT,"gate-conflict");
        String decision=action;
        JsonNode classification=body.get("architectureReviewRequired");
        if(classification!=null && !classification.isBoolean()) throw ApiError.invalid("invalid-architecture-review-flag");
        String evidence=Input.text(body,"evidenceRef",300);
        String external=optional(body,"externalRef",300);
        String feedback=optional(body,"feedback",1500);
        String snapshot=Input.text(body,"snapshotSha256",64);
        Input.rejectKeyMaterial(evidence);
        runtime.verifyContext(current);
        if(List.of("APPROVE","QA_PASS").contains(decision)) {
            runtime.verifyArtifacts(current);
            approvals.requirePassed(actor.scope(),current);
        }
        if(current.stage()==Workflow.Stage.IMPLEMENT && List.of("QA_PASS","APPROVE").contains(decision)) {
            runtime.verifyToolEvidence(current,evidence);
        }
        if("REWORK".equals(decision))feedback=approvals.reworkFeedback(actor.scope(),current,feedback);
        Workflow.Run next;
        try { next=Workflow.decide(current,actor.id(),snapshot,decision,evidence,external,feedback,classification==null?null:classification.booleanValue()); }
        catch(IllegalStateException error) {
            throw new ApiError(HttpStatus.CONFLICT,"gate-transition-rejected");
        }
        Map<String,Object> result=save(actor,current,next);
        approvals.synchronize(actor.scope(),id);
        return result;
    }

    /** Явный возврат выбранной редакции на доработку; все последующие шаги этапа пересчитываются. */
    @PostMapping("/v1/runs/{id}/rework-artifact")
    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> reworkArtifact(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"read");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedVersion","snapshotSha256","stepId","attempt","sha256","feedback");
        Workflow.Run current=store.lock(actor.scope(),id);
        checkVersion(current,body);
        if(current.status()==Workflow.Status.BLOCKED)actor.require("operate");
        else actor.require("gate:"+current.stage().name());
        String feedback=Input.text(body,"feedback",1500);
        Input.rejectKeyMaterial(feedback);
        runtime.verifyContext(current);
        feedback=approvals.reworkFeedback(actor.scope(),current,feedback);
        Workflow.Run next;
        try {
            next=Workflow.reworkFrom(current,actor.id(),Input.text(body,"snapshotSha256",64),
                Input.id(body,"stepId"),Input.integer(body,"attempt",-1,1,Workflow.MAX_ATTEMPTS),
                Input.text(body,"sha256",64),feedback,DependencyPlanner.independent(current,Input.id(body,"stepId"),mapper));
        } catch(IllegalStateException error) {
            throw new ApiError(HttpStatus.CONFLICT,"artifact-rework-rejected");
        }
        Map<String,Object> result=save(actor,current,next);
        approvals.synchronize(actor.scope(),id);
        return result;
    }

    /** Повтор заблокированной задачи не изменяет историю и не сбрасывает лимиты. */
    @PostMapping("/v1/runs/{id}/retry")
    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> retry(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=identity(request,"operate");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedVersion");
        Workflow.Run current=store.lock(actor.scope(),id);
        checkVersion(current,body);
        runtime.requireWorkflow(current);
        Workflow.Run next;
        try { next=Workflow.retry(current); }
        catch(IllegalStateException error) { throw new ApiError(HttpStatus.CONFLICT,"retry-not-allowed"); }
        Map<String,Object> result=save(actor,current,next);
        approvals.synchronize(actor.scope(),id);
        return result;
    }

    /** Оператор подтверждает восстановление вручную; повтор запускается отдельной операцией. */
    @PostMapping("/v1/runs/{id}/recover")
    public Map<String,Object> recover(@PathVariable UUID id,HttpServletRequest request) {
        identity(request,"operate");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedVersion");
        return summary(worker.recover(id,Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE)));
    }

    /** Привязка всех запросов к единственной области, обслуживаемой downstream-токенами. */
    private Access.Identity identity(HttpServletRequest request,String permission) {
        Access.Identity actor=access.authenticate(request);
        actor.require(permission);
        if(!settings.scope().equals(actor.scope())) throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        return actor;
    }

    /** Проверяет ожидаемую версию до обращения к зависимости. */
    private void checkVersion(Workflow.Run run,ObjectNode body) {
        if(run.version()!=Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE))
            throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
    }

    /** Проверяет необязательные человеческие замечания и ссылки. */
    private String optional(ObjectNode body,String field,int limit) {
        if(!body.has(field)) return null;
        String value=Input.text(body,field,limit);
        Input.rejectKeyMaterial(value);
        return value;
    }

    /** Не перезаписывает конкурентное решение или результат. */
    private Map<String,Object> save(Access.Identity actor,Workflow.Run old,Workflow.Run next) {
        if(!store.replace(actor.scope(),old,next)) throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
        return summary(next);
    }

    /** Метаданные истории без текстов артефактов и замечаний, которые могут содержать отозванные знания. */
    static Map<String,Object> summary(Workflow.Run run) {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("id",run.id());
        result.put("storyId",run.storyId());
        result.put("version",run.version());
        result.put("status",run.status());
        result.put("step",run.step());
        result.put("stage",run.stage());
        result.put("attempts",run.attempts());
        result.put("failure",run.failure());
        result.put("snapshotSha256",run.snapshotSha256());
        result.put("workflowSha256",run.workflowSha256());
        result.put("graphVersion",run.graphVersion());
        result.put("approvalPhase",run.approvalPhase());
        result.put("reuseSteps",run.reuse().stream().map(Workflow.Draft::stepId).toList());
        result.put("contextPackageId",run.contextPackageId());
        result.put("architectureReviewRequired",run.requiresArchitectureReview());
        result.put("history",run.history().stream().map(d->Map.of("stepId",d.stepId(),"role",d.role(),
                "attempt",d.attempt(),"sha256",d.sha256(),"modelRevision",d.modelRevision(),
                "modelSha256",d.modelSha256(),"contractSha256",d.contractSha256())).toList());
        result.put("decisions",run.decisions().stream().map(d->{
            Map<String,Object> item=new LinkedHashMap<>();
            item.put("stage",d.stage()); item.put("decision",d.decision());
            item.put("actor",d.actor()); item.put("snapshotSha256",d.snapshotSha256());
            if(d.stage()==Workflow.Stage.IMPLEMENT && List.of("QA_PASS","APPROVE").contains(d.decision()))
                item.put("receiptId",d.evidenceRef());
            return item;
        }).toList());
        return result;
    }
}
