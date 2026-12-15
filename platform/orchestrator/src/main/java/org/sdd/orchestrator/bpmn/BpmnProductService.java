package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import static org.sdd.orchestrator.bpmn.ProductData.*;

/** Real product provider registry. Feature remains OFF until local admission. No route decisions outside Flowable. */
@Component
@ConditionalOnProperty(name="sdd.bpmn.product.enabled",havingValue="true")
public final class BpmnProductService {
    public static final String PROFILE="PRODUCT_SYNTHETIC_V2";
    public record Config(String scope,String teamId,String projectId,String service,String query,String modelRevision,String modelSha256,
                         String sandboxImageId,KaneoTaskExecutor.Config kaneo,BpmnGitHubExecutor.Config github,Map<String,String> humans,
                         String admissionPolicySha256,boolean automaticDispatch,Map<String,ModelPin> modelPins){}
    public record ModelPin(String profile,String revision,String sha256){
        public ModelPin{
            Input.identifier(profile);
            if(revision==null||!revision.matches("[A-Za-z0-9._-]{1,128}")||sha256==null||!sha256.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid model pin");
        }
    }
    public record Context(UUID run,UUID operation,String team,String story,String creator,Node node,Map<String,Object> input,List<Work> history,String legacyReviewTaskId){
        public Context(UUID run,UUID operation,String team,String story,String creator,Node node,Map<String,Object> input,List<Work> history){
            this(run,operation,team,story,creator,node,input,history,"");
        }
    }
    public record Result(Map<String,Object> outputs,Map<String,Object> evidence,boolean waiting){
        public Result{outputs=Map.copyOf(outputs);evidence=Map.copyOf(evidence);}
    }
    private final Config config;private final ObjectMapper mapper;private final BpmnAgentExecutor agents;
    private RunPassport.Account runAccount;
    private EffectJournal effects=EffectJournal.NONE;
    private final BpmnArtifactVerifier verifier;private final KaneoTaskExecutor tracker;
    private final BpmnGitHubExecutor git;private final BpmnSandboxExecutor sandbox;private final KaneoStoryProvider story;
    private final BpmnProductEvidence evidence;private final String admissionDigest;
    private final Set<String> admittedProfiles;
    private final Map<String,ModelPin> priorBrowserPins;
    private final Map<String,ModelPin> modelPins;
    private final RoleRegistry roleRegistry;
    private final Map<String,String> projectMemory;
    private final RunPassport.Activation activation;
    private final OrchestratorSettings settings;
    private final LocalJsonClient client;
    private final String gitToken,kaneoToken,buildPom;
    private final IntegrationChecks integrations;
    IntegrationChecks integrations(){return integrations;}
    @org.springframework.beans.factory.annotation.Autowired
    public BpmnProductService(OrchestratorSettings settings,Access.Settings access,LocalJsonClient client,ObjectMapper mapper,KaneoStoryProvider story,
        @Value("${sdd.bpmn.product.config:}") String raw,@Value("${sdd.bpmn.product.kaneo-write-token:}") String kaneoToken,
        @Value("${sdd.bpmn.product.github-token:}") String gitToken,@Value("${sdd.bpmn.product.sandbox-token:}") String sandboxToken){
        this.mapper=mapper;this.story=story;
        this.client=client;this.settings=settings;this.gitToken=gitToken;this.kaneoToken=kaneoToken;
        integrations=new IntegrationChecks(settings,client,mapper,gitToken,kaneoToken);
        try{
            var submitted=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(raw);
            var priorImage=submitted.remove("browserUpgradeFrom");
            var snapshotImage=submitted.remove("snapshotUpgradeFrom");
            var snapshotModel=submitted.remove("snapshotModel");
            config=mapper.treeToValue(submitted,Config.class);
            if(!"demo".equals(config.scope())||!settings.scope().equals(config.scope())||!"calculator".equals(config.service())||
                !config.teamId().equals(config.kaneo().teamId())||!config.projectId().equals(config.kaneo().projectId())||
                "octopus-domino/sdd-multyagent".equalsIgnoreCase(config.github().repository())||
                !settings.validationPolicySha256().equals(config.admissionPolicySha256())||config.query().isBlank())throw new IllegalArgumentException();
            Map<String,Access.Client> identities=new HashMap<>();for(var a:access.clients())identities.put(a.id(),a);
            Set<String> distinct=new HashSet<>();
            for(var e:config.humans().entrySet()){
                var identity=identities.get(e.getValue());
                if(identity==null||!identity.scope().equals(config.scope())||!identity.permissions().contains("approve:"+e.getKey())||!distinct.add(identity.id()))
                    throw new IllegalArgumentException();
            }
            if(!config.humans().keySet().containsAll(Set.of("product","analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security")))throw new IllegalArgumentException();
            var roles=new RoleRegistry(settings);
            roleRegistry=roles;activation=null;projectMemory=Map.of();
            Map<String,ModelPin> pins=new TreeMap<>();
            for(var row:roles.list()){
                String role=row.get("role"),profile=row.get("profile");
                ModelPin pin=config.modelPins()==null||config.modelPins().isEmpty()
                    ?new ModelPin(profile,config.modelRevision(),config.modelSha256()):config.modelPins().get(role);
                if(pin==null||!profile.equals(pin.profile()))throw new IllegalArgumentException("Model profile not pinned");
                pins.put(role,pin);
            }
            if(config.modelPins()!=null&&!config.modelPins().isEmpty()&&!pins.keySet().equals(config.modelPins().keySet()))
                throw new IllegalArgumentException("Unexpected model pin");
            modelPins=Collections.unmodifiableMap(pins);
            String pom;
            try(var in=getClass().getResourceAsStream("/bpmn-product/pom.xml")){
                if(in==null)throw new IllegalArgumentException();pom=new String(in.readNBytes(12001),StandardCharsets.UTF_8);
            }
            buildPom=pom;
            var canonical=mapper.copy().enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
            com.fasterxml.jackson.databind.node.ObjectNode manifest=canonical.valueToTree(config);
            var reviewers=((com.fasterxml.jackson.databind.node.ObjectNode)manifest.get("github")).putArray("reviewers");
            config.github().reviewers().stream().sorted().forEach(reviewers::add);
            manifest.set("modelPins",canonical.valueToTree(modelPins));
            manifest.set("roleContracts",canonical.valueToTree(roles.list()));
            manifest.put("teamContractSha256",Workflow.hash(roles.teamContract()));
            manifest.put("artifactControlsSha256",BpmnArtifactPolicy.current().digest());
            manifest.put("buildPolicySha256",Workflow.hash(pom));
            manifest.put("knowledgeEndpoint",settings.knowledgeEndpoint()).put("gatewayEndpoint",settings.gatewayEndpoint())
                .put("toolEndpoint",settings.toolEndpoint()).put("searchMode",settings.searchMode())
                .put("maxOutputTokens",settings.maxOutputTokens()).put("timeoutSeconds",settings.timeoutSeconds());
            var contracts=manifest.putObject("artifactInstructions");
            BpmnProductOperations.artifactTypes().stream().sorted().forEach(t->contracts.put(t,Workflow.hash(ArtifactValidation.instructionForType(t))));
            manifest.put("frontendContractSha256",RoleRegistry.passports().get("frontend").sha256());
            admissionDigest=Workflow.hash(canonical.writeValueAsString(manifest));
            String oldImage=priorImage==null?null:priorImage.asText();
            var priorPins=new HashMap<>(browserPinTransitions(canonical,manifest,oldImage));
            priorPins.putAll(ProductAdmission.memoryTransitions(canonical,manifest,oldImage));
            if(snapshotImage!=null){
                String image=snapshotImage.asText();
                if(!SNAPSHOT_POLICY.equals(config.admissionPolicySha256())||!image.matches("sha256:[a-f0-9]{64}")||image.equals(config.sandboxImageId()))
                    throw new IllegalArgumentException("Snapshot upgrade mismatch");
                var pin=pins.values().iterator().next();
                if(!"reasoning".equals(pin.profile())||!"codex-cli-0.170.0-pilot1".equals(pin.revision())||
                   !pins.values().stream().allMatch(pin::equals))throw new IllegalArgumentException("Mixed model upgrade");
                for(String previous:previousTransports(pin.sha256(),snapshotModel==null?"":snapshotModel.asText())){
                    var prior=manifest.deepCopy().put("sandboxImageId",image).put("admissionPolicySha256",OBJECT_POLICY);
                    prior.path("modelPins").forEach(item->((com.fasterxml.jackson.databind.node.ObjectNode)item).put("sha256",previous));
                    var old=new ModelPin(pin.profile(),pin.revision(),previous);
                    for(String profile:admittedProfiles(canonical,prior,oldImage))priorPins.put(profile,old);
                    priorPins.putAll(ProductAdmission.memoryTransitions(canonical,prior,oldImage));
                }
            }
            priorBrowserPins=Map.copyOf(priorPins);
            var allowed=new TreeSet<>(admittedProfiles(canonical,manifest,oldImage));
            allowed.addAll(priorBrowserPins.keySet());
            admittedProfiles=Set.copyOf(allowed);
            agents=new BpmnAgentExecutor(settings,roles,client,mapper);
            verifier=new BpmnArtifactVerifier(settings,client,mapper);
            tracker=new KaneoTaskExecutor(client,mapper,config.kaneo(),kaneoToken);
            git=new BpmnGitHubExecutor(config.github(),gitToken,mapper,pom);
            sandbox=new BpmnSandboxExecutor(settings,client,mapper,sandboxToken,config.sandboxImageId());
            evidence=new BpmnProductEvidence(mapper);
        }catch(Exception invalid){throw new IllegalStateException("Product admission configuration invalid");}
    }
    Config defaults(){return config;}
    Map<String,ModelPin> pins(){return modelPins;}
    int maxTokens(){return settings.maxOutputTokens();}
    BpmnGitHubExecutor.Config resolveRepository(String repository,String branch,Set<String> reviewers){
        var base=config.github();
        if(repository.equalsIgnoreCase(base.repository())&&branch.equals(base.baseBranch())&&reviewers.equals(base.reviewers()))
            return base;
        var probe=new BpmnGitHubExecutor.Config(repository,1,branch,"0".repeat(40),reviewers,BpmnGitHubExecutor.Acceptance.REVIEW);
        return new BpmnGitHubExecutor(probe,integrations.github(repository),mapper,buildPom).resolveBase();
    }
    void verifyTarget(){
        tracker.verifyBoard(team());
        git.verifyAdmission();
    }
    /** Each operation gets an isolated view. Never mutate the shared product bean. */
    BpmnProductService forProject(ProjectRegistry.Settings project){
        return new BpmnProductService(this,project,null,null);
    }
    /** Rebind only the exact old transport for this admitted snapshot. Never edit its stored receipt. */
    ProjectRegistry.Settings runSettings(ProjectRegistry.Snapshot snapshot){
        var p=snapshot.settings();
        var prior=priorBrowserPins.get(snapshot.profile());
        if(prior==null)return p;
        if(!p.models().keySet().equals(modelPins.keySet())||!p.models().values().stream().allMatch(prior::equals))
            throw ApiError.invalid("project-model-changed");
        return new ProjectRegistry.Settings(p.name(),p.service(),p.query(),p.publicationId(),p.kaneo(),
            p.github(),modelPins,p.focus(),p.practice(),p.memory());
    }
    // A run probe must check the same admitted adapter as execution. Keep other checks independent.
    ProjectRegistry.Settings integrationSettings(String kind,ProjectRegistry.Snapshot snapshot){
        return "models".equals(kind)?runSettings(snapshot):snapshot.settings();
    }
    BpmnProductService forRun(ProjectRegistry.Settings p,RunPassport.Activation memory,java.util.function.Consumer<RunPassport.Meter> meter){
        return new BpmnProductService(this,p,memory,meter);
    }
    List<RunPassport.Knowledge> knowledge(UUID context,String storyId){
        return RunPassport.documents(agents.read(context,storyId).items());
    }
    Map<String,RunPassport.Contract> contracts(ProjectRegistry.Settings project){
        var result=new TreeMap<String,RunPassport.Contract>();
        var practice=project.effective().practice();
        practice.roles().forEach((key,role)->{
            var passport=RoleRegistry.passports().get(key);
            result.put(key,new RunPassport.Contract(passport.version(),passport.sha256(),role.mission(),role.outputs()));
        });
        return result;
    }
    private BpmnProductService(BpmnProductService base,ProjectRegistry.Settings p,RunPassport.Activation memory,
                               java.util.function.Consumer<RunPassport.Meter> meter){
        activation=memory;projectMemory=p.memory();
        if(meter instanceof RunPassport.Account account){effects=account.effects();runAccount=account;}
        mapper=base.mapper;story=base.story;client=base.client;settings=base.settings;
        integrations=base.integrations;
        gitToken=integrations.github(p.github().repository());
        kaneoToken=integrations.kaneo(p.kaneo().projectId());
        buildPom=base.buildPom;
        admissionDigest=base.admissionDigest;admittedProfiles=base.admittedProfiles;priorBrowserPins=base.priorBrowserPins;verifier=base.verifier;sandbox=base.sandbox;evidence=base.evidence;
        var root=base.config;
        if(!base.team().equals(p.kaneo().teamId()))throw ApiError.invalid("bpmn-team-forbidden");
        modelPins=p.models();
        if(!base.modelPins.keySet().equals(modelPins.keySet())||!base.modelPins.values().containsAll(modelPins.values()))
            throw ApiError.invalid("project-model-changed");
        Map<String,String> profiles=new TreeMap<>();
        modelPins.forEach((role,pin)->profiles.put(role,pin.profile()));
        roleRegistry=base.roleRegistry.specialize(profiles);
        config=new Config(root.scope(),root.teamId(),p.kaneo().projectId(),p.service(),p.query(),null,null,
            root.sandboxImageId(),p.kaneo(),p.github(),root.humans(),root.admissionPolicySha256(),root.automaticDispatch(),modelPins);
        agents=new BpmnAgentExecutor(settings,roleRegistry,client,mapper,meter,p);
        tracker=new KaneoTaskExecutor(client,mapper,config.kaneo(),kaneoToken);
        git=new BpmnGitHubExecutor(config.github(),gitToken,mapper,buildPom.replace("<artifactId>calculator</artifactId>","<artifactId>"+p.service()+"</artifactId>"));
    }
    /** Readback of the exact immutable role instructions used by the current product executor. */
    public Map<String,Object> rolePassports(){
        List<Map<String,Object>> rows=new ArrayList<>();
        for(String key:new TreeSet<>(RoleRegistry.passports().keySet())){
            var passport=RoleRegistry.passports().get(key);
            String executor="frontend".equals(key)?"developer":key;
            var pin=modelPins.get(executor);
            rows.add(Map.of("role",key,"version",passport.version(),"mission",passport.mission(),
                "contract",passport.contract(),"contractSha256",passport.sha256(),
                "profile",pin.profile(),"modelRevision",pin.revision(),"modelSha256",pin.sha256(),
                "reviewer",config.humans().get(executor),"outputs",PracticeCatalog.ROLES.get(key).outputs()));
        }
        return Map.of("teamId",config.teamId(),"executionProfile",profile(),"roles",List.copyOf(rows),
            "teamContract",roleRegistry.teamContract(),"teamContractSha256",Workflow.hash(roleRegistry.teamContract()));
    }
    public String team(){return config.teamId();}
    private BuildModules.Unit readModule(BuildModules.Module module){
        if(runAccount==null)throw ApiError.invalid("bpmn-module-project");
        var parts=module.source().split(":");
        var project=runAccount.module(UUID.fromString(parts[0]),Integer.parseInt(parts[1]));
        if(!team().equals(project.kaneo().teamId())||project.github().repository().equalsIgnoreCase(config.github().repository()))
            throw ApiError.invalid("bpmn-module-project");
        var repo=new BpmnGitHubExecutor(project.github(),integrations.github(project.github().repository()),mapper,
            buildPom.replace("<artifactId>calculator</artifactId>","<artifactId>"+project.service()+"</artifactId>"));
        repo.verifyRepository();
        return new BuildModules.Unit(parts[2],repo.readFiles(parts[2]));
    }
    private String resource(){
        return (activation==null?projectMemory:activation.policy()).getOrDefault("sandboxResource","standard");
    }
    public String scope(){return config.scope();}
    public boolean automaticDispatch(){return config.automaticDispatch();}
    public String profile(){return PROFILE+":"+admissionDigest;}
    public Map<String,String> assignments(){return Map.copyOf(config.humans());}
    static String legacyBrowserProfile(ObjectMapper canonical,com.fasterxml.jackson.databind.node.ObjectNode current,String image)
            throws java.io.IOException{
        return ProductAdmission.legacyBrowserProfile(canonical,current,image);
    }
    static Set<String> previousTransports(String current,String model)throws java.io.IOException{
        return ProductAdmission.previousTransports(current,model);
    }
    static boolean acceptsPredecessor(String active,String recorded){
        return ProductAdmission.acceptsPredecessor(active,recorded);
    }
    static Set<String> admittedProfiles(ObjectMapper canonical,com.fasterxml.jackson.databind.node.ObjectNode current,String image)
            throws java.io.IOException{
        return ProductAdmission.admittedProfiles(canonical,current,image);
    }
    static Map<String,ModelPin> browserPinTransitions(ObjectMapper canonical,
            com.fasterxml.jackson.databind.node.ObjectNode current,String image) throws java.io.IOException{
        return ProductAdmission.browserPinTransitions(canonical,current,image);
    }
    static final String SNAPSHOT_POLICY=ProductAdmission.SNAPSHOT_POLICY;
    static final String OBJECT_POLICY=ProductAdmission.OBJECT_POLICY;
    String dispatchProfiles(){return String.join(",",admittedProfiles);}
    public boolean matches(String team,String profile){
        return config.teamId().equals(team)&&profile!=null&&admittedProfiles.contains(profile);
    }
    public Map<String,Object> startVariables(String team,String storyId){
        if(!config.teamId().equals(team))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-team-forbidden");
        tracker.verifyProject(team,storyId);git.verifyAdmission();
        return Map.of(DraftProcessCompiler.variable("storyId"),storyId,DraftProcessCompiler.variable("team"),team,
            DraftProcessCompiler.variable("query"),config.query(),DraftProcessCompiler.variable("baseSha"),config.github().baseSha(),
            DraftProcessCompiler.variable("reqTitle"),"Подготовить ТЗ",DraftProcessCompiler.variable("planTitle"),"Декомпозиция согласованного ТЗ");
    }
    private ProductHistory records(){
        return new ProductHistory(mapper,evidence,modelPins);
    }
    /** The collective provider is artifact-independent; it uses the real task and pinned context of the current cycle. */
    public BpmnAgentExecutor.Candidate consult(Context x,Access.Identity actor,String question,List<Map<String,Object>> conversation,String recipient,boolean teamDiscussion){
        Node n=x.node();String role=n.role(),type=n.settings().get("artifactType");
        String rawPolicy=BpmnCollectiveReview.policyOf(n);
        if(n.kind()!=Kind.HUMAN||!Set.of("human.review","human.decide").contains(n.operationKey())||
            !actor.id().equals(config.humans().get(role))||
            (rawPolicy.isBlank()?!"requirements".equals(type)||!Set.of("analyst","architect","qa").contains(role):!BpmnProductOperations.artifactType(type)))
            throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        actor.require("approve:"+role);
        String material=value(x.input(),"artifact");evidence.currentIndex(x.history(),type,material);
        var ctx=rawPolicy.isBlank()?records().reviewContext(x.history()):records().collectiveContext(x.history(),type,material);
        recipient=BpmnTeamDiscussion.recipient(n,recipient,teamDiscussion);
        var pin=modelPins.get(recipient);
        if(pin==null)throw blocked();
        var contextRows=new ArrayList<Map<String,Object>>();
        if(!rawPolicy.isBlank()){
            var p=BpmnCollectiveReview.policy(rawPolicy);
            contextRows.addAll(HumanDecisionLedger.messages(x.history(),type,null));
            // Consultation can follow a failed validation at the owner; never manufacture a final review.
            var reviews=BpmnCollectiveReview.currentReviews(mapper,evidence,x.history(),type,material,p);
            for(Work w:reviews)contextRows.add(Map.of("kind","EXACT_REVISION_OPINION","role",evidence.meta(w).path("role").asText(),
                "taskId",w.taskId(),"opinion",w.result().get("opinion")));
            contextRows.addAll(conversation);
            contextRows.add(Map.of("kind","CONSULTATION_ROLE","recipient",recipient,"owner",p.owner(),"teamDiscussion",teamDiscussion));
            return agents.collectiveOpinion(recipient,type,x.story(),config.service(),ctx.contextId(),material,ctx.story(),pin.revision(),pin.sha256(),
                records().dependencyContent(x.history(),type),records().factualEvidence(x.history(),type),contextRows,question,SharedStoryContext.snapshot(mapper,evidence,x.history(),ctx.contextId(),type,activation),List.of());
        }
        var opinions=BpmnPeerReview.latest(mapper,evidence,x.history(),material);
        for(var e:opinions.entrySet())if(teamDiscussion||"analyst".equals(recipient)||recipient.equals(e.getKey()))
            contextRows.add(Map.of("kind","EXACT_REVISION_OPINION","role",e.getKey(),"opinion",e.getValue().result().get("opinion")));
        contextRows.addAll(conversation);
        if(teamDiscussion)contextRows.add(Map.of("kind","TEAM_DISCUSSION","recipient",recipient));
        return agents.advise(recipient,x.story(),config.service(),ctx.contextId(),material,ctx.story(),pin.revision(),pin.sha256(),question,contextRows,SharedStoryContext.snapshot(mapper,evidence,x.history(),ctx.contextId(),"requirements",activation));
    }
    BpmnArtifactVerifier.Evidence retryValidation(Context x,String previous,List<BpmnArtifactVerifier.Evidence> retries){
        String material=value(x.input(),"artifact"),type=evidence.artifactType(material);
        if(!type.equals(x.node().settings().get("artifactType")))throw blocked();
        var history=x.history();
        int source=evidence.currentIndex(history,type,material);
        var validation=history.subList(source+1,history.size()).stream().filter(w->"COMPLETE".equals(w.state())&&
            "artifact.validate".equals(w.operation())&&type.equals(evidence.type(w))&&material.equals(w.inputs().get("artifact")))
            .reduce((a,b)->b).orElseThrow(ProductData::blocked);
        if(!"ERROR".equals(validation.result().get("verdict")))throw blocked();
        var receipt=retries.isEmpty()?evidence.meta(validation).path("receipt"):mapper.valueToTree(retries.get(retries.size()-1));
        if(!"ERROR".equals(receipt.path("status").asText())||!previous.equals(receipt.path("receiptId").asText())||
            !Workflow.hash(material).equals(receipt.path("artifactSha256").asText()))throw blocked();
        var deps=evidence.dependencies(history,type);
        if(!mapper.valueToTree(evidence.hashes(deps)).equals(evidence.meta(validation).path("dependencies"))||
            !evidence.revisions(deps).equals(evidence.revisions(evidence.dependencies(history.subList(0,history.indexOf(validation)),type))))throw blocked();
        var operation=BpmnProductRuntimeSupport.operationId(x.run(),"retry-validation|"+x.operation()+"|"+previous);
        return verifier.verify(operation,x.run(),Workflow.hash(operation+"|"+Workflow.hash(material)+"|"+records().encode(evidence.revisions(deps))),
            x.story(),config.service(),type,VerifiedDependencies.read(mapper,x.run(),settings.validationPolicySha256(),type,deps,history).documents(),material);
    }
    TechnicalRepair.Plan technicalPlan(List<Work> history,String type,String raw){
        try{
            int current=evidence.currentIndex(history,type,raw);
            Work source=history.get(current);
            if(!Set.of("agent.execute","agent.rework","collective.integrate","agent.integrate").contains(source.operation())
                ||evidence.meta(source).path("humanEditApplied").asBoolean())return null;
            // Do not reopen an existing human decision, or repeat a repair in this stage.
            for(var item:history)if("agent.rework".equals(item.operation())&&"COMPLETE".equals(item.state())&&
                type.equals(evidence.type(item))&&evidence.meta(item).has("technicalRepair"))return null;
            for(int i=history.size()-1;i>current;i--){
                Work w=history.get(i);
                if(!"COMPLETE".equals(w.state()))continue;
                if(!"artifact.validate".equals(w.operation())||!"FAIL".equals(w.result().get("verdict"))||
                   !raw.equals(w.inputs().get("artifact"))||!type.equals(evidence.type(w)))return null;
                var meta=evidence.meta(w);
                var deps=evidence.dependencies(history,type);
                if(!mapper.valueToTree(evidence.hashes(deps)).equals(meta.path("dependencies"))||
                   !evidence.revisions(deps).equals(evidence.revisions(evidence.dependencies(history.subList(0,i),type))))return null;
                return TechnicalRepair.plan(mapper,raw,meta.path("receipt"),deps.size(),records().locks(history,type));
            }
        }catch(RuntimeException unsupported){return null;}
        return null;
    }
    public Result dispatch(Context x){return execute(x,false);}
    Result revalidate(Context x){
        if(!"artifact.validate".equals(x.node().operationKey())||!config.teamId().equals(x.team())||x.node().kind()!=Kind.SERVICE)throw blocked();
        BpmnProductOperations.validateSettings(x.node());
        return validateArtifact(x,false,true);
    }

    private Result validateArtifact(Context x,boolean readOnly,boolean fresh){
        var history=x.history();var in=x.input();
        String type=x.node().settings().get("artifactType"),material=value(in,"artifact");
        if(!type.equals(evidence.artifactType(material)))throw blocked();
        var producer=history.get(evidence.currentIndex(history,type,material));
        var deps=evidence.dependencies(history,type);
        String snapshot=Workflow.hash(records().encode(new TreeMap<>(in))+"|"+producer.taskId()+"|"+records().encode(evidence.hashes(deps))+"|"+records().encode(evidence.revisions(deps)));
        String latest=effects.last(x.operation(),"VALIDATION_ID");
        UUID id=latest.isEmpty()?x.operation():UUID.fromString(latest);
        if(fresh){
            // A missing reservation can only be resent under the same idempotency key.
            // A completed run can get a new ID, even if its report was malformed.
            try{
                verifier.lookup(id,x.run(),snapshot,effects);
                id=BpmnProductRuntimeSupport.operationId(x.operation(),"validate-again|"+id);
            }catch(ApiError e){if(!"bpmn-validation-missing".equals(e.code()))throw e;}
        }
        boolean projected=readOnly?effects.seen(id,"GRAPH_V1"):!deps.isEmpty();
        var selected=projected?VerifiedDependencies.read(mapper,x.run(),settings.validationPolicySha256(),type,deps,history)
            :new VerifiedDependencies(deps.values().stream().map(BpmnProductEvidence.Accepted::content).toList(),Map.of());
        String pins=Workflow.hash(records().encode(selected.receipts()));
        if(readOnly&&projected&&!pins.equals(effects.last(id,"GRAPH_V1")))throw ApiError.invalid("bpmn-validation-dependency-changed");
        if(!readOnly){
            if(projected)effects.append(id,"GRAPH_V1",pins);
            effects.append(x.operation(),"VALIDATION_ID",id.toString());
        }
        var checked=verifier.verify(id,x.run(),snapshot,x.story(),config.service(),type,selected.documents(),material,readOnly,effects,resource());
        if("ERROR".equals(checked.status()))throw ApiError.unavailable("bpmn-validation-executor-error");
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,material,""));
        m.put("receipt",checked);m.put("dependencies",evidence.hashes(deps));m.put("verifiedPredecessors",selected.receipts());
        return result(Map.of("receipt",checked.receiptId(),"verdict",checked.status()),m);
    }
    /** Only independent readback or side-effect-free computation; never issues a second mutation. */
    Map<String,String> publishCompleted(UUID id,List<Work> history,BpmnArtifactJournal.Revision revision){
        var accepted=evidence.accepted(history).get(revision.type());
        if(accepted==null||!accepted.sourceTaskId().equals(revision.sourceTaskId())||
            !accepted.sha256().equals(revision.sha256()))throw blocked();
        evidence.requireAccepted(history,revision.type(),accepted.content());
        return delivery().stage(id,history,revision.type(),accepted.content());
    }
    public Result reconcile(Context x){return execute(x,true);}
    /** Use only a fixed server hint from the same work order, never the rejected answer or the operator comment. */
    static Map<String,Object> withCorrection(Context x,Map<String,Object> facts){
        for(var work:x.history()){
            if(!x.operation().equals(BpmnProductRuntimeSupport.operationId(x.run(),work.taskId())))continue;
            String hint=BpmnAgentRetry.correction(work.result());
            if(work.attempts()>1){
                var extended=new LinkedHashMap<>(facts);
                if(!hint.isBlank())extended.put("patchCorrection",hint);
                if(BpmnAgentRetry.splitRetry(work.result())&&Set.of("agent.execute","agent.rework","collective.integrate","agent.integrate").contains(work.operation()))
                    extended.put("splitRetry",true);
                extended.put("retryOutputTokens",BpmnAgentRetry.Policy.read(x.node().settings()).tokens());
                var diagnostic=new LinkedHashMap<>(BpmnAgentRetry.diagnostic(work.result()));
                diagnostic.remove("responseSha256");
                if(!diagnostic.isEmpty())extended.put("previousResponseShape",diagnostic);
                return extended;
            }
        }
        return facts;
    }
    /** Resolve only bindings issued by a completed operation in this instance. Never infer a
     * board ID from the handle supplied through a BPMN input port. */
    private ProductAssignments assignmentsForRun(){
        return new ProductAssignments(evidence,records(),tracker);
    }

    private ProductCollaboration collaboration(){
        return new ProductCollaboration(config,mapper,evidence,records(),assignmentsForRun(),
            agents,modelPins,activation,tracker);
    }

    private ProductDelivery delivery(){
        return new ProductDelivery(config,mapper,evidence,records(),assignmentsForRun(),
            git,sandbox,tracker,effects,activation,projectMemory,this::readModule);
    }

    Result resume(Context x){
        if(x.node().kind()!=Kind.SERVICE||!Set.of(RecoveryPolicy.TEST,RecoveryPolicy.GIT,
            RecoveryPolicy.UPDATE,RecoveryPolicy.PIN).contains(RecoveryPolicy.of(x.node().operationKey())))throw blocked();
        effects.append(x.operation(),"RESUME",x.node().operationKey());
        return execute(x,false,true);
    }
    Result resumeCards(Context x){
        if(x.node().kind()!=Kind.SERVICE||!Set.of("kaneo.task.create","kaneo.task.createMany").contains(x.node().operationKey()))throw blocked();
        return execute(x,false,true);
    }
    private Result execute(Context x,boolean reconcile){return execute(x,reconcile,false);}
    private Result execute(Context x,boolean reconcile,boolean resume){
        var recovery=RecoveryPolicy.of(x.node().operationKey());
        if(reconcile&&(recovery==null||recovery==RecoveryPolicy.HUMAN||recovery==RecoveryPolicy.GENERATE||recovery==RecoveryPolicy.PIN))
            throw ApiError.unavailable("bpmn-reconciliation-provider-not-supported");
        if(!config.teamId().equals(x.team())||x.node().kind()==Kind.HUMAN)throw ApiError.invalid("bpmn-product-dispatch");
        Node n=x.node();BpmnProductOperations.validateSettings(n);
        return switch(n.operationKey()){
            case "kaneo.story.read" -> runKaneoStoryRead(x);
            case "knowledge.pin" -> runKnowledgePin(x);
            case "kaneo.task.create" -> runKaneoTaskCreate(x,reconcile,resume);
            case "kaneo.task.createMany" -> runKaneoTaskCreateMany(x,reconcile,resume);
            case "kaneo.task.pick" -> runKaneoTaskPick(x);
            case "kaneo.task.assign" -> runKaneoTaskAssign(x,reconcile);
            case "collective.review" -> collaboration().runCollectiveReview(x);
            case "stage.receive" -> collaboration().runStageReceive(x);
            case "stage.register" -> collaboration().runStageRegister(x);
            case "collective.plan" -> collaboration().runCollectivePlan(x);
            case "collective.integrate" -> collaboration().runCollectiveIntegrate(x);
            case "agent.review" -> collaboration().runAgentReview(x);
            case "review.plan" -> collaboration().runReviewPlan(x);
            case "agent.integrate" -> collaboration().runAgentIntegrate(x);
            case "agent.execute","agent.rework" -> runAgentExecute(x);
            case "artifact.validate" -> runArtifactValidate(x,reconcile);
            case "approval.plan" -> runApprovalPlan(x);
            case "artifact.accept" -> runArtifactAccept(x);
            case "kaneo.task.publish" -> runKaneoTaskPublish(x,reconcile);
            case "kaneo.task.rework" -> runKaneoTaskRework(x,reconcile);
            case "git.checkout" -> delivery().runGitCheckout(x,reconcile);
            case "git.commit" -> delivery().runGitCommit(x,reconcile,resume);
            case "git.pr.upsert" -> delivery().runGitPrUpsert(x,reconcile);
            case "sandbox.test" -> delivery().runSandboxTest(x,reconcile,resume);
            case "git.pr.await" -> delivery().runGitPrAwait(x);
            case "kaneo.task.completePr" -> delivery().runKaneoTaskCompletePr(x,reconcile);
            case "product.ready" -> delivery().runProductReady(x);
            default -> throw ApiError.invalid("bpmn-operation-not-admitted");
        };
    }

    private Result runKaneoStoryRead(Context x){
        var in=x.input();
        return result(story.execute(x.team(),x.story(),in,config.projectId()));
    }

    private Result runKnowledgePin(Context x){
        var n=x.node();
        var in=x.input();
        if(!x.team().equals(value(in,"team")))throw ApiError.invalid("bpmn-work-team");
        var ctx=agents.pin(x.story(),config.service(),config.query(),x.operation());
        var policy=projectMemory.isEmpty()?n.settings():projectMemory;
        return result(Map.of("contextPackage",ctx.id().toString()),policy.isEmpty()?Map.of("contextId",ctx.id().toString()):Map.of("contextId",ctx.id().toString(),"storySettings",policy));
    }

    private Result runKaneoTaskCreate(Context x, boolean reconcile, boolean resume){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String role=n.settings().get("role");
        if("implementation-plan".equals(type)){
            var accepted=evidence.accepted(history).get("requirements");
            if(accepted==null)throw blocked();
            evidence.requireAccepted(history,"requirements",accepted.content());
            if(!evidence.published(history,accepted))throw blocked();
        }
        var ref=reconcile?tracker.reconcileCreate(x.run(),x.operation(),x.team(),x.story(),value(in,"title"),n.instruction(),role,type):tracker.create(x.run(),x.operation(),x.team(),x.story(),value(in,"title"),n.instruction(),role,type,effects,resume);
        return result(Map.of("taskId",ref.id()),Map.of("artifactType",type,"task",ref));
    }

    private Result runKaneoTaskCreateMany(Context x, boolean reconcile, boolean resume){
        var in=x.input();
        var history=x.history();
        String plan=value(in,"decomposition");evidence.requireAccepted(history,"implementation-plan",plan);
        var refs=reconcile?tracker.reconcileMany(x.run(),x.operation(),x.team(),x.story(),records().json(plan)):tracker.createMany(x.run(),x.operation(),x.team(),x.story(),records().json(plan),false,effects,resume);
        return result(Map.of("taskIds",records().encode(refs)),Map.of("tasks",refs));
    }

    private Result runKaneoTaskPick(Context x){
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String refs=value(in,"taskIds");
        if(history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"kaneo.task.createMany".equals(w.operation())
            &&refs.equals(w.result().get("taskIds"))))throw blocked();
        var stage=PlanTasks.select(x.run(),type,records().json(refs));
        tracker.verifyStage(x.run(),stage);
        return result(Map.of("taskId",stage.handle()),Map.of("artifactType",type,"role",stage.role(),
            "kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
    }

    private Result runKaneoTaskAssign(Context x, boolean reconcile){
        var in=x.input();
        var stage=assignmentsForRun().assignment(x,value(in,"taskId"),"");
        return result(Map.of("taskRevision",tracker.assignStage(x.run(),x.operation(),stage,value(in,"assignment"),reconcile)),
            Map.of("kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
    }

    private Result runAgentExecute(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var key=x.node().operationKey();
        var in=x.input();
        var history=x.history();
        assignmentsForRun().verifyAssignment(x,value(in,"task"),n.role(),type);
        if("agent.rework".equals(key)&&BpmnHumanEdit.reference(mapper,value(in,"feedback"))){
            // The authored BPMN already routes REWORK -> Kaneo -> rework -> validate.
            // This admitted provider mode applies a real human proposal, not a model result.
            var applied=BpmnHumanEdit.resolve(mapper,evidence,history,type,value(in,"previousRevision"),
                value(in,"feedback"),config.humans(),records().locks(history,type));
            var proposal=applied.proposal();
            Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,proposal.artifact(),proposal.role()));
            m.put("humanEditApplied",true);m.put("humanEditAuthor",proposal.actor());m.put("humanEditSourceTaskId",applied.sourceTaskId());
            m.put("humanEditBaseSha256",proposal.baseSha256());m.put("changedTargets",proposal.changedTargets());
            m.put("executionMode","EXACT_HUMAN_EDIT_NO_MODEL");
            return result(Map.of("artifact",proposal.artifact(),"outcome","COMPLETED"),m);
        }
        UUID ctx=UUID.fromString(value(in,"context"));
        ModelPin pin=modelPins.get(n.role());if(pin==null)throw blocked();
        String originalStory=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.story.read".equals(w.operation()))
            .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(ProductData::blocked);
        var facts=new LinkedHashMap<>(records().factualEvidence(history,type));
        if("agent.rework".equals(key)){
            String before=value(in,"previousRevision"),feedback=value(in,"feedback");
            if(TechnicalRepair.ACTOR.equals(BpmnReviewFeedback.read(mapper,feedback,before).actor())){
                var plan=technicalPlan(history,type,before);
                if(plan==null||!feedback.equals(plan.feedback(mapper,before,n.role())))throw blocked();
                facts.put("technicalRepair",plan);
            }
            var answers=HumanDecisionLedger.messages(history,type,feedback);
            if(!answers.isEmpty())facts.put("previousHumanAnswers",answers);
            // A human return creates a new producer. Bind the prior review to the actual return input.
            for(int i=history.size()-1;i>=0;i--){
                Work prior=history.get(i);
                if(!"COMPLETE".equals(prior.state())||!type.equals(evidence.type(prior)))continue;
                if("artifact.validate".equals(prior.operation()))break;
                if(!"collective.plan".equals(prior.operation()))continue;
                if("HUMAN".equals(prior.result().get("reviewAction"))&&value(in,"previousRevision").equals(prior.inputs().get("artifact"))){
                    var plan=evidence.meta(prior);
                    if(plan.path("decisions").isArray()&&plan.path("issues").isArray()){
                        var packet=DecisionConsolidation.prepare(
                            List.of(mapper.convertValue(plan.path("decisions"),BpmnCollectiveReview.Issue[].class)),
                            List.of(mapper.convertValue(plan.path("issues"),BpmnCollectiveReview.Issue[].class)));
                        facts.put("remainingTeamIssues",IncrementalReview.forAuthor(packet.technical()));
                        facts.put("decisionContext",packet.questions());
                    }else facts.put("remainingTeamIssues",plan.path("issues"));
                }
                break;
            }
        }
        var candidate=agents.execute(n,x.story(),config.service(),ctx,in,records().dependencyContent(history,type),records().locks(history,type),pin.revision(),pin.sha256(),withCorrection(x,facts),originalStory,null,SharedStoryContext.snapshot(mapper,evidence,history,ctx,type,activation));
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,candidate.content(),n.role()));m.put("modelProfile",pin.profile());m.put("modelRevision",candidate.modelRevision());m.put("modelSha256",candidate.modelSha256());m.put("roleSha256",candidate.roleSha256());m.put("contextId",ctx.toString());m.put("inference",candidate.inference());
        if(facts.get("technicalRepair") instanceof TechnicalRepair.Plan repair)
            m.put("technicalRepair",Map.of("source",repair.hash(),"rules",repair.edits().stream().map(TechnicalRepair.Edit::rule).distinct().toList()));
        return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),m);
    }

    private Result runArtifactValidate(Context x, boolean reconcile){
        return validateArtifact(x,reconcile,false);
    }

    private Result runApprovalPlan(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");
        var scopes=BpmnReviewPlan.scopes(n.settings().get("roleScopes"),type);
        boolean teamReview="REQUIRED".equals(n.settings().get("teamReview"));
        if(teamReview)BpmnPeerReview.requireBoth(mapper,evidence,history,material);
        String collective=BpmnCollectiveReview.policyOf(n);
        if(!collective.isBlank())evidence.requireCollectiveFinal(history,type,material,collective);
        var plan=new BpmnReviewPlan(mapper,evidence).plan(history,type,material,scopes,x.legacyReviewTaskId());
        var current=history.get(evidence.currentIndex(history,type,material));
        if(StageHandoff.approved(current)&&plan.nextRole().equalsIgnoreCase(evidence.meta(current).path("role").asText())&&
            history.subList(history.indexOf(current)+1,history.size()).stream().anyMatch(w->"COMPLETE".equals(w.state())&&
                "stage.register".equals(w.operation())&&"FINAL".equals(w.result().get("route"))&&type.equals(evidence.type(w))))
            throw ApiError.invalid("bpmn-approved-review-mismatch");
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,material,""));
        m.put("roleScopes",n.settings().get("roleScopes"));m.put("approvalPlan",plan);
        if(teamReview)m.put("teamReview","REQUIRED");
        if(!collective.isBlank())m.put("collectivePolicy",collective);
        if(!x.legacyReviewTaskId().isBlank())m.put("legacyReviewTaskId",x.legacyReviewTaskId());
        m.put("dependencies",evidence.hashes(evidence.dependencies(history,type)));
        m.put("validationTaskId",evidence.validation(history,type,material).taskId());
        return result(Map.of("nextRole",plan.nextRole()),m);
    }

    private Result runArtifactAccept(Context x){
        var n=x.node();
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");
        if(!BpmnCollectiveReview.policyOf(n).isBlank())evidence.requireCollectiveFinal(history,type,material,BpmnCollectiveReview.policyOf(n));
        evidence.approved(history,type,material);
        Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,material,""));m.put("dependencies",evidence.hashes(evidence.dependencies(history,type)));
        return result(Map.of("artifactRevision",material),m);
    }

    private Result runKaneoTaskPublish(Context x, boolean reconcile){
        var type=x.node().settings().getOrDefault("artifactType","");
        var in=x.input();
        var history=x.history();
        String material=value(in,"artifact");evidence.requireAccepted(history,type,material);
        if("code".equals(type))throw blocked(); // PR is the only closure of implementation.
        var stage=assignmentsForRun().assignment(x,value(in,"taskId"),type);
        String revision=tracker.updateStage(x.run(),x.operation(),stage,material,Workflow.hash(material),false,reconcile);
        // Reconciliation first confirms Kaneo, then checks the immutable Git paths before writing.
        var receipt=new LinkedHashMap<String,Object>(artifactMeta(type,material,""));
        receipt.put("kaneoTaskIds",stage.cards());
        receipt.put("stageOnly",stage.cards().isEmpty());
        receipt.put("gitDocument",delivery().stage(x.run(),history,type,material));
        return result(Map.of("taskRevision",revision,"resultRef",material),receipt);
    }

    private Result runKaneoTaskRework(Context x, boolean reconcile){
        var in=x.input();
        String revision=value(in,"revision");
        if(!revision.matches("[a-f0-9]{40}|[a-f0-9]{64}"))revision=Workflow.hash(revision);
        var stage=assignmentsForRun().assignment(x,value(in,"taskId"),"");
        return result(Map.of("taskRevision",tracker.updateStage(x.run(),x.operation(),stage,value(in,"feedback"),revision,true,reconcile)),
            Map.of("kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
    }

    public Result human(Context x,Access.Identity actor,String artifact,String decision,String feedback){
        return human(x,actor,artifact,decision,feedback,Map.of());
    }
    Result human(Context x,Access.Identity actor,String artifact,String decision,String feedback,Map<String,String> targets){
        return new ProductHumanDecisions(config,mapper,evidence,records())
            .human(x,actor,artifact,decision,feedback,targets);
    }
}
