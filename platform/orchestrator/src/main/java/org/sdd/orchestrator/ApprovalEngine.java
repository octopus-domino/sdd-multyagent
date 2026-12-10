package org.sdd.orchestrator;

import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.HistoryService;
import org.flowable.task.api.Task;
import org.flowable.dmn.api.DmnRepositoryService;
import org.flowable.dmn.api.DmnDecisionService;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.sdd.orchestrator.ApprovalState.*;

/** Исполнение человеческих задач Flowable и доменные гарантии точной редакции.
 * Все изменения сериализуются блокировкой истории; BPMN и доменная запись используют один datasource.
 */
@Service
public class ApprovalEngine {
    private final ApprovalStore store;
    private final RunStore runs;
    private final AgentRuntime runtime;
    private final ApprovalArtifacts artifacts;
    private final Access.Settings identities;
    private final RepositoryService repository;
    private final RuntimeService processes;
    private final TaskService tasks;
    private final HistoryService history;
    private final DmnRepositoryService dmnRepository;
    private final DmnDecisionService decisions;

    public ApprovalEngine(ApprovalStore store,RunStore runs,AgentRuntime runtime,ApprovalArtifacts artifacts,
            Access.Settings identities,RepositoryService repository,RuntimeService processes,TaskService tasks,
            HistoryService history,DmnRepositoryService dmnRepository,DmnDecisionService decisions) {
        this.store=store;this.runs=runs;this.runtime=runtime;this.artifacts=artifacts;this.identities=identities;
        this.repository=repository;this.processes=processes;this.tasks=tasks;this.history=history;
        this.dmnRepository=dmnRepository;this.decisions=decisions;
    }
    /** Каталог только людей с назначенными полномочиями в области. Токены не возвращаются. */
    public Map<String,Set<String>> directory(String scope) {
        Map<String,Set<String>> out=new TreeMap<>();
        for(Access.Client client:identities.clients())if(scope.equals(client.scope())&&client.permissions().contains("read")) {
            Set<String> roles=new LinkedHashSet<>();
            for(String role:ApprovalPolicy.ROLES)if(client.permissions().contains("approve:"+role))roles.add(role);
            if(!roles.isEmpty())out.put(client.id(),Set.copyOf(roles));
        }
        return out;
    }
    /** Обзор матрицы и доступных назначений. */
    @Transactional(readOnly=true)
    public Map<String,Object> config(String scope,int offset) {
        store.scope(scope);UUID active=store.active(scope);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("active",active==null?null:store.policy(scope,active));result.put("versions",store.policies(scope,offset));
        result.put("defaults",ApprovalPolicy.defaults());result.put("roles",ApprovalPolicy.ROLES);result.put("directory",directory(scope));
        return result;
    }
    /** Содержимое конкретной версии и исполняемые определения, а не только картинка. */
    @Transactional(readOnly=true)
    public Map<String,Object> policy(String scope,UUID id) {
        store.scope(scope);Policy policy=store.policy(scope,id);
        var definitions=store.definitions(scope,id);
        return Map.of("policy",policy,"dmn",definitions.dmn(),"parallelBpmn",definitions.parallelBpmn(),
            "sequentialBpmn",definitions.sequentialBpmn());
    }
    /** Публикация атомарна с развёртыванием определений. Не принимает XML или выражения от пользователя. */
    @Transactional
    public Policy publish(Access.Identity actor,UUID expected,ApprovalPolicy.Config config) {
        actor.require("approval:admin");store.scope(actor.scope());
        try{ApprovalPolicy.validate(config,directory(actor.scope()));}
        catch(IllegalArgumentException|NullPointerException e){throw ApiError.invalid("approval-policy-invalid");}
        UUID active=store.lockActive(actor.scope());
        require(Objects.equals(active,expected),"approval-policy-conflict");
        int version=active==null?1:store.policy(actor.scope(),active).version()+1;
        if(version>1000)throw ApiError.unavailable("approval-policy-limit");
        UUID id=UUID.randomUUID();String key=ApprovalPolicy.key(id);
        String dmn=ApprovalPolicy.dmn(id,config),parallel=ApprovalPolicy.bpmn(id,false),sequential=ApprovalPolicy.bpmn(id,true);
        dmnRepository.createDeployment().name(key).addString(key+".dmn",dmn).deploy();
        repository.createDeployment().name(key).addString(key+"_parallel.bpmn20.xml",parallel)
            .addString(key+"_sequential.bpmn20.xml",sequential).deploy();
        String sha=Workflow.hash(dmn+"|"+parallel+"|"+sequential+"|"+store.json(new TreeMap<>(config.assignees())));
        Policy policy=new Policy(id,version,sha,config,actor.id(),Instant.now().toString());
        // Каждая ветвь DMN реально исполняется перед публикацией.
        for(String type:ApprovalPolicy.defaults().keySet())for(boolean arch:List.of(false,true))for(boolean external:List.of(false,true))for(boolean security:List.of(false,true))
            route(policy,type,arch,external,security);
        store.publish(actor.scope(),policy,dmn,parallel,sequential);return policy;
    }
    /** Результат Flowable DMN должен совпадать с ожидаемой ветвью проверенной политики. */
    private ApprovalPolicy.Route route(Policy policy,String type,boolean arch,boolean external,boolean security) {
        ApprovalPolicy.Route expected=ApprovalPolicy.route(type,policy.config().rules().get(type),arch,external,security);
        Map<String,Object> result=decisions.createExecuteDecisionBuilder().decisionKey(ApprovalPolicy.key(policy.id()))
            .variables(Map.of("artifactType",type,"architectureImpact",Boolean.toString(arch),"externalApproval",Boolean.toString(external),"securityImpact",Boolean.toString(security)))
            .executeDecisionWithSingleResult();
        try {
            if(result==null||!ApprovalPolicy.routeKey(expected).equals(result.get("routeKey")))throw new IllegalArgumentException();
            ApprovalPolicy.Route actual=new ApprovalPolicy.Route(type,(String)result.get("ownerRole"),
                List.of(((String)result.get("reviewerRoles")).split(",",-1)),(String)result.get("mode"),
                Integer.parseInt((String)result.get("dueHours")),Integer.parseInt((String)result.get("reminderMinutes")),
                Integer.parseInt((String)result.get("escalationHours")),(String)result.get("escalationRole"),
                "true".equals(result.get("delegation")),"true".equals(result.get("externalEvidence")));
            if(!actual.equals(expected)||!List.of("true","false").contains(result.get("delegation"))
                    ||!List.of("true","false").contains(result.get("externalEvidence")))throw new IllegalArgumentException();
            return actual;
        }catch(RuntimeException e){throw ApiError.unavailable("approval-dmn-mismatch");}
    }
    /** Новая история закрепляется за активной версией. Отсутствие политики блокирует запуск. */
    @Transactional
    public void bindNew(String scope,Workflow.Run run) {
        store.scope(scope);UUID policy=store.active(scope);
        if(policy==null)throw ApiError.unavailable("approval-policy-required");
        if(store.state(scope,run.id())!=null)throw new IllegalStateException("approval-binding-exists");
        State initial=new State(policy,List.of(),Map.of(),true);
        store.event(scope,run.id(),null,"BOUND","system",null,Map.of("policyId",policy));
        if(run.graphVersion()==4) {
            Policy pinned=store.policy(scope,policy);
            if(!run.creator().equals(pinned.config().assignees().get("product")))
                throw new ApiError(HttpStatus.FORBIDDEN,"story-product-owner-required");
        }
        if(run.graphVersion()>=3)initial=reconcile(scope,run,initial);
        store.save(scope,run.id(),null,initial,run.version());
    }
    /** Автоматическая и ручная синхронизация используют тот же путь. */
    @Transactional
    public void synchronize(String scope,UUID id) {
        Workflow.Run run=runs.lock(scope,id);runtime.requireWorkflow(run);store.scope(scope);
        Stored old=store.state(scope,id);
        if(old==null) {
            if(run.status()!=Workflow.Status.WAITING_HUMAN)return;
            UUID active=store.active(scope);
            if(active==null)throw ApiError.unavailable("approval-policy-required");
            old=null;
            State state=new State(active,List.of(),Map.of(),true);
            store.event(scope,id,null,"BOUND","system",null,Map.of("policyId",active,"legacyEnrollment",true));
            State updated=reconcile(scope,run,state);
            store.save(scope,id,null,updated,run.version());
            releaseApproved(scope,run,updated);
        } else {
            State updated=reconcile(scope,run,old.state());
            store.save(scope,id,old,updated,run.version());
            releaseApproved(scope,run,updated);
        }
    }

    /** Reused identical approved rounds also release the artifact, without creating a fake human decision. */
    private void releaseApproved(String scope,Workflow.Run run,State state) {
        if(run.graphVersion()<3||run.status()!=Workflow.Status.WAITING_HUMAN||run.stageGate()||"REVIEW".equals(run.approvalPhase())
            ||state.activeKeys().isEmpty()
            ||state.activeKeys().values().stream().anyMatch(key->!"APPROVED".equals(state.round(key).status())))return;
        requirePassed(scope,run);
        Workflow.Run next=Workflow.afterArtifactApproval(run);
        require(runs.replace(scope,run,next),"version-conflict");
        synchronize(scope,run.id()); // at most one release: next is READY, BLOCKED or a stage GATE
    }

    /** Смена политики — явное действие администратора только у остановленной истории. */
    @Transactional
    public void rebind(Access.Identity actor,UUID id,int version,int approvalVersion,UUID policyId,String reason) {
        actor.require("approval:admin");Workflow.Run run=runs.lock(actor.scope(),id);runtime.requireWorkflow(run);store.scope(actor.scope());
        require(run.version()==version&&run.status()==Workflow.Status.WAITING_HUMAN,"approval-run-conflict");
        require(run.graphVersion()<3||"STORY".equals(run.approvalPhase())||run.stageGate(),"approval-policy-change-at-checkpoint-only");
        require(policyId.equals(store.active(actor.scope())),"approval-policy-not-active");
        Stored old=store.state(actor.scope(),id);
        require(old!=null&&old.version()==approvalVersion&&!old.state().policyId().equals(policyId),"approval-policy-conflict");
        State next=old.state();
        for(Round r:next.rounds())if("PENDING".equals(r.status()))next=next.replace(cancel(actor.scope(),id,r,"SUPERSEDED",actor.id()));
        for(UUID round:next.activeKeys().values())store.event(actor.scope(),id,round,"INVALIDATED",actor.id(),null,Map.of("reason","policy-rebound"));
        next=next.policy(policyId);
        store.event(actor.scope(),id,null,"REBOUND",actor.id(),null,Map.of("from",old.state().policyId(),"to",policyId,"reason",reason));
        store.save(actor.scope(),id,old,reconcile(actor.scope(),run,next),run.version());
    }
    /** Классификацию ИБ может изменить только человек с архитектурной или ИБ-компетенцией на G-DESIGN.
     * Без явного решения исходно считается, что влияние есть.
     */
    @Transactional
    public void classify(Access.Identity actor,UUID id,int version,int approvalVersion,boolean security,String reason) {
        if(!actor.permissions().contains("approve:architect")&&!actor.permissions().contains("approve:security"))
            throw new ApiError(HttpStatus.FORBIDDEN,"approval-classification-forbidden");
        Workflow.Run run=runs.lock(actor.scope(),id);runtime.requireWorkflow(run);store.scope(actor.scope());
        require(run.version()==version&&run.status()==Workflow.Status.WAITING_HUMAN&&run.stage()==Workflow.Stage.DESIGN,"approval-run-conflict");
        require(run.graphVersion()<3||"STORY".equals(run.approvalPhase())||run.stageGate(),"approval-policy-change-at-checkpoint-only");
        Stored old=store.state(actor.scope(),id);
        require(old!=null&&old.version()==approvalVersion&&old.state().securityImpact()!=security,"approval-classification-conflict");
        store.event(actor.scope(),id,null,"CLASSIFIED",actor.id(),null,Map.of("securityImpact",security,"reason",reason));
        store.save(actor.scope(),id,old,reconcile(actor.scope(),run,old.state().security(security)),run.version());
    }

    /** Сверяет отпечатки, отзывает устаревшие задачи и создаёт только недостающие. */
    private State reconcile(String scope,Workflow.Run run,State state) {
        Policy policy=store.policy(scope,state.policyId());
        if(run.status()==Workflow.Status.WAITING_HUMAN) {
            verifyAvailableMaterials(run);
            try{ApprovalPolicy.validate(policy.config(),directory(scope));}
            catch(IllegalArgumentException|NullPointerException e){throw ApiError.unavailable("approval-policy-assignees-unavailable");}
        }
        var revisions=artifacts.revisions(run,policy,state.securityImpact());
        // Primary analyst review is a distinct human checkpoint, not a Flowable approval.
        // Do not open the architect/QA round until the analyst explicitly submits the revision.
        if("REVIEW".equals(run.approvalPhase()))revisions=revisions.stream()
            .filter(r->!"requirements".equals(r.unit().key())).toList();
        Map<String,ApprovalGraph.Revision> current=new LinkedHashMap<>();
        revisions.forEach(r->current.put(r.unit().key(),r));
        Map<String,UUID> keys=new LinkedHashMap<>();
        for(var entry:state.activeKeys().entrySet()) {
            Round r=state.round(entry.getValue());var revision=current.get(entry.getKey());
            if(revision==null||!r.revision().revisionSha256().equals(revision.revisionSha256())||!r.policyId().equals(policy.id())) {
                if("PENDING".equals(r.status()))state=state.replace(cancel(scope,run.id(),r,"SUPERSEDED","system"));
                else store.event(scope,run.id(),r.id(),"INVALIDATED","system",null,Map.of("artifact",entry.getKey(),"revision",r.revision().revisionSha256()));
            } else keys.put(entry.getKey(),r.id());
        }
        if(run.status()!=Workflow.Status.WAITING_HUMAN) {
            // До следующей контрольной точки задач нет. Завершённые неизменившиеся решения остаются действительными.
            for(var entry:new ArrayList<>(keys.entrySet())) {
                Round r=state.round(entry.getValue());
                if("PENDING".equals(r.status())){state=state.replace(cancel(scope,run.id(),r,"SUPERSEDED","system"));keys.remove(entry.getKey());}
            }
            return state.active(keys);
        }
        for(var revision:revisions) {
            String key=revision.unit().key();
            if(keys.containsKey(key)) {
                Round existing=state.round(keys.get(key));
                // Тождественные байты после повторной генерации: обновляется только provenance попытки.
                if(existing.revision().unit().attempt()!=revision.unit().attempt()) {
                    existing=existing.rebind(revision);
                    store.event(scope,run.id(),existing.id(),"IDENTICAL_REVISION","system",null,Map.of("attempt",revision.unit().attempt()));
                }
                if("PENDING".equals(existing.status()))existing=refresh(scope,run.id(),existing,policy);
                state=state.replace(existing);continue;
            }
            Round prior=state.rounds().stream().filter(r->r.policyId().equals(policy.id())&&
                r.revision().unit().key().equals(key)&&r.revision().revisionSha256().equals(revision.revisionSha256())&&
                (run.graphVersion()>=3?"APPROVED".equals(r.status()):List.of("APPROVED","REWORK","REJECT").contains(r.status()))).reduce((a,b)->b).orElse(null);
            if(prior!=null) {
                Round reused=prior.rebind(revision);state=state.replace(reused);keys.put(key,reused.id());
                store.event(scope,run.id(),reused.id(),"REUSED_IDENTICAL","system",null,Map.of("artifact",key,"status",reused.status()));
                continue;
            }
            if(state.rounds().size()>=600)throw ApiError.unavailable("approval-round-limit");
            Round opened=start(scope,run,policy,revision,state.securityImpact());state=state.replace(opened);keys.put(key,opened.id());
        }
        return state.active(keys);
    }
    /** Создаёт реальный BPMN экземпляр с фиксированными людьми. */
    private Round start(String scope,Workflow.Run run,Policy policy,ApprovalGraph.Revision revision,boolean security) {
        var route=route(policy,revision.unit().type(),artifacts.architectureImpact(run,revision.unit()),run.externalApprovalRequired(),security);
        require(ApprovalPolicy.routeKey(route).equals(revision.unit().routeSha256()),"approval-route-conflict");
        String producer=artifacts.producer(revision.unit());
        String author="story".equals(producer)?run.creator():policy.config().assignees().get(producer);
        List<Slot> slots=new ArrayList<>();List<String> reviewers=new ArrayList<>();
        for(String role:ApprovalPolicy.participants(route)) {
            String actor=policy.config().assignees().get(role);
            require(actor!=null&&directory(scope).getOrDefault(actor,Set.of()).contains(role),"approval-assignee-invalid");
            require(!Objects.equals(actor,author)||role.equals(route.owner())&&role.equals(producer),"approval-self-review");
            slots.add(new Slot(role,actor,actor,null,"WAITING",null,false,false));
            if(!role.equals(route.owner()))reviewers.add(actor);
        }
        UUID id=UUID.randomUUID();
        String process=processes.startProcessInstanceByKey(ApprovalPolicy.key(policy.id())+
            ("SEQUENTIAL".equals(route.mode())?"_sequential":"_parallel"),id.toString(),
            Map.of("reviewers",new ArrayList<>(reviewers),"owner",policy.config().assignees().get(route.owner()))).getId();
        Round round=new Round(id,policy.id(),revision,route,process,"PENDING",List.copyOf(slots),Instant.now().toString(),null);
        store.event(scope,run.id(),id,"CREATED","system",null,Map.of("artifact",revision.unit().key(),"revision",revision.revisionSha256(),"attempt",revision.unit().attempt(),"policyId",policy.id()));
        return refresh(scope,run.id(),round,policy);
    }
    /** Сопоставляет реальные задачи Flowable с ролевыми слотами и применяет сроки/уведомления. */
    private Round refresh(String scope,UUID run,Round round,Policy policy) {
        List<Slot> slots=new ArrayList<>(round.slots());
        List<Task> live=tasks.createTaskQuery().processInstanceId(round.processId()).list();
        if(live.isEmpty())throw ApiError.unavailable("approval-engine-tasks-missing");
        Instant now=Instant.now();
        Set<String> seen=new LinkedHashSet<>();
        for(Task task:live) {
            if(!List.of("review","owner").contains(task.getTaskDefinitionKey()))throw ApiError.unavailable("approval-engine-task-invalid");
            String original="owner".equals(task.getTaskDefinitionKey())?policy.config().assignees().get(round.route().owner()):
                String.valueOf(tasks.getVariable(task.getId(),"reviewer"));
            int index=-1;
            for(int i=0;i<slots.size();i++)if(slots.get(i).original().equals(original)){index=i;break;}
            if(index<0)throw ApiError.unavailable("approval-engine-task-invalid");
            Slot slot=slots.get(index);
            if("WAITING".equals(slot.status())) {
                require(slot.assignee().equals(task.getAssignee()),"approval-engine-assignee-mismatch");
                Instant due=now.plus(Duration.ofHours(round.route().dueHours()));
                tasks.setDueDate(task.getId(),Date.from(due));slot=slot.withTask(task.getId(),due);
                store.event(scope,run,round.id(),"ASSIGNED","system",slot.assignee(),Map.of("role",slot.role(),"dueAt",slot.dueAt(),"taskId",task.getId()));
            }
            require("PENDING".equals(slot.status())&&task.getId().equals(slot.taskId())&&slot.assignee().equals(task.getAssignee())&&seen.add(slot.taskId()),
                "approval-engine-task-mismatch");
            boolean reminded=slot.reminded(),escalated=slot.escalated();
            var notifications=ApprovalTiming.due(slot,round.route(),now);
            if(notifications.reminder()) {
                store.event(scope,run,round.id(),"REMINDER","system",slot.assignee(),Map.of("role",slot.role(),"dueAt",slot.dueAt(),"taskId",task.getId()));
                reminded=true;
            }
            if(notifications.escalation()) {
                String recipient=policy.config().assignees().get(round.route().escalationRole());
                store.event(scope,run,round.id(),"ESCALATED","system",recipient,Map.of("role",slot.role(),"assignee",slot.assignee(),"dueAt",slot.dueAt(),"taskId",task.getId()));
                escalated=true;
            }
            slots.set(index,slot.notified(reminded,escalated));
        }
        if(slots.stream().anyMatch(s->"PENDING".equals(s.status())&&!seen.contains(s.taskId())))
            throw ApiError.unavailable("approval-engine-task-missing");
        return round.withSlots(slots);
    }
    /** Отрицательное решение и отмена никогда не превращаются в положительное завершение. */
    private Round cancel(String scope,UUID run,Round round,String status,String actor) {
        if(processes.createProcessInstanceQuery().processInstanceId(round.processId()).singleResult()!=null)
            processes.deleteProcessInstance(round.processId(),status);
        List<Slot> slots=round.slots().stream().map(s->List.of("PENDING","WAITING").contains(s.status())?s.decided("CANCELLED"):s).toList();
        store.event(scope,run,round.id(),status,actor,null,Map.of("artifact",round.revision().unit().key()));
        return round.withSlots(slots).finish(status,null);
    }
    /** Проверяет действительность задачи, версии и полномочий непосредственно перед действием. */
    private Round taskRound(State state,String task,String revision,Access.Identity actor,boolean delegation) {
        Round round=state.rounds().stream().filter(r->"PENDING".equals(r.status())&&state.activeKeys().containsValue(r.id())
            &&r.slots().stream().anyMatch(s->task.equals(s.taskId())&&"PENDING".equals(s.status()))).findFirst()
            .orElseThrow(()->new ApiError(HttpStatus.CONFLICT,"approval-task-not-current"));
        require(round.revision().revisionSha256().equals(revision),"approval-revision-conflict");
        Slot slot=slot(round,task);
        boolean assigned=actor.id().equals(slot.assignee())&&actor.permissions().contains("approve:"+slot.role());
        boolean admin=delegation&&actor.permissions().contains("approval:admin");
        boolean escalation=delegation&&slot.escalated()&&actor.id().equals(store.policy(actor.scope(),state.policyId()).config().assignees().get(round.route().escalationRole()))
                &&actor.permissions().contains("approve:"+round.route().escalationRole());
        if(!assigned&&!admin&&!escalation)throw new ApiError(HttpStatus.FORBIDDEN,"approval-task-assignee");
        Task live=tasks.createTaskQuery().taskId(task).singleResult();
        require(live!=null&&round.processId().equals(live.getProcessInstanceId())&&slot.assignee().equals(live.getAssignee()),"approval-engine-task-mismatch");
        return round;
    }
    private Slot slot(Round round,String task) {return round.slots().stream().filter(s->task.equals(s.taskId())).findFirst().orElseThrow();}
    private Round updateSlot(Round round,Slot slot) {return round.withSlots(round.slots().stream().map(s->s.role().equals(slot.role())?slot:s).toList());}
    /** Человек утверждает только назначенную ему задачу. Все обязательные специалисты должны завершить ревью. */
    @Transactional
    public void decide(Access.Identity actor,UUID id,String task,String revision,String decision,String comment,String external) {
        Workflow.Run run=runs.lock(actor.scope(),id);runtime.requireWorkflow(run);store.scope(actor.scope());
        require(run.status()==Workflow.Status.WAITING_HUMAN,"approval-run-conflict");
        verifyAvailableMaterials(run);
        Stored old=store.state(actor.scope(),id);require(old!=null&&old.syncedRunVersion()==run.version(),"approval-sync-required");
        State state=old.state();Round round=taskRound(state,task,revision,actor,false);Slot slot=slot(round,task);
        Policy policy=store.policy(actor.scope(),state.policyId());
        require(artifacts.revisions(run,policy,state.securityImpact()).stream().anyMatch(r->r.revisionSha256().equals(revision)&&r.unit().key().equals(round.revision().unit().key())),"approval-revision-conflict");
        require(List.of("APPROVE","REWORK","REJECT").contains(decision),"approval-decision-invalid");
        require(!comment.isBlank()||"APPROVE".equals(decision),"approval-comment-required");
        boolean owner=slot.role().equals(round.route().owner());
        if(owner&&"APPROVE".equals(decision)) {
            require(round.slots().stream().filter(s->!s.role().equals(slot.role())).allMatch(s->"APPROVE".equals(s.status())),"approval-reviewers-required");
            require(!round.route().externalEvidence()||external!=null&&!external.isBlank(),"approval-external-evidence-required");
        } else require(external==null,"approval-external-evidence-not-allowed");
        Map<String,Object> info=new LinkedHashMap<>();info.put("role",slot.role());info.put("taskId",task);
        info.put("revision",revision);info.put("decision",decision);info.put("comment",comment);
        if(external!=null)info.put("externalRef",external);
        store.event(actor.scope(),id,round.id(),"DECISION",actor.id(),null,info);
        Round changed=updateSlot(round,slot.decided(decision));
        if(!"APPROVE".equals(decision))changed=cancel(actor.scope(),id,changed,decision,actor.id());
        else {
            tasks.complete(task);
            if(owner) {
                require(processes.createProcessInstanceQuery().processInstanceId(round.processId()).singleResult()==null,"approval-process-not-ended");
                changed=changed.finish("APPROVED",external);
            } else changed=refresh(actor.scope(),id,changed,policy);
        }
        State updated=state.replace(changed);
        store.save(actor.scope(),id,old,updated,run.version());
        if(run.graphVersion()>=3) {
            // The final owner completion releases exactly this artifact, not the next stage.
            if("APPROVED".equals(changed.status())) {
                releaseApproved(actor.scope(),run,updated);
            } else if("REWORK".equals(decision)&&!run.stageGate()
                    &&!"story".equals(round.revision().unit().stepId())) {
                String stepId=round.revision().unit().stepId();
                Workflow.Draft target=run.current().stream().filter(x->x.stepId().equals(stepId)).findFirst().orElse(null);
                if(target!=null&&target.stage()==run.stage()) {
                    Workflow.Run next=null;
                    try { next=Workflow.reworkFrom(run,actor.id(),run.snapshotSha256(),stepId,target.attempt(),target.sha256(),
                        comment,artifacts.independent(run,stepId)); }
                    catch(IllegalStateException limit) {
                        // Persist the negative human decision even if the remaining budget forbids regeneration.
                        store.event(actor.scope(),id,round.id(),"REWORK_LIMIT","system",null,Map.of("artifact",stepId));
                    }
                    if(next!=null) {
                        require(runs.replace(actor.scope(),run,next),"version-conflict");
                        synchronize(actor.scope(),id);
                    }
                }
            }
        }
    }
    /** Делегирование сохраняет роль, срок и независимость. Администратор не получает право утверждать. */
    @Transactional
    public void delegate(Access.Identity actor,UUID id,String task,String revision,String assignee,String reason) {
        Workflow.Run run=runs.lock(actor.scope(),id);runtime.requireWorkflow(run);store.scope(actor.scope());
        require(run.status()==Workflow.Status.WAITING_HUMAN,"approval-run-conflict");
        verifyAvailableMaterials(run);
        Stored old=store.state(actor.scope(),id);require(old!=null&&old.syncedRunVersion()==run.version(),"approval-sync-required");
        State state=old.state();Round round=taskRound(state,task,revision,actor,true);Slot slot=slot(round,task);
        Policy policy=store.policy(actor.scope(),state.policyId());
        require(round.route().delegation()&&!slot.assignee().equals(assignee)&&directory(actor.scope()).getOrDefault(assignee,Set.of()).contains(slot.role()),
            "approval-delegation-forbidden");
        require(round.slots().stream().filter(s->!s.role().equals(slot.role())).noneMatch(s->assignee.equals(s.assignee())||assignee.equals(s.original())),
            "approval-independent-assignee-required");
        String producer=artifacts.producer(round.revision().unit());
        String author="story".equals(producer)?run.creator():policy.config().assignees().get(producer);
        require(!Objects.equals(assignee,author)||slot.role().equals(round.route().owner())&&slot.role().equals(producer),"approval-self-review");
        tasks.setAssignee(task,assignee);
        store.event(actor.scope(),id,round.id(),"DELEGATED",actor.id(),assignee,Map.of("role",slot.role(),"taskId",task,"from",slot.assignee(),"reason",reason));
        store.save(actor.scope(),id,old,state.replace(updateSlot(round,slot.delegated(assignee))),run.version());
    }
    /** Добавляет к возврату этапа реальные отрицательные решения специалистов. */
    @Transactional(readOnly=true)
    public String reworkFeedback(String scope,Workflow.Run run,String feedback) {
        store.scope(scope);Stored saved=store.state(scope,run.id());
        if(saved==null)return feedback;
        StringBuilder text=new StringBuilder(feedback==null?"":feedback);
        Set<UUID> rejected=new LinkedHashSet<>();
        for(UUID id:saved.state().activeKeys().values()) {
            Round r=saved.state().round(id);
            if(List.of("REWORK","REJECT").contains(r.status()))rejected.add(id);
        }
        for(Event event:store.negativeDecisions(scope,run.id())) {
            if(!rejected.contains(event.roundId()))continue;
            String comment=String.valueOf(event.details().getOrDefault("comment",""));
            if(comment.isBlank())continue;
            String entry="\n"+event.actor()+" ["+saved.state().round(event.roundId()).revision().unit().key()+"]: "+comment;
            if(text.length()<1500)text.append(entry,0,Math.min(entry.length(),1500-text.length()));
        }
        return text.toString();
    }
    /** Story is human input; there is no model draft or receipt before its approval. */
    private void verifyAvailableMaterials(Workflow.Run run) {
        runtime.requireWorkflow(run);
        if(run.contextPackageId()!=null)runtime.verifyContext(run);
        else require(run.current().isEmpty(),"context-missing");
        if(!run.current().isEmpty())runtime.verifyArtifacts(run);
    }

    /** A worker may claim only a READY run whose entire accepted prefix and story are approved. */
    @Transactional
    public void requireInputs(String scope,Workflow.Run run) {
        runtime.requireWorkflow(run);
        if(run.graphVersion()>=3) {
            require(run.status()==Workflow.Status.READY,"approval-run-conflict");
            verifyAvailableMaterials(run);
            requirePassed(scope,run);
        }
    }

    /** Only the pinned human analyst owner may edit requirements, never a service/model identity. */
    @Transactional(readOnly=true)
    public void requireRequirementsEditor(Access.Identity actor,Workflow.Run run) {
        runtime.requireWorkflow(run);actor.require("approve:analyst");
        require(run.graphVersion()>=3&&run.stage()==Workflow.Stage.DESIGN
            &&(run.status()==Workflow.Status.WAITING_HUMAN||run.status()==Workflow.Status.BLOCKED)
            &&!run.current().isEmpty()&&"requirements".equals(run.current().getFirst().stepId())
            &&run.attempts()<Workflow.MAX_ATTEMPTS,"requirements-edit-state");
        store.scope(actor.scope());Stored saved=store.state(actor.scope(),run.id());
        require(saved!=null,"approval-sync-required");
        Policy policy=store.policy(actor.scope(),saved.state().policyId());
        if(!actor.id().equals(policy.config().assignees().get("analyst"))
                ||!actor.id().equals(policy.config().assignees().get(policy.config().rules().get("REQUIREMENTS").owner())))
            throw new ApiError(HttpStatus.FORBIDDEN,"requirements-editor-forbidden");
    }

    /** Pending primary reviews are assigned by the pinned requirements owner, not by the browser. */
    @Transactional(readOnly=true)
    public List<Map<String,Object>> initialReviews(Access.Identity actor,int offset) {
        if(!actor.permissions().contains("approve:analyst"))return List.of();
        store.scope(actor.scope());List<Map<String,Object>> rows=new ArrayList<>();
        for(UUID id:store.initialReviewRuns(actor.scope(),actor.id(),runtime.workflowDigest(),offset)) {
            Workflow.Run run=runs.get(actor.scope(),id);
            if(!"REVIEW".equals(run.approvalPhase()))continue;
            Stored saved=store.state(actor.scope(),id);
            if(saved==null||saved.syncedRunVersion()!=run.version())continue;
            Policy pinned=store.policy(actor.scope(),saved.state().policyId());
            if(!actor.id().equals(pinned.config().assignees().get("analyst")))continue;
            rows.add(Map.of("runId",id,"storyId",run.storyId(),"attempt",run.current().getFirst().attempt()));
        }
        return List.copyOf(rows);
    }

    /** Обязательное условие G-DESIGN, QA_PASS, G-IMPLEMENT и G-RELEASE. */
    @Transactional
    public void requirePassed(String scope,Workflow.Run run) {
        if(run.graphVersion()==4&&!run.current().isEmpty())require(run.requirementsReviewed(),"requirements-review-required");
        store.scope(scope);Stored saved=store.state(scope,run.id());
        require(saved!=null&&saved.syncedRunVersion()==run.version(),"approval-sync-required");
        State state=saved.state();Policy policy=store.policy(scope,state.policyId());
        var revisions=artifacts.revisions(run,policy,state.securityImpact());
        require(state.activeKeys().size()==revisions.size(),"artifact-approvals-required");
        for(var revision:revisions) {
            UUID id=state.activeKeys().get(revision.unit().key());
            require(id!=null,"artifact-approvals-required");
            Round r=state.round(id);
            require("APPROVED".equals(r.status())&&r.policyId().equals(policy.id())&&r.revision().revisionSha256().equals(revision.revisionSha256())
                &&r.slots().stream().allMatch(s->"APPROVE".equals(s.status())&&directory(scope).getOrDefault(s.assignee(),Set.of()).contains(s.role())),"artifact-approvals-required");
            var ended=history.createHistoricProcessInstanceQuery().processInstanceId(r.processId()).finished().singleResult();
            require(ended!=null&&ended.getDeleteReason()==null,"approval-engine-completion-unconfirmed");
        }
    }
    /** Для интерфейса — актуальные раунды и исторические решения без изменения состояния. */
    @Transactional(readOnly=true)
    public Map<String,Object> view(String scope,UUID id,int offset) {
        Workflow.Run run=runs.get(scope,id);store.scope(scope);Stored stored=store.state(scope,id);
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("runVersion",run.version());out.put("runStatus",run.status().name());out.put("stored",stored);
        out.put("approvalPhase",run.approvalPhase());
        out.put("workflowCurrent",runtime.workflowDigest().equals(run.workflowSha256()));
        out.put("synchronized",stored!=null&&stored.syncedRunVersion()==run.version());
        out.put("pinnedPolicy",stored==null?null:store.policy(scope,stored.state().policyId()));
        out.put("events",store.events(scope,id,null,offset));
        out.put("activePolicyId",store.active(scope));out.put("directory",directory(scope));
        return out;
    }
    /** Персональный список только назначенных и актуальных задач плюс локальные уведомления. */
    @Transactional(readOnly=true)
    public Map<String,Object> inbox(Access.Identity actor,int offset,int eventOffset) {
        store.scope(actor.scope());List<Map<String,Object>> rows=new ArrayList<>();
        List<UUID> ids=store.inboxRuns(actor.scope(),actor.id(),offset,runtime.workflowDigest());
        for(UUID id:ids) {
            Stored saved=store.state(actor.scope(),id);if(saved==null)continue;
            State state=saved.state();
            for(Round r:state.rounds())if("PENDING".equals(r.status())&&state.activeKeys().containsValue(r.id()))
                for(Slot slot:r.slots())if("PENDING".equals(slot.status())&&actor.id().equals(slot.assignee())&&actor.permissions().contains("approve:"+slot.role()))
                    rows.add(Map.of("runId",id,"round",r,"slot",slot));
        }
        return Map.of("rows",rows,"hasNext",ids.size()==30,"notifications",store.events(actor.scope(),null,actor.id(),eventOffset));
    }
    /** Планировщик получает ограниченную выборку. */
    @Transactional(readOnly=true)
    public List<UUID> dueRuns(String scope,UUID after) {store.scope(scope);return store.dueRuns(scope,after,runtime.workflowDigest());}
    private static void require(boolean valid,String code) {if(!valid)throw new ApiError(HttpStatus.CONFLICT,code);}
}
