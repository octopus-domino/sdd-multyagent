package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.OrchestratorSettings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/bpmn/teams/{teamId}/runtime")
@ConditionalOnProperty(name="sdd.bpmn.runtime.enabled",havingValue="true")
public class BpmnRuntimeController {
    private final Access access;private final OrchestratorSettings settings;private final KaneoTeamDirectory teams;
    private final BpmnProcessRuntime runtime;private final ObjectMapper mapper;private final KaneoStoryProvider kaneo;
    public BpmnRuntimeController(Access access,OrchestratorSettings settings,KaneoTeamDirectory teams,BpmnProcessRuntime runtime,ObjectMapper mapper,KaneoStoryProvider kaneo){
        this.access=access;this.settings=settings;this.teams=teams;this.runtime=runtime;this.mapper=mapper;this.kaneo=kaneo;
    }
    private Access.Identity actor(HttpServletRequest request,String team,boolean write){
        var a=access.authenticate(request);a.require("read");
        if(!settings.scope().equals(a.scope()))throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        teams.require(a,team,write);return a;
    }
    @PostMapping("/integrations/{kind}")
    public Map<String,Object> integration(@PathVariable String teamId,@PathVariable String kind,HttpServletRequest request){
        var identity=actor(request,teamId,true);
        identity.require("projects:manage");
        var body=Input.read(request,mapper);
        Input.only(body,"projectId","version","runId","credential","expected","confirm");
        UUID project=body.has("projectId")?uuid(Input.text(body,"projectId",36)):null;
        UUID run=body.has("runId")?uuid(Input.text(body,"runId",36)):null;
        if(project!=null&&run!=null||body.has("version")!=(project!=null))throw ApiError.invalid("integration-target");
        int version=project==null?0:Input.integer(body,"version",0,1,Integer.MAX_VALUE);
        String credential=null,expected=null;
        if(body.has("credential")||body.has("expected")||body.has("confirm")){
            if(!body.path("confirm").isBoolean()||!body.path("confirm").booleanValue()||
                !Set.of("github","kaneo").contains(kind))throw ApiError.invalid("integration-confirm");
            credential=Input.text(body,"credential",1024);
            expected=Input.text(body,"expected",12);
        }
        return runtime.integration(identity,teamId,kind,project,version,run,credential,expected);
    }
    @GetMapping("/instances/{id}/product-graph")
    public Object graph(@PathVariable String teamId,@PathVariable UUID id,@RequestParam(defaultValue="-1") int at,HttpServletRequest request){
        return runtime.graph(actor(request,teamId,false),teamId,id,at,null);
    }
    @PostMapping("/instances/{id}/product-graph")
    public Object changeGraph(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,false);
        return runtime.graph(identity,teamId,id,-1,Input.read(request,mapper,540000));
    }
    @PostMapping("/instances/{id}/product-graph/diagram")
    public Object diagramPreview(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,false);
        identity.require("projects:manage");
        var body=Input.read(request,mapper,540000);
        Input.only(body,"project","head","mode","xml","direction","diagramId","title","share","refreshed","processKey");
        return DiagramSync.preview(runtime.graph(identity,teamId,id,-1,null),body);
    }
    @PostMapping("/instances/{id}/product-graph/generate")
    public Object generateModel(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,false);
        var body=Input.read(request,mapper,1024);
        Input.only(body,"version","head","baseline");
        int version=Input.integer(body,"version",-1,0,Integer.MAX_VALUE);
        if(version<0)throw ApiError.invalid("model-version");
        String head=Input.text(body,"head",64);
        var current=runtime.graph(identity,teamId,id,version,null);
        if(!body.has("baseline"))return DomainCompiler.from(current,head);
        int prior=Input.integer(body,"baseline",-1,0,Integer.MAX_VALUE);
        if(prior<0||prior>=version)throw ApiError.invalid("model-version");
        return SchemaEvolution.generate(runtime.graph(identity,teamId,id,prior,null),current,head);
    }
    @PostMapping("/instances/{id}/product-graph/evaluate")
    public Object evaluateModel(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,false);
        var body=Input.read(request,mapper,16384);
        Input.only(body,"version","head","key","input","language");
        int version=Input.integer(body,"version",-1,0,Integer.MAX_VALUE);
        if(version<0)throw ApiError.invalid("model-version");
        var frame=runtime.graph(identity,teamId,id,version,null);
        return ModelProgram.run(frame,Input.text(body,"head",64),Input.text(body,"key",96),
            body.path("input"),Input.text(body,"language",16));
    }
    @GetMapping("/practice")
    public Map<String,Object> practice(@PathVariable String teamId,@RequestParam(defaultValue="-1") int version,HttpServletRequest request){
        return runtime.practiceView(actor(request,teamId,false),teamId,version);
    }
    /** Pure preview. No runtime, work reservation, gateway, repository or sandbox access. */
    @PostMapping("/practice/compare")
    public EngineeringDecisions.Comparison comparePractice(@PathVariable String teamId,HttpServletRequest request){
        actor(request,teamId,false).require("roles:read");
        return EngineeringDecisions.compare(Input.read(request,mapper));
    }
    @PostMapping("/practice/simulate")
    public List<EngineeringDecisions.Choice> simulate(@PathVariable String teamId,HttpServletRequest request){
        actor(request,teamId,false).require("roles:read");
        return EngineeringDecisions.simulate(Input.read(request,mapper));
    }
    @PostMapping("/drafts/{id}/rehearse")
    public RouteRehearsal.Trace rehearseDraft(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,true);
        var body=Input.read(request,mapper);
        Input.only(body,"scenario","stage","rounds","versions");
        var versions=body.path("versions");
        if(!versions.isObject()||versions.isEmpty()||versions.size()>40)throw ApiError.invalid("bpmn-package-versions");
        Map<UUID,Integer> pins=new HashMap<>();
        versions.fields().forEachRemaining(e->{
            if(!e.getValue().isInt()||e.getValue().intValue()<0||pins.put(uuid(e.getKey()),e.getValue().intValue())!=null)
                throw ApiError.invalid("bpmn-package-versions");
        });
        return runtime.rehearseDraft(identity,teamId,id,pins,Input.text(body,"scenario",16),Input.text(body,"stage",48),
            Input.integer(body,"rounds",1,1,6));
    }
    @PostMapping("/instances/{id}/rehearse")
    public RouteRehearsal.Trace rehearse(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,false);
        var body=Input.read(request,mapper);
        Input.only(body,"scenario","stage","rounds","resume");
        return runtime.rehearse(identity,teamId,id,Input.text(body,"scenario",16),Input.text(body,"stage",48),
            Input.integer(body,"rounds",1,1,6),body.path("resume").asBoolean(false));
    }
    @PostMapping("/practice")
    public TeamPractice.Revision savePractice(@PathVariable String teamId,HttpServletRequest request){
        var identity=actor(request,teamId,true);
        var body=Input.read(request,mapper);
        Input.only(body,"expected","document");
        return runtime.savePractice(identity,teamId,Input.integer(body,"expected",-1,0,Integer.MAX_VALUE),body.path("document"));
    }
    @PostMapping("/instances/{id}/practice")
    public BpmnProcessRuntime.Detail updatePractice(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,true);
        var body=Input.read(request,mapper);
        Input.only(body,"previous","version","checkpoint","preserveDrafts");
        return runtime.updatePractice(identity,teamId,id,Input.integer(body,"previous",-1,0,Integer.MAX_VALUE),
            Input.integer(body,"version",-1,1,Integer.MAX_VALUE),Input.text(body,"checkpoint",64),
            body.path("preserveDrafts").isBoolean()&&body.path("preserveDrafts").booleanValue());
    }
    @GetMapping("/passports")
    public Map<String,Object> catalog(@PathVariable String teamId,HttpServletRequest request){
        return runtime.catalog(actor(request,teamId,true),teamId);
    }
    @GetMapping("/passports/{id}")
    public List<ProjectRegistry.Revision> revisions(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        return runtime.revisions(actor(request,teamId,true),teamId,id);
    }
    @PostMapping("/passports")
    public ProjectRegistry.Revision saveProject(@PathVariable String teamId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);
        Input.only(b,"id","expectedVersion","publicationId","settings","synthetic");
        int version=Input.integer(b,"expectedVersion",-1,0,10000);
        if(version<0||!b.path("settings").isObject())throw ApiError.invalid("passport-form-structure");
        if(!b.path("synthetic").isBoolean()||!b.path("synthetic").asBoolean())
            throw ApiError.invalid("passport-synthetic-required");
        return runtime.saveProject(a,teamId,uuid(Input.text(b,"id",36)),version,
            uuid(Input.text(b,"publicationId",36)),b.path("settings"));
    }
    @GetMapping("/projects") public List<KaneoStoryProvider.Project> projects(@PathVariable String teamId,HttpServletRequest request){
        actor(request,teamId,false);return kaneo.projects(teamId);
    }
    @GetMapping("/projects/{projectId}/stories") public KaneoStoryProvider.StoryPage stories(@PathVariable String teamId,@PathVariable String projectId,@RequestParam(defaultValue="1") int page,HttpServletRequest request){
        actor(request,teamId,false);Input.identifier(projectId);if(page<1||page>10000)throw ApiError.invalid("bpmn-page");
        return kaneo.stories(teamId,projectId,page);
    }
    @GetMapping("/instances/{id}/knowledge")
    public List<RunPassport.Knowledge> knowledge(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        return runtime.knowledge(actor(request,teamId,false),teamId,id);
    }
    @PostMapping("/instances/{id}/documents/{revision}/publish")
    public Map<String,String> publishDocument(@PathVariable String teamId,@PathVariable UUID id,
            @PathVariable UUID revision,HttpServletRequest request){
        var identity=actor(request,teamId,true);
        var body=Input.read(request,mapper);
        Input.only(body,"confirm");
        if(!body.path("confirm").isBoolean()||!body.path("confirm").booleanValue())throw ApiError.invalid("bpmn-document-confirm");
        return runtime.publishDocument(identity,teamId,id,revision);
    }
    @PostMapping("/instances/{id}/memory")
    public BpmnProcessRuntime.Detail memory(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,true);var body=Input.read(request,mapper);
        Input.only(body,"checkpoint","settings","confirm","switchTask");
        var config=body.path("settings");
        if(!body.path("confirm").isBoolean()||!body.path("confirm").booleanValue()||!config.isObject())
            throw ApiError.invalid("bpmn-memory-policy");
        var settings=new TreeMap<String,String>();
        config.fields().forEachRemaining(e->{
            if(!e.getValue().isTextual())throw ApiError.invalid("bpmn-memory-policy");
            settings.put(e.getKey(),e.getValue().textValue());
        });
        return runtime.enableMemory(identity,teamId,id,hash(Input.text(body,"checkpoint",64)),settings,
            body.has("switchTask")?Input.text(body,"switchTask",128):null);
    }
    @PostMapping("/instances/{id}/work/{taskId}/retry-validation")
    public BpmnProcessRuntime.Detail retryValidation(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,false);var b=Input.read(request,mapper);Input.only(b,"inputSha256","receiptId");
        return runtime.retryValidation(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),Input.identifier(Input.text(b,"receiptId",64)));
    }
    @PostMapping("/instances/{id}/work/{taskId}/restore-agent")
    public BpmnProcessRuntime.Detail restoreAgent(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"inputSha256","confirm","attempt");
        if(!b.path("confirm").isBoolean()||!b.path("confirm").booleanValue()||!b.path("attempt").isIntegralNumber()||
            !b.path("attempt").canConvertToInt()||b.path("attempt").intValue()<1)throw ApiError.invalid("bpmn-agent-retry-confirmation-required");
        return runtime.restoreAgent(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),b.path("attempt").intValue());
    }
    @PostMapping("/instances/{id}/work/{taskId}/rebuild-agent")
    public BpmnProcessRuntime.Detail rebuildAgent(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"inputSha256","confirm");
        if(!b.path("confirm").isBoolean()||!b.path("confirm").booleanValue())throw ApiError.invalid("bpmn-agent-retry-confirmation-required");
        return runtime.retryAgent(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),"",true);
    }
    @PostMapping("/instances/{id}/work/{taskId}/retry-agent")
    public BpmnProcessRuntime.Detail retryAgent(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"inputSha256","reason","confirm");
        if(!b.path("confirm").isBoolean()||!b.path("confirm").booleanValue())throw ApiError.invalid("bpmn-agent-retry-confirmation-required");
        return runtime.retryAgent(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),Input.text(b,"reason",1000));
    }
    @PostMapping("/instances/{id}/work/{taskId}/recover")
    public BpmnProcessRuntime.Detail recover(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);Input.only(Input.read(request,mapper));
        return runtime.recover(a,teamId,id,Input.identifier(taskId));
    }
    @GetMapping("/instances/{id}/work/{taskId}/attempts")
    public List<Map<String,Object>> attempts(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,
            @RequestParam(defaultValue="0") int offset,HttpServletRequest request){
        return runtime.attempts(actor(request,teamId,true),teamId,id,Input.identifier(taskId),offset);
    }
    @PostMapping("/instances/{id}/work/{taskId}/recover-service")
    public BpmnProcessRuntime.Detail recoverService(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);
        Input.only(b,"inputSha256","confirm","action","attempt");
        if(!b.path("confirm").isBoolean()||!b.path("confirm").booleanValue()||!b.path("attempt").isInt()||b.path("attempt").intValue()<1)
            throw ApiError.invalid("bpmn-service-confirmation-required");
        var mode=switch(Input.text(b,"action",16)){
            case "VALIDATE" -> BpmnProcessRuntime.Repair.VALIDATE;
            case "RESTORE" -> BpmnProcessRuntime.Repair.RESTORE;
            case "RESUME" -> BpmnProcessRuntime.Repair.RESUME;
            case "TEST" -> BpmnProcessRuntime.Repair.TEST;
            case "CARDS" -> BpmnProcessRuntime.Repair.CARDS;
            default -> throw ApiError.invalid("bpmn-service-recovery-operation");
        };
        return runtime.recoverService(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),false,mode,b.path("attempt").intValue());
    }
    @PostMapping("/instances/{id}/work/{taskId}/reconcile")
    public BpmnProcessRuntime.Detail reconcile(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"inputSha256","publishDocument");
        return runtime.reconcile(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),
            b.path("publishDocument").isBoolean()&&b.path("publishDocument").booleanValue());
    }
    @GetMapping("/drafts/{id}/check")
    public BpmnPackageAdmission.Check check(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        return runtime.check(actor(request,teamId,false),teamId,id);
    }
    @GetMapping("/publications/{publicationId}/sources")
    public List<ProcessDraftStore.Draft> sources(@PathVariable String teamId,@PathVariable UUID publicationId,HttpServletRequest request){
        return runtime.sources(actor(request,teamId,false),teamId,publicationId);
    }
    @PostMapping("/publications/{publicationId}/fork")
    public ProcessDraftStore.Draft fork(@PathVariable String teamId,@PathVariable UUID publicationId,HttpServletRequest request){
        var a=actor(request,teamId,true);var body=Input.read(request,mapper);Input.only(body,"id");
        return runtime.fork(a,teamId,publicationId,uuid(Input.text(body,"id",36)));
    }
    @GetMapping("/publications")
    public List<BpmnProcessRuntime.Publication> publications(@PathVariable String teamId,HttpServletRequest request){
        return runtime.publications(actor(request,teamId,false),teamId);
    }
    @PostMapping("/drafts/{id}/publish")
    public BpmnProcessRuntime.Publication publish(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"id","expectedVersion","expectedVersions");
        int expected=Input.integer(b,"expectedVersion",-1,0,1000);if(expected<0)throw ApiError.invalid("bpmn-draft-version");
        var versions=b.path("expectedVersions");
        if(!versions.isObject()||versions.isEmpty()||versions.size()>40)throw ApiError.invalid("bpmn-package-versions");
        Map<UUID,Integer> pins=new HashMap<>();
        versions.fields().forEachRemaining(e->{if(!e.getValue().isIntegralNumber()||!e.getValue().canConvertToInt()||e.getValue().intValue()<0||e.getValue().intValue()>1000)throw ApiError.invalid("bpmn-package-versions");pins.put(uuid(e.getKey()),e.getValue().intValue());});
        return runtime.publish(a,teamId,id,expected,uuid(Input.text(b,"id",36)),pins);
    }
    @GetMapping("/instances")
    public List<BpmnProcessRuntime.Instance> instances(@PathVariable String teamId,HttpServletRequest request){
        return runtime.instances(actor(request,teamId,false),teamId);
    }
    @PostMapping("/instances")
    public BpmnProcessRuntime.Detail start(@PathVariable String teamId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"id","publicationId","storyId","projectId","version");
        if(b.has("projectId")||b.has("version"))return runtime.start(a,teamId,uuid(Input.text(b,"publicationId",36)),
            uuid(Input.text(b,"id",36)),Input.id(b,"storyId"),uuid(Input.text(b,"projectId",36)),Input.integer(b,"version",-1,1,10000));
        return runtime.start(a,teamId,uuid(Input.text(b,"publicationId",36)),uuid(Input.text(b,"id",36)),Input.id(b,"storyId"));
    }
    @GetMapping("/instances/{id}")
    public BpmnProcessRuntime.Detail detail(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        return runtime.detail(actor(request,teamId,false),teamId,id);
    }
    @GetMapping("/instances/{id}/revisions/{revision}/{sha}")
    public Map<String,String> material(@PathVariable String teamId,@PathVariable UUID id,@PathVariable UUID revision,
            @PathVariable String sha,HttpServletRequest request){
        return Map.of("content",runtime.revision(actor(request,teamId,false),teamId,id,revision,hash(sha)));
    }
    @GetMapping("/instances/{id}/stage-snapshot")
    public JsonNode stageSnapshot(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var identity=actor(request,teamId,false);
        var view=(com.fasterxml.jackson.databind.node.ObjectNode)compactSnapshot(runtime.detail(identity,teamId,id));
        view.set("observations",mapper.valueToTree(runtime.observations(identity,teamId,id)));
        return view;
    }
    @GetMapping("/instances/{id}/snapshot")
    public JsonNode snapshot(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        return compactSnapshot(runtime.detail(actor(request,teamId,false),teamId,id));
    }
    private JsonNode compactSnapshot(BpmnProcessRuntime.Detail detail){
        var pins=new HashMap<String,UUID>();
        for(var item:detail.artifacts())pins.put(item.revision().sha256(),item.revision().id());
        JsonNode view=mapper.valueToTree(detail);
        var seen=new IdentityHashMap<String,String>();
        for(var task:view.path("work"))for(String field:List.of("inputs","result")){
            var values=(com.fasterxml.jackson.databind.node.ObjectNode)task.path(field);
            for(String key:List.of("artifact","artifactRevision","resultRef","previousRevision","decomposition","inputs","revision","changes","tests")){
                String text=values.path(key).textValue();
                if(text==null||!text.startsWith("{"))continue;
                String sha=seen.computeIfAbsent(text,org.sdd.orchestrator.Workflow::hash);
                if(pins.containsKey(sha))values.putObject(key).put("revisionRef",pins.get(sha).toString()).put("sha256",sha);
            }
        }
        return view;
    }
    /** Read-only preview from the exact stored work material, including unapproved drafts. */
    @GetMapping("/instances/{id}/work/{taskId}/openspec")
    public Map<String,Object> openSpecPreview(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var detail=runtime.detail(actor(request,teamId,false),teamId,id);
        if(!detail.publication().profile().startsWith("PRODUCT_"))throw ApiError.invalid("bpmn-openspec-invalid");
        var work=detail.work().stream().filter(w->Input.identifier(taskId).equals(w.taskId())).findFirst()
            .orElseThrow(()->new ApiError(HttpStatus.NOT_FOUND,"bpmn-runtime-not-found"));
        if(detail.route().steps().stream().noneMatch(s->s.id().equals(work.activityId())&&"requirements".equals(s.artifactType())))
            throw ApiError.invalid("bpmn-openspec-invalid");
        Object material=work.result().get("artifact");
        if(!(material instanceof String))material=work.inputs().get("artifact");
        if(!(material instanceof String raw))throw ApiError.invalid("bpmn-openspec-invalid");
        return Map.of("markdown",new BpmnOpenSpec(mapper,detail.project()==null?"calculator":detail.project().snapshot().settings().service()).specification(raw),"sha256",org.sdd.orchestrator.Workflow.hash(raw),
            "state","PREVIEW_ONLY","changeId",BpmnOpenSpec.changeId(id));
    }
    @PostMapping("/instances/{id}/work/{taskId}/dispatch")
    public BpmnProcessRuntime.Detail dispatch(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"inputSha256");
        return runtime.dispatch(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)));
    }
    @PostMapping("/instances/{id}/work/{taskId}/replan")
    public BpmnProcessRuntime.Detail replan(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"inputSha256");
        return runtime.replan(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)));
    }
    @PostMapping("/instances/{id}/work/{taskId}/handoff")
    public BpmnProcessRuntime.Detail handoff(@PathVariable String teamId,@PathVariable UUID id,
                                              @PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,false);
        var body=Input.read(request,mapper);
        Input.only(body,"inputSha256");
        return runtime.takeOver(a,teamId,id,Input.identifier(taskId),hash(Input.text(body,"inputSha256",64)));
    }

    @PostMapping("/instances/{id}/work/{taskId}/handoff/return")
    public BpmnProcessRuntime.Detail acceptReturn(@PathVariable String teamId,@PathVariable UUID id,
                                                 @PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,false);
        var body=Input.read(request,mapper,64<<20);
        Input.only(body,"inputSha256","artifact","base","head","issued","signature","feedback","externalRef","externalIssued","externalSignature");
        if(body.has("externalIssued")&&(!body.path("externalIssued").isIntegralNumber()||
                !body.path("externalIssued").canConvertToLong()))throw ApiError.invalid("external-approval-required");
        if(!body.path("issued").isIntegralNumber()||!body.path("issued").canConvertToLong())
            throw ApiError.invalid("handoff-invalid-proof");
        var proof=new BpmnProcessRuntime.SignedReturn(Input.text(body,"base",64),Input.text(body,"head",64),
            body.path("issued").longValue(),Input.text(body,"signature",128),
            optional(body,"externalRef",120),body.path("externalIssued").longValue(),optional(body,"externalSignature",128));
        return runtime.human(a,teamId,id,Input.identifier(taskId),hash(Input.text(body,"inputSha256",64)),
            optional(body,"artifact",BpmnProductRuntimeSupport.ARTIFACT_LIMIT),"APPROVE",
            optional(body,"feedback",24000),proof);
    }

    @PostMapping("/instances/{id}/work/{taskId}/complete")
    public BpmnProcessRuntime.Detail complete(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,false);var b=Input.read(request,mapper,64<<20);Input.only(b,"inputSha256","artifact","decision","feedback");
        return runtime.human(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),optional(b,"artifact",BpmnProductRuntimeSupport.ARTIFACT_LIMIT),optional(b,"decision",32),optional(b,"feedback",24000));
    }
    @GetMapping("/instances/{id}/work/{taskId}/consultations")
    public List<BpmnProcessRuntime.Consultation> consultations(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,
            @RequestParam String inputSha256,HttpServletRequest request){
        return runtime.consultations(actor(request,teamId,false),teamId,id,Input.identifier(taskId),hash(inputSha256));
    }
    @PostMapping("/instances/{id}/work/{taskId}/consultations")
    public BpmnProcessRuntime.Consultation consult(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,false);var b=Input.read(request,mapper);Input.only(b,"id","inputSha256","question","targetRole","teamDiscussion");
        if(b.has("teamDiscussion")&&!b.path("teamDiscussion").isBoolean())throw ApiError.invalid("bpmn-consultation-mode");
        return runtime.consult(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),
            uuid(Input.text(b,"id",36)),Input.text(b,"question",6000),optional(b,"targetRole",32),b.path("teamDiscussion").asBoolean(false));
    }
    @PostMapping("/instances/{id}/work/{taskId}/consultations/apply")
    public BpmnProcessRuntime.Detail applyDiscussion(@PathVariable String teamId,@PathVariable UUID id,@PathVariable String taskId,HttpServletRequest request){
        var a=actor(request,teamId,false);var b=Input.read(request,mapper);Input.only(b,"inputSha256","ownerAnswerId");
        return runtime.applyDiscussion(a,teamId,id,Input.identifier(taskId),hash(Input.text(b,"inputSha256",64)),uuid(Input.text(b,"ownerAnswerId",36)));
    }
    @PostMapping("/instances/{id}/migration/prepare")
    public BpmnProcessRuntime.MigrationPreview prepareMigration(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var a=actor(request,teamId,true);Input.only(Input.read(request,mapper));
        return runtime.prepareMigration(a,teamId,id);
    }
    @PostMapping("/instances/{id}/migration/execute")
    public BpmnProcessRuntime.Detail migrate(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var a=actor(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"targetPublicationId","previewToken","reason","confirm");
        if(!b.path("confirm").isBoolean()||!b.path("confirm").booleanValue())throw ApiError.invalid("bpmn-migration-confirmation-required");
        return runtime.migrate(a,teamId,id,uuid(Input.text(b,"targetPublicationId",36)),hash(Input.text(b,"previewToken",64)),Input.text(b,"reason",1000));
    }
    @PostMapping("/instances/{id}/cancel")
    public BpmnProcessRuntime.Detail cancel(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var a=actor(request,teamId,true);Input.only(Input.read(request,mapper));return runtime.cancel(a,teamId,id);
    }
    private static String optional(com.fasterxml.jackson.databind.JsonNode body,String field,int limit){
        var value=body.get(field);if(value==null)return "";
        if(!value.isTextual()||value.asText().length()>limit)throw ApiError.invalid("invalid-"+field);
        return value.asText();
    }
    private static String hash(String value){if(!value.matches("[a-f0-9]{64}"))throw ApiError.invalid("bpmn-input-hash");return value;}
    private static UUID uuid(String value){try{return UUID.fromString(value);}catch(IllegalArgumentException ex){throw ApiError.invalid("bpmn-runtime-id");}}
}
