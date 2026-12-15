package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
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
    private String previousTimingTransport;
    String previousTimingTransport(){return previousTimingTransport;}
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
            priorPins.putAll(memoryTransitions(canonical,manifest,oldImage));
            var activePin=pins.values().iterator().next();
            if(SNAPSHOT_POLICY.equals(config.admissionPolicySha256())&&"reasoning".equals(activePin.profile())&&
                "codex-cli-0.170.0-pilot1".equals(activePin.revision())&&pins.values().stream().allMatch(activePin::equals)){
                String earlier=beforeTiming(activePin.sha256(),snapshotModel==null?"":snapshotModel.asText());
                if(earlier!=null){
                    previousTimingTransport=earlier;
                    var prior=manifest.deepCopy();
                    prior.path("modelPins").forEach(item->((com.fasterxml.jackson.databind.node.ObjectNode)item).put("sha256",earlier));
                    var old=new ModelPin(activePin.profile(),activePin.revision(),earlier);
                    for(String profile:admittedProfiles(canonical,prior,oldImage))priorPins.put(profile,old);
                }
            }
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
                    priorPins.putAll(memoryTransitions(canonical,prior,oldImage));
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
        previousTimingTransport=base.previousTimingTransport;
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
    // A verified, explicit Windows cutover may replace only the pre-browser policy and image.
    // Reconstruct the original fingerprint. Any other change (models, team, repo, roles, etc.) fails closed.
    static String legacyBrowserProfile(ObjectMapper canonical,com.fasterxml.jackson.databind.node.ObjectNode current,String image)
            throws java.io.IOException{
        if(!image.matches("sha256:[a-f0-9]{64}")||image.equals(current.path("sandboxImageId").asText()))
            throw new IllegalArgumentException("Invalid browser upgrade");
        var old=current.deepCopy().put("sandboxImageId",image)
            .put("admissionPolicySha256","81a2b81bfc3f50a64c3c39fb3df2b7a18c9ed8208c6091c2df8d635e5fb18c77");
        return PROFILE+":"+Workflow.hash(canonical.writeValueAsString(old));
    }
    private static com.fasterxml.jackson.databind.node.ObjectNode withLegacyRoles(
            com.fasterxml.jackson.databind.node.ObjectNode current,com.fasterxml.jackson.databind.JsonNode hashes){
        var old=current.deepCopy();
        old.remove("frontendContractSha256");
        old.put("teamContractSha256",hashes.required("team").asText());
        for(var row:old.required("roleContracts")){
            ((com.fasterxml.jackson.databind.node.ObjectNode)row).put("contractSha256",hashes.required(row.required("role").asText()).asText());
        }
        return old;
    }
    private static final String BROWSER_POLICY="2876975ac578a7402774a71d7b9f6bd32f8eeab39b102691b9d5007fb1b94f9e";
    private static final String QUIET_SPECTRAL_POLICY="d10fe5dcd03c42da2691de723f34b16b9ecd438d7e625e1205388c2c0321c5a1";
    static final String SNAPSHOT_POLICY="e3ee33656359390ed661b561f6bef0f7c1c91985f17db56a3f08b8e8df8acb18";
    // Only the adapter changed. Preserve exact model, gateway, protocol and checkout line endings.
    static String beforeTiming(String current,String model)throws java.io.IOException{
        if(!model.matches("[A-Za-z0-9._-]{0,100}"))throw new IllegalArgumentException("Invalid model");
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/snapshot-transport.json")){
            var approved=new ObjectMapper().readTree(Objects.requireNonNull(stream));
            for(int i=0;i<approved.required("adapter").size();i++)
                for(var gateway:approved.required("gateway"))for(var protocol:approved.required("protocol")){
                    String tail="|"+gateway.asText()+"|"+protocol.asText()+"|codex-cli-0.170.0-pilot1|"+model;
                    if(current.equals(Workflow.hash(approved.get("adapter").get(i).asText()+tail)))
                        return Workflow.hash(approved.required("previousAdapter").get(i).asText()+tail);
                }
        }
        return null;
    }
    // The object policy was deployed with two adapters. Their bytes may differ by checkout EOL.
    static Set<String> previousTransports(String current,String model)throws java.io.IOException{
        if(!model.matches("[A-Za-z0-9._-]{0,100}"))throw new IllegalArgumentException("Invalid model");
        JsonNode approved;
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/snapshot-transport.json")){
            approved=new ObjectMapper().readTree(Objects.requireNonNull(stream));
        }
        String suffix="|codex-cli-0.170.0-pilot1|"+model;
        var prior=new HashSet<String>();
        boolean verified=false;
        for(String kind:List.of("adapter","previousAdapter","mcpAdapter"))
            for(var adapter:approved.required(kind))
                for(var gateway:approved.required("gateway")){
                    String prefix=adapter.asText()+"|"+gateway.asText()+"|";
                    if(!kind.equals("mcpAdapter"))for(var protocol:approved.required("protocol"))
                        verified|=Workflow.hash(prefix+protocol.asText()+suffix).equals(current);
                    if(!kind.equals("adapter"))for(var protocol:approved.required("previousProtocol"))
                        prior.add(Workflow.hash(prefix+protocol.asText()+suffix));
                }
        if(!verified)throw new IllegalArgumentException("Unknown snapshot transport");
        return Set.copyOf(prior);
    }
    static final String OBJECT_POLICY="242473931f03c82282e7e085f2008729d461b8cb2bf3ca31c8ef3f51f66c521b";
    // Only the structural capacity was relaxed. Proof for an already accepted predecessor
    // remains valid in this direction. New checks still require the installed policy exactly.
    static boolean acceptsPredecessor(String active,String recorded){
        return active.equals(recorded)||SNAPSHOT_POLICY.equals(active)&&Set.of(OBJECT_POLICY,QUIET_SPECTRAL_POLICY).contains(recorded)||OBJECT_POLICY.equals(active)&&QUIET_SPECTRAL_POLICY.equals(recorded);
    }
    /** Historical fingerprints only. No archived instruction is loaded into the model. */
    static Set<String> admittedProfiles(ObjectMapper canonical,com.fasterxml.jackson.databind.node.ObjectNode current,String image)
            throws java.io.IOException{
        var profiles=new TreeSet<String>();
        profiles.add(PROFILE+":"+Workflow.hash(canonical.writeValueAsString(current)));
        if(image!=null)profiles.add(legacyBrowserProfile(canonical,current,image));
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/legacy-role-hashes.json")){
            var archive=canonical.readTree(Objects.requireNonNull(stream));
            for(String platform:List.of("lf","crlf")){
                var hashes=archive.required(platform);
                var old=withLegacyRoles(current,hashes);
                profiles.add(PROFILE+":"+Workflow.hash(canonical.writeValueAsString(old)));
                if(image!=null)profiles.add(legacyBrowserProfile(canonical,old,image));
            }
        }
        if(OBJECT_POLICY.equals(current.path("admissionPolicySha256").asText()))
            profiles.addAll(admittedProfiles(canonical,current.deepCopy().put("admissionPolicySha256",QUIET_SPECTRAL_POLICY),image));
        // Only the Spectral stdout fix. Preserve every other pin, including the Java image.
        if(QUIET_SPECTRAL_POLICY.equals(current.path("admissionPolicySha256").asText()))
            profiles.addAll(admittedProfiles(canonical,current.deepCopy().put("admissionPolicySha256",BROWSER_POLICY),null));
        return Set.copyOf(profiles);
    }
    // Exact 0.170.0 adapter update. Each pair preserves gateway, protocol, model and checkout line endings.
    private static final Map<String,String> PRE_MCP=Map.of(
        "c8a49c6cc736996e3724e759cbe66d52c00f4f1f9ad42a9285da188e4938be90","ec36c878b60d00f77d7d20d9b3649a35e4eb76265aa95d0295eb8dc65f314ec0",
        "f1fb17b8e3ad05be52a6b48e48b9edede45da53080d7104edde9f4d14633db1c","9dd51c23eab5d6c1685c0d860d627a9b6f9606bdabd425950a95dbe05853bcef",
        "306d23de234c0619e4b6c4ac4624cac9b77673053bd22ffaa59bed01b31f1c5d","88d9cd5c2e1d0fc1dc369738459ddcc1fad63635a1e9d1b150e4303179c195cb",
        "2b6f80619a08d5289296a4fcd318fa5940d1a4104bb4c3ec29c9e93f5399fcb9","20d29d83e1b6bc8a2a99751ca0b8176ea2aaf994f6722fee2f2b2326b34cd31f",
        "5bc50f8ea9d31f718b8551c09e7b99b01074933ccb6f9d34ac61a66c3a179c75","a03baa4cd273c43c0b9afe08cf3a1b8d23ea6dd7542b69d11de73baff3b79d33",
        "659ec499b06f4f93147a1e5ee53c4ee3cb886e15e39b2fcb8f03e2fc1c73647f","a0960f9f2da0da5295a31e4de7948d13dfad4476355dd836c0c9c69c820259f9",
        "2c41453b82e4c0814fc67d5952c1301297e6fd3b65f2387f877031a1e01aa2e8","1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb",
        "2c1fe1237f82255a2ed943913f9bc2e22d290a413b290b88ece3ca1a517b1b25","2b98e07a90ab0ac94daca6489973a3f072dba9bccc1f26cf61a3f98130cfb68c");
    private static Map<String,ModelPin> memoryTransitions(ObjectMapper mapper,com.fasterxml.jackson.databind.node.ObjectNode current,
                                                           String image)throws java.io.IOException{
        var pins=current.path("modelPins");
        if(!pins.isObject()||pins.isEmpty())return Map.of();
        var pin=mapper.treeToValue(pins.elements().next(),ModelPin.class);
        if(!"reasoning".equals(pin.profile())||!"codex-cli-0.170.0-pilot1".equals(pin.revision()))return Map.of();
        String previous=PRE_MCP.get(pin.sha256());
        if(previous==null)return Map.of();
        var prior=current.deepCopy();
        for(var item:prior.path("modelPins")){
            if(!mapper.valueToTree(pin).equals(item))return Map.of();
            ((com.fasterxml.jackson.databind.node.ObjectNode)item).put("sha256",previous);
        }
        var allowed=new HashMap<>(browserPinTransitions(mapper,prior,image));
        var oldPin=new ModelPin(pin.profile(),pin.revision(),previous);
        for(String profile:admittedProfiles(mapper,prior,image))allowed.put(profile,oldPin);
        return allowed;
    }
    // start-gateway.ps1 fingerprints adapter.py, gateway.yml, protocol.py, CLI revision and model.
    // The browser rollout changed protocol.py alone. Admit only the reviewed default Codex pairs.
    static Map<String,ModelPin> browserPinTransitions(ObjectMapper canonical,
            com.fasterxml.jackson.databind.node.ObjectNode current,String image) throws java.io.IOException{
        if(image==null||!Set.of(BROWSER_POLICY,QUIET_SPECTRAL_POLICY,OBJECT_POLICY).contains(current.path("admissionPolicySha256").asText()))return Map.of();
        var pins=current.path("modelPins");
        if(!pins.isObject()||pins.isEmpty())return Map.of();
        var pin=canonical.treeToValue(pins.elements().next(),ModelPin.class);
        if(!"reasoning".equals(pin.profile())||!"codex-cli-0.170.0-pilot1".equals(pin.revision()))return Map.of();
        for(var item:pins)if(!canonical.valueToTree(pin).equals(item))return Map.of();
        String previous=switch(pin.sha256()){
            // Windows checkout with CRLF protocol, or with LF pinned by .gitattributes.
            case "2b98e07a90ab0ac94daca6489973a3f072dba9bccc1f26cf61a3f98130cfb68c",
                 "1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb" ->
                 "e845ad268246607b97024dfa89acab40104589a8e46a8d65eaadd6071d58f4cf";
            case "ec36c878b60d00f77d7d20d9b3649a35e4eb76265aa95d0295eb8dc65f314ec0" ->
                 "4921dd07b648aa482da636f4587c4f644bfa1d00c12b654f8cdecedf21292412";
            default -> null;
        };
        if(previous==null)return Map.of();
        var old=current.deepCopy();
        for(var row:old.required("modelPins")){
            ((com.fasterxml.jackson.databind.node.ObjectNode)row).put("sha256",previous);
        }
        // Only a pre-browser policy + old sandbox + archived roles can carry the old pin.
        var prior=new ModelPin(pin.profile(),pin.revision(),previous);
        var result=new HashMap<String,ModelPin>();
        try(var stream=BpmnProductService.class.getResourceAsStream("/practice/legacy-role-hashes.json")){
            var archive=canonical.readTree(Objects.requireNonNull(stream));
            for(String platform:List.of("lf","crlf")){
                result.put(legacyBrowserProfile(canonical,withLegacyRoles(old,archive.required(platform)),image),prior);
            }
        }
        return Map.copyOf(result);
    }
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
    private static String value(Map<String,Object> input,String key){
        Object v=input.get(key);if(!(v instanceof String s)||s.isBlank()||s.length()>(Set.of("artifact","previousRevision","decomposition","inputs","revision","changes","tests","taskIds").contains(key)?BpmnProductRuntimeSupport.ARTIFACT_LIMIT:24000))throw ApiError.invalid("bpmn-work-input");return s;
    }
    private JsonNode json(String text){try{return mapper.readTree(text);}catch(Exception invalid){throw ApiError.invalid("bpmn-work-json");}}
    private String encode(Object value){try{return mapper.writeValueAsString(value);}catch(Exception invalid){throw ApiError.invalid("bpmn-work-json");}}
    private static Result result(Map<String,Object> output,Map<String,Object> evidence){return new Result(output,evidence,false);}
    private static Result result(Map<String,Object> output){return result(output,Map.of());}
    private Map<String,Object> artifactMeta(String type,String content,String role){return Map.of("artifactType",type,"artifactSha256",Workflow.hash(content),"role",role);}
    private List<String> dependencyContent(List<Work> history,String type){
        Set<String> direct=Set.copyOf(BpmnArtifactPolicy.current().rule(type).dependsOn());
        List<String> result=new ArrayList<>();
        for(var dependency:evidence.dependencies(history,type).values()){
            if(direct.contains(dependency.type()))result.add(dependency.content());
            else{
                // Transitive context retains the traceability nodes, but not unrelated source files.
                var original=json(dependency.content());
                var summary=mapper.createObjectNode().put("stepId",dependency.type()).put("sha256",dependency.sha256())
                    .put("title",original.path("title").asText()).put("summary",original.path("summary").asText()).put("projection","TRACEABILITY_ONLY");
                summary.set("nodes",original.path("nodes"));
                result.add(encode(summary));
            }
        }
        return List.copyOf(result);
    }
    private Map<String,Object> factualEvidence(List<Work> history,String type){
        Map<String,Object> result=new LinkedHashMap<>();
        for(Work w:history)if("COMPLETE".equals(w.state())){
            switch(w.operation()){
                case "git.commit"->{result.remove("sandbox");result.remove("prDecision");result.remove("pullRequest");}
                case "git.pr.upsert"->{
                    result.put("pullRequest",w.result());
                    var tested=mapper.valueToTree(result.get("sandbox")).path("_sdd").path("commitSha");
                    if(!tested.isTextual()||!tested.asText().equals(w.result().get("headSha")))result.remove("sandbox");
                    result.remove("prDecision");
                }
                case "sandbox.test"->result.put("sandbox",w.result());
                case "git.pr.await"->result.put("prDecision",w.result());
                default->{}
            }
        }
        var handoffs=StageHandoff.accepted(evidence,history,type);
        // v4 and stages already in progress at migration have no receive receipt.
        var received=history.stream().filter(w->"COMPLETE".equals(w.state())&&"stage.receive".equals(w.operation())&&
            type.equals(evidence.type(w))).reduce((a,b)->b);
        if(received.isPresent()&&!mapper.valueToTree(handoffs).equals(evidence.meta(received.get()).path("incoming")))throw blocked();
        if(!handoffs.isEmpty())result.put("stageHandoffs",handoffs);
        return result;
    }
    private BpmnArtifactProtection.Locks locks(List<Work> history,String type){
        BpmnArtifactProtection.Locks result=BpmnArtifactProtection.Locks.empty();
        for(Work w:history)if("COMPLETE".equals(w.state())&&type.equals(evidence.type(w))){
            if("human.review".equals(w.operation())){
                String before=value(w.inputs(),"artifact"),after=value(w.result(),"artifact");
                result=BpmnArtifactProtection.edited(json(before),json(after),result);
            }else if("agent.rework".equals(w.operation())&&evidence.meta(w).path("humanEditApplied").asBoolean(false)){
                String before=value(w.inputs(),"previousRevision"),after=value(w.result(),"artifact");
                // Metadata is emitted only by the verified human edit provider branch.
                result=BpmnArtifactProtection.edited(json(before),json(after),result);
            }
        }
        return result;
    }
    private Map<String,String> openSpec(Context x){
        var accepted=evidence.accepted(x.history());
        for(String type:BpmnOpenSpec.DESIGN){
            var value=accepted.get(type);if(value==null)throw blocked();
            evidence.requireAccepted(x.history(),type,value.content());
        }
        return new BpmnOpenSpec(mapper,config.service()).render(x.run(),x.story(),accepted);
    }
    private Map<String,String> requireOpenSpec(Context x,String commit){
        var files=openSpec(x);
        git.verifyOpenSpec(commit,files);return files;
    }
    /** The collective provider is artifact-independent; it uses the real task and pinned context of the current cycle. */
    private ReviewContext collectiveContext(List<Work> history,String type,String material){
        String original=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.story.read".equals(w.operation()))
            .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(BpmnProductService::blocked);
        String context=history.stream().filter(w->"COMPLETE".equals(w.state())&&"knowledge.pin".equals(w.operation()))
            .map(w->w.result().get("contextPackage")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(BpmnProductService::blocked);
        int current=evidence.currentIndex(history,type,material);
        String task="";
        for(int i=current;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!type.equals(evidence.type(w)))continue;
            if(Set.of("agent.execute","agent.rework").contains(w.operation())){
                task=value(w.inputs(),"task");break;
            }
        }
        if(task.isBlank())throw blocked();
        return new ReviewContext(UUID.fromString(context),original,task);
    }
    private Map<String,Object> collectiveMeta(String type,String material,String role,BpmnCollectiveReview.Policy policy,List<Work> history){
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,material,role));
        meta.put("collectivePolicy",policy.canonical());
        meta.put("producerTaskId",history.get(evidence.currentIndex(history,type,material)).taskId());
        var deps=evidence.dependencies(history,type);
        meta.put("dependencyHashes",evidence.hashes(deps));meta.put("dependencyRevisions",evidence.revisions(deps));
        return meta;
    }
    private List<Map<String,Object>> collectiveMessages(List<Work> history,String type,String material,List<Work> reviews){
        List<Map<String,Object>> messages=new ArrayList<>();
        for(Work w:reviews)messages.add(Map.of("kind","CURRENT_PEER_OPINION","taskId",w.taskId(),
            "role",evidence.meta(w).path("role").asText(),"opinion",w.result().get("opinion")));
        var decisions=HumanDecisionLedger.messages(history,type,null);
        messages.addAll(decisions);
        Work producer=history.get(evidence.currentIndex(history,type,material));
        for(int i=history.indexOf(producer);i>=0;i--){
            Work source=history.get(i);
            if(!"COMPLETE".equals(source.state())||!type.equals(evidence.type(source)))continue;
            if("agent.execute".equals(source.operation()))break;
            if("agent.rework".equals(source.operation())){
                if(!evidence.meta(source).path("humanEditApplied").asBoolean()&&
                    (decisions.isEmpty()||!(HumanDecisionLedger.HEADER+decisions.getLast().get("answer")).equals(source.inputs().get("feedback"))))
                    messages.add(Map.of("kind","HUMAN_FEEDBACK","taskId",source.taskId(),"feedback",value(source.inputs(),"feedback")));
                break;
            }
        }
        if("collective.integrate".equals(producer.operation())){
            var m=evidence.meta(producer);
            messages.add(Map.of("kind","OWNER_INTEGRATION","taskId",producer.taskId(),"role",m.path("role").asText(),
                "baseSha256",m.path("collectiveBaseSha256").asText(),"newSha256",Workflow.hash(material),
                "issues",m.path("issues"),"resolutions",m.path("inference").path("resolutions"),"changedTargets",m.path("inference").path("changedTargets")));
        }
        return List.copyOf(messages);
    }
    private Work verifiedCommit(List<Work> history,String sha){
        Work commit=history.stream().filter(w->"COMPLETE".equals(w.state())&&"git.commit".equals(w.operation())).reduce((a,b)->b).orElseThrow(BpmnProductService::blocked);
        if(!sha.equals(commit.result().get("headSha")))throw blocked();
        var accepted=evidence.accepted(history);
        for(String type:List.of("code","automated-tests")){
            var a=accepted.get(type);if(a==null)throw blocked();
            evidence.requireAccepted(history,type,a.content());
            if(!a.sha256().equals(evidence.meta(commit).path("code".equals(type)?"codeSha256":"testsSha256").asText()))throw blocked();
            if(!a.equals(evidence.accepted(history.subList(0,history.indexOf(commit))).get(type)))throw blocked();
        }
        return commit;
    }
    private record ReviewContext(UUID contextId,String story,String taskId){}
    private ReviewContext reviewContext(List<Work> history){
        String original=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.story.read".equals(w.operation()))
            .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(BpmnProductService::blocked);
        String context=history.stream().filter(w->"COMPLETE".equals(w.state())&&"knowledge.pin".equals(w.operation()))
            .map(w->w.result().get("contextPackage")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(BpmnProductService::blocked);
        String task=history.stream().filter(w->"COMPLETE".equals(w.state())&&"kaneo.task.create".equals(w.operation())&&"requirements".equals(evidence.type(w)))
            .map(w->w.result().get("taskId")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(BpmnProductService::blocked);
        return new ReviewContext(UUID.fromString(context),original,task);
    }
    private Map<String,Object> decodeOpinionMeta(Work prior){
        Object raw=prior.result().get("_sdd");
        if(!(raw instanceof Map<?,?>))throw blocked();
        return mapper.convertValue(raw,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
    }
    private Map<String,Object> inferenceMeta(BpmnAgentExecutor.Candidate candidate,String role){
        return Map.of("modelProfile",modelPins.get(role).profile(),"modelRevision",candidate.modelRevision(),"modelSha256",candidate.modelSha256(),
            "roleSha256",candidate.roleSha256(),"contextId",candidate.contextId().toString(),"inference",candidate.inference());
    }
    public BpmnAgentExecutor.Candidate consult(Context x,Access.Identity actor,String question,List<Map<String,Object>> conversation,String recipient,boolean teamDiscussion){
        Node n=x.node();String role=n.role(),type=n.settings().get("artifactType");
        String rawPolicy=BpmnCollectiveReview.policyOf(n);
        if(n.kind()!=Kind.HUMAN||!Set.of("human.review","human.decide").contains(n.operationKey())||
            !actor.id().equals(config.humans().get(role))||
            (rawPolicy.isBlank()?!"requirements".equals(type)||!Set.of("analyst","architect","qa").contains(role):!BpmnProductOperations.artifactType(type)))
            throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        actor.require("approve:"+role);
        String material=value(x.input(),"artifact");evidence.currentIndex(x.history(),type,material);
        var ctx=rawPolicy.isBlank()?reviewContext(x.history()):collectiveContext(x.history(),type,material);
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
                dependencyContent(x.history(),type),factualEvidence(x.history(),type),contextRows,question,SharedStoryContext.snapshot(mapper,evidence,x.history(),ctx.contextId(),type,activation),List.of());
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
            .reduce((a,b)->b).orElseThrow(BpmnProductService::blocked);
        if(!"ERROR".equals(validation.result().get("verdict")))throw blocked();
        var receipt=retries.isEmpty()?evidence.meta(validation).path("receipt"):mapper.valueToTree(retries.get(retries.size()-1));
        if(!"ERROR".equals(receipt.path("status").asText())||!previous.equals(receipt.path("receiptId").asText())||
            !Workflow.hash(material).equals(receipt.path("artifactSha256").asText()))throw blocked();
        var deps=evidence.dependencies(history,type);
        if(!mapper.valueToTree(evidence.hashes(deps)).equals(evidence.meta(validation).path("dependencies"))||
            !evidence.revisions(deps).equals(evidence.revisions(evidence.dependencies(history.subList(0,history.indexOf(validation)),type))))throw blocked();
        var operation=BpmnProductRuntimeSupport.operationId(x.run(),"retry-validation|"+x.operation()+"|"+previous);
        return verifier.verify(operation,x.run(),Workflow.hash(operation+"|"+Workflow.hash(material)+"|"+encode(evidence.revisions(deps))),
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
                return TechnicalRepair.plan(mapper,raw,meta.path("receipt"),deps.size(),locks(history,type));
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
        String snapshot=Workflow.hash(encode(new TreeMap<>(in))+"|"+producer.taskId()+"|"+encode(evidence.hashes(deps))+"|"+encode(evidence.revisions(deps)));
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
        String pins=Workflow.hash(encode(selected.receipts()));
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
    private Map<String,String> stage(UUID id,List<Work> history,String type,String material){
        var completed=new TreeMap<String,String>();
        var acceptedByType=evidence.accepted(history);
        for(var w:history){
            if(!"COMPLETE".equals(w.state()))continue;
            if("kaneo.task.publish".equals(w.operation())||"kaneo.task.completePr".equals(w.operation())){
                var prior=evidence.meta(w);
                String key=prior.path("artifactType").asText();
                var accepted=acceptedByType.get(key);
                if(accepted!=null&&accepted.sha256().equals(prior.path("artifactSha256").asText()))completed.put(key,accepted.content());
            }
        }
        completed.put(type,material);
        var doc=StageDocument.create(mapper,id,config.service(),type,completed);
        return git.publishDocument(id,doc);
    }
    Map<String,String> publishCompleted(UUID id,List<Work> history,BpmnArtifactJournal.Revision revision){
        var accepted=evidence.accepted(history).get(revision.type());
        if(accepted==null||!accepted.sourceTaskId().equals(revision.sourceTaskId())||
            !accepted.sha256().equals(revision.sha256()))throw blocked();
        evidence.requireAccepted(history,revision.type(),accepted.content());
        return stage(id,history,revision.type(),accepted.content());
    }
    public Result reconcile(Context x){return execute(x,true);}
    /** Use only a fixed server hint from the same work order, never the rejected answer or the operator comment. */
    private static Map<String,Object> withCorrection(Context x,Map<String,Object> facts){
        for(var work:x.history()){
            if(!x.operation().equals(BpmnProductRuntimeSupport.operationId(x.run(),work.taskId())))continue;
            String hint=BpmnAgentRetry.correction(work.result());
            if(work.attempts()>1){
                var extended=new LinkedHashMap<>(facts);
                if(!hint.isBlank())extended.put("patchCorrection",hint);
                if(BpmnAgentRetry.splitRetry(work.result())&&Set.of("agent.execute","agent.rework","collective.integrate","agent.integrate").contains(work.operation()))
                    extended.put("splitRetry",true);
                if(BpmnAgentRetry.singleTargetRetry(work.result()))extended.put("singleTargetRetry",true);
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
    private PlanTasks.Stage assignment(Context x,String handle,String expectedType){
        var history=x.history();
        for(int i=history.size()-1;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!handle.equals(w.result().get("taskId")))continue;
            String type=evidence.type(w);
            if(!expectedType.isEmpty()&&!expectedType.equals(type))continue;
            if("kaneo.task.pick".equals(w.operation())){
                var stage=PlanTasks.select(x.run(),type,json(value(w.inputs(),"taskIds")));
                if(!stage.handle().equals(handle))throw blocked();
                return stage;
            }
            if("kaneo.task.create".equals(w.operation())){
                String role=evidence.meta(w).path("task").path("role").asText();
                if(role.isBlank())throw blocked();
                return new PlanTasks.Stage(type,role,handle,List.of(handle));
            }
        }
        throw blocked();
    }

    private void verifyAssignment(Context x,String task,String role,String type){
        var stage=assignment(x,task,type);
        if(!role.equals(stage.role()))throw blocked();
        tracker.verifyStage(x.run(),stage);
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
        String type=n.settings().getOrDefault("artifactType",""),key=n.operationKey();
        var in=x.input();var history=x.history();
        switch(key){
            case "kaneo.story.read":return result(story.execute(x.team(),x.story(),in,config.projectId()));
            case "knowledge.pin":{
                if(!x.team().equals(value(in,"team")))throw ApiError.invalid("bpmn-work-team");
                var ctx=agents.pin(x.story(),config.service(),config.query(),x.operation());
                var policy=projectMemory.isEmpty()?n.settings():projectMemory;
                return result(Map.of("contextPackage",ctx.id().toString()),policy.isEmpty()?Map.of("contextId",ctx.id().toString()):Map.of("contextId",ctx.id().toString(),"storySettings",policy));
            }
            case "kaneo.task.create":{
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
            case "kaneo.task.createMany":{
                String plan=value(in,"decomposition");evidence.requireAccepted(history,"implementation-plan",plan);
                var refs=reconcile?tracker.reconcileMany(x.run(),x.operation(),x.team(),x.story(),json(plan)):tracker.createMany(x.run(),x.operation(),x.team(),x.story(),json(plan),false,effects,resume);
                return result(Map.of("taskIds",encode(refs)),Map.of("tasks",refs));
            }
            case "kaneo.task.pick":{
                String refs=value(in,"taskIds");
                if(history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"kaneo.task.createMany".equals(w.operation())
                    &&refs.equals(w.result().get("taskIds"))))throw blocked();
                var stage=PlanTasks.select(x.run(),type,json(refs));
                tracker.verifyStage(x.run(),stage);
                return result(Map.of("taskId",stage.handle()),Map.of("artifactType",type,"role",stage.role(),
                    "kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
            }
            case "kaneo.task.assign":{
                var stage=assignment(x,value(in,"taskId"),"");
                return result(Map.of("taskRevision",tracker.assignStage(x.run(),x.operation(),stage,value(in,"assignment"),reconcile)),
                    Map.of("kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
            }
            case "collective.review":{
                String material=value(in,"artifact");evidence.validation(history,type,material);
                var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(n));
                var reviews=BpmnCollectiveReview.currentReviews(mapper,evidence,history,type,material,policy);
                if(reviews.size()>=policy.reviewers().size()||!n.role().equals(policy.reviewers().get(reviews.size())))throw blocked();
                var ctx=collectiveContext(history,type,material);var pin=modelPins.get(n.role());if(pin==null)throw blocked();
                Map<String,Object> meta=collectiveMeta(type,material,n.role(),policy,history);
                var actualFacts=factualEvidence(history,type);
                String factsHash=Workflow.hash(encode(new TreeMap<>(actualFacts)));
                meta.put("collectiveFactsSha256",factsHash);
                var shared=SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),type,activation);
                Work producer=history.get(evidence.currentIndex(history,type,material));
                var reviewMessages=new ArrayList<>(collectiveMessages(history,type,material,reviews));
                if(shared!=null&&shared.policy().targeted()&&Set.of("GRAPH","OBJECT").contains(shared.policy().strategy())&&
                    Set.of("collective.integrate","agent.rework").contains(producer.operation())){
                    Object base=producer.inputs().get("collective.integrate".equals(producer.operation())?"artifact":"previousRevision");
                    var delta=base instanceof String raw?IncrementalReview.delta(json(raw),json(material)):List.of("DOCUMENT");
                    if(!delta.isEmpty()){
                        meta.put("objectDelta",delta);
                        reviewMessages.add(Map.of("kind","REVIEW_DELTA","changedTargets",delta));
                    }
                }
                var assignment=CollaborationEngine.assign(mapper,shared,n.role(),reviewMessages);
                var messages=assignment.messages();
                if(shared!=null){
                    meta.put("storyContextRevision",shared.revision());
                    meta.put("opinionContextKey",shared.opinionKey(mapper));
                }
                JsonNode conversation=mapper.valueToTree(messages);
                // Exclude only the new receipt ID of a peer opinion. Keep the entire signed text,
                // all human decisions and integration hashes in the reuse key.
                if(shared!=null&&"COMPACT".equals(shared.policy().mode()))
                    for(var row:conversation)if("CURRENT_PEER_OPINION".equals(row.path("kind").asText()))
                        ((com.fasterxml.jackson.databind.node.ObjectNode)row).remove("taskId");
                String conversationHash=Workflow.hash(conversation.toString());
                meta.put("conversationSha256",conversationHash);
                // An unchanged signed revision remains bound to its original review set in every memory mode.
                String approvedSource=IncrementalReview.approvedSource(evidence,history,producer,reviews,material);
                if(approvedSource.isEmpty()&&StageHandoff.approved(producer)&&
                    (!StageHandoff.entries(evidence.meta(producer)).isEmpty()||history.stream().anyMatch(w->
                        "collective.plan".equals(w.operation())&&"COMPLETE".equals(w.state())&&type.equals(evidence.type(w))&&material.equals(w.inputs().get("artifact")))))
                    throw ApiError.invalid("bpmn-approved-review-mismatch");
                boolean incremental=shared!=null&&"COMPACT".equals(shared.policy().mode())&&shared.policy().targeted()
                    &&shared.policy().verify()&&assignment.checks().isEmpty()&&"collective.integrate".equals(producer.operation())
                    &&("implementation-plan".equals(type)||Set.of("GRAPH","OBJECT").contains(shared.policy().strategy()));
                boolean partial=shared!=null&&"OBJECT".equals(shared.policy().strategy())&&shared.policy().targeted()
                    &&shared.policy().verify()&&shared.policy().reuse()&&Set.of("collective.integrate","agent.rework").contains(producer.operation());
                var reviewFacts=new LinkedHashMap<String,Object>(actualFacts);
                boolean enabled=shared==null||shared.policy().reuse();
                String layout=IncrementalReview.layoutKey(material);
                String reason=enabled?"FIRST":"DISABLED";
                // Both paths require identical dependencies, policy and pinned role/model/context.
                // A new producer still gets a distinct completed review receipt, without claiming a fresh model invocation.
                for(int i=history.size()-1;i>=0;i--){
                    Work w=history.get(i);
                    if(!"COMPLETE".equals(w.state())||!"collective.review".equals(w.operation())||!type.equals(evidence.type(w)))continue;
                    if(!enabled&&approvedSource.isEmpty())break;
                    var m=evidence.meta(w);
                    if(!n.role().equals(m.path("role").asText()))continue;
                    boolean same=material.equals(w.inputs().get("artifact"));
                    boolean formatOnly=!same&&shared!=null&&assignment.checks().isEmpty()&&w.inputs().get("artifact") instanceof String prior
                        &&layout.equals(IncrementalReview.layoutKey(prior));
                    // Report the closest eligible predecessor, even if older candidates also fail.
                    boolean nearest="FIRST".equals(reason);
                    if(!approvedSource.isEmpty()&&!approvedSource.equals(w.taskId()))continue;
                    String mismatch=null;
                    if(!same&&!incremental&&!formatOnly&&!partial)mismatch="SCOPE";
                    else if(!policy.canonical().equals(m.path("collectivePolicy").asText()))mismatch="POLICY";
                    else if(!mapper.valueToTree(meta.get("dependencyHashes")).equals(m.path("dependencyHashes"))||
                        !mapper.valueToTree(meta.get("dependencyRevisions")).equals(m.path("dependencyRevisions")))mismatch="DEPENDENCIES";
                    else if((same||formatOnly)&&!w.taskId().equals(approvedSource)&&!conversationHash.equals(m.path("conversationSha256").asText()))mismatch="DISCUSSION";
                    else if(!factsHash.equals(m.path("collectiveFactsSha256").asText()))mismatch="EVIDENCE";
                    else if(!pin.revision().equals(m.path("modelRevision").asText())||!pin.sha256().equals(m.path("modelSha256").asText()))mismatch="MODEL";
                    else if(!agents.roleHash(n.role()).equals(m.path("roleSha256").asText()))mismatch="ROLE";
                    else if(!ctx.contextId().toString().equals(m.path("contextId").asText()))mismatch="KNOWLEDGE";
                    else if(approvedSource.isEmpty()&&shared!=null&&!meta.get("opinionContextKey").equals(m.path("opinionContextKey").asText(m.path("storyContextRevision").asText())))mismatch="MEMORY";
                    if(mismatch!=null){
                        if(nearest)reason=mismatch;
                        continue;
                    }
                    if(nearest)reason=formatOnly?"FINDINGS":List.of("DOCUMENT").equals(meta.get("objectDelta"))?"GLOBAL":"NO_INDEPENDENT";
                    if(!same){
                        Set<String> changes;
                        if(formatOnly){
                            String raw=value(w.result(),"opinion");
                            if(!Workflow.hash(raw).equals(m.path("opinionSha256").asText())||!m.path("inference").path("checks").isEmpty()||
                                !BpmnCollectiveReview.parse(mapper,raw,(String)w.inputs().get("artifact"),type,n.role()).findings().isEmpty())continue;
                            changes=Set.of("JSON_LAYOUT");
                        }else changes=incremental?IncrementalReview.carry(mapper,evidence,producer,w,reviews,material,n.role()):Set.of();
                        if(changes.isEmpty()){
                            if(partial){
                                var kept=IncrementalReview.partial(mapper,evidence,history,producer,w,material,n.role(),assignment.checks());
                                if(!kept.isEmpty()){
                                    meta.put("retainedOpinionTaskId",w.taskId());
                                    meta.put("retainedObjects",kept);
                                    reviewFacts.put("retainedObjects",kept);
                                    reason="OBJECT_DELTA";
                                    break;
                                }
                            }
                            continue;
                        }
                        var receipt=new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,Workflow.hash(material),n.role(),
                            formatOnly?"Содержание не изменилось. Сохранено заключение без замечаний.":"Без нового вызова модели. Ранее замечаний не было. Локальная правка независимого пункта проверяется автором замечания.",List.of());
                        String carried=mapper.valueToTree(receipt).toString();
                        BpmnCollectiveReview.parse(mapper,carried,material,type,n.role());
                        for(String field:List.of("modelProfile","modelRevision","modelSha256","roleSha256","contextId"))
                            meta.put(field,m.path(field).asText());
                        meta.put("opinionSha256",Workflow.hash(carried));
                        meta.put("reusedOpinionTaskId",w.taskId());
                        meta.put("unaffectedChanges",changes);
                        meta.put("reviewRoute",formatOnly?"LAYOUT":"INDEPENDENT");
                        meta.put("priorArtifactSha256",m.path("artifactSha256").asText());
                        ObjectReviewLedger.attach(mapper,meta,carried,material,type,n.role());
                        return result(Map.of("opinion",carried),meta);
                    }
                    String raw=value(w.result(),"opinion");BpmnCollectiveReview.parse(mapper,raw,material,type,n.role());
                    if(!Workflow.hash(raw).equals(m.path("opinionSha256").asText()))throw blocked();
                    var old=decodeOpinionMeta(w);old.remove("agentRetryHistory");old.putAll(meta);
                    old.put("reusedOpinionTaskId",w.taskId());
                    old.put("reviewRoute","REPLAY");
                    ObjectReviewLedger.attach(mapper,old,raw,material,type,n.role());
                    return result(Map.of("opinion",raw),old);
                }
                if(!approvedSource.isEmpty())throw ApiError.invalid("bpmn-approved-review-mismatch");
                meta.put("reviewReason",reason);
                meta.put("reviewRoute",!assignment.checks().isEmpty()?"AUTHOR":meta.containsKey("retainedObjects")?"DELTA":"FULL");
                var candidate=agents.collectiveOpinion(n.role(),type,x.story(),config.service(),ctx.contextId(),material,ctx.story(),
                    pin.revision(),pin.sha256(),dependencyContent(history,type),withCorrection(x,reviewFacts),messages,"",shared,assignment.checks());
                meta.putAll(inferenceMeta(candidate,n.role()));meta.put("opinionSha256",candidate.sha256());
                meta.put("receivedOpinionTaskIds",messages.stream().map(m->m.get("taskId")).toList());
                ObjectReviewLedger.attach(mapper,meta,candidate.content(),material,type,n.role());
                return result(Map.of("opinion",candidate.content()),meta);
            }
            case "stage.receive":{
                String task=value(in,"task");
                if(history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&type.equals(evidence.type(w))&&
                    Set.of("kaneo.task.pick","kaneo.task.create").contains(w.operation())&&task.equals(w.result().get("taskId"))))throw blocked();
                var entries=StageHandoff.accepted(evidence,history,type);
                return result(Map.of("count",Integer.toString(entries.size())),Map.of("artifactType",type,"incoming",entries));
            }
            case "stage.register":{
                String material=value(in,"artifact"),policy=BpmnCollectiveReview.policyOf(n);
                var validation=evidence.validation(history,type,material);
                int index=evidence.currentIndex(history,type,material);
                var owner=history.get(index);
                var m=new LinkedHashMap<>(artifactMeta(type,material,""));
                m.put("producerTaskId",owner.taskId());
                m.put("validationTaskId",validation.taskId());
                m.put("collectivePolicy",policy);
                if(!StageHandoff.approved(owner))return result(Map.of("route","REVIEW"),m);
                var prior=history.subList(0,index);
                // A failed validation can bring an unreviewed document to a human editor.
                if(prior.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"collective.plan".equals(w.operation())&&
                    type.equals(evidence.type(w))&&material.equals(w.inputs().get("artifact"))))
                    return result(Map.of("route","REVIEW"),m);
                m.put("planTaskId",evidence.signedPlan(history,type,material,policy).taskId());
                m.put("stageHandoffs",StageHandoff.entries(evidence.meta(owner)));
                return result(Map.of("route","FINAL"),m);
            }
            case "collective.plan":{
                String material=value(in,"artifact");
                var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(n));
                var round=BpmnCollectiveReview.round(mapper,evidence,history,type,material,policy);
                var meta=collectiveMeta(type,material,policy.owner(),policy,history);
                meta.put("reviewTaskIds",round.reviews().stream().map(Work::taskId).toList());
                meta.put("issues",round.issues());meta.put("integrationRounds",round.integrations());meta.put("maxRounds",policy.rounds());
                meta.put("adaptiveDepth",round.limit());meta.put("decisionReturn",round.decisionReturn());
                meta.put("routingReason",BpmnCollectiveReview.reason(round));
                meta.put("progressChecked",true);meta.put("actionRepeatChecked",true);
                if(!round.canIntegrate()){
                    var pending=BpmnCollectiveReview.decisions(mapper,evidence,history,round);
                    var remaining=pending.stream().filter(issue->!StageHandoff.covered(evidence,round,issue)).toList();
                    if(remaining.size()<pending.size()){
                        meta.put("stageHandoffs",StageHandoff.entries(evidence.meta(round.producer())));
                        meta.put("routingReason","Итоговые решения владельца учтены. Переданные замечания получат исполнители выбранных этапов.");
                    }
                    meta.put("decisions",remaining);
                }
                meta.put("actionable",round.issues().stream().filter(f->!"QUESTION".equals(f.severity())).count());
                meta.put("openIssues",round.issues().size());meta.put("blockingIssues",round.issues().stream().filter(f->"BLOCKER".equals(f.severity())).count());
                return result(Map.of("reviewAction",round.canIntegrate()?"INTEGRATE":"HUMAN"),meta);
            }
            case "collective.integrate":{
                String material=value(in,"artifact");
                var policy=BpmnCollectiveReview.policy(BpmnCollectiveReview.policyOf(n));
                var round=BpmnCollectiveReview.round(mapper,evidence,history,type,material,policy);
                if(!round.canIntegrate()||!policy.owner().equals(n.role()))throw blocked();
                var ctx=collectiveContext(history,type,material);verifyAssignment(x,ctx.taskId(),policy.owner(),type);
                var pin=modelPins.get(policy.owner());if(pin==null)throw blocked();
                String feedback=BpmnCollectiveReview.feedback(mapper,material,round.issues());
                // The ordinary PATCH transport and all existing protection/size checks remain authoritative.
                Map<String,String> settings=new LinkedHashMap<>();settings.put("artifactType",type);
                if(n.settings().containsKey("maxOutputTokens"))settings.put("maxOutputTokens",n.settings().get("maxOutputTokens"));
                var adapter=new Node(n.activityId(),Kind.AGENT,policy.owner(),"agent.rework",1,Map.of(),Map.of(),n.instruction(),settings,"EXISTING");
                var ownerFacts=new LinkedHashMap<>(factualEvidence(history,type));
                ownerFacts.put("priorOwnerContext",collectiveMessages(history,type,material,List.of()));
                var candidate=agents.execute(adapter,x.story(),config.service(),ctx.contextId(),Map.of("task",ctx.taskId(),"previousRevision",material,
                    "feedback",feedback,"context",ctx.contextId().toString()),dependencyContent(history,type),locks(history,type),
                    pin.revision(),pin.sha256(),withCorrection(x,ownerFacts),ctx.story(),round.issues(),SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),type,activation));
                Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,candidate.content(),policy.owner()));
                meta.putAll(inferenceMeta(candidate,policy.owner()));meta.put("collectivePolicy",policy.canonical());
                meta.put("collectiveBaseSha256",Workflow.hash(material));meta.put("producerTaskId",round.producer().taskId());
                meta.put("peerReviewTaskIds",round.reviews().stream().map(Work::taskId).toList());meta.put("issues",round.issues());
                meta.put("integrationRound",round.integrations()+1);
                return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),meta);
            }
            case "agent.review":{
                String material=value(in,"artifact");evidence.validation(history,"requirements",material);
                var ctx=reviewContext(history);var pin=modelPins.get(n.role());if(pin==null)throw blocked();
                // Reuse only an exact opinion, under the same role, pinned model and pinned knowledge context.
                var prior=BpmnPeerReview.latest(mapper,evidence,history,material).get(n.role());
                if(prior!=null){
                    var m=evidence.meta(prior);
                    if(pin.revision().equals(m.path("modelRevision").asText())&&pin.sha256().equals(m.path("modelSha256").asText())&&
                        ctx.contextId().toString().equals(m.path("contextId").asText())&&agents.roleHash(n.role()).equals(m.path("roleSha256").asText())){
                        Map<String,Object> meta=new LinkedHashMap<>(decodeOpinionMeta(prior));
                        meta.remove("agentRetryHistory");
                        meta.put("reusedOpinionTaskId",prior.taskId());
                        return result(Map.of("opinion",prior.result().get("opinion")),meta);
                    }
                }
                var exchange=BpmnPeerReview.exchange(mapper,evidence,history,material,n.role());
                var answer=agents.advise(n.role(),x.story(),config.service(),ctx.contextId(),material,ctx.story(),pin.revision(),pin.sha256(),"",exchange,SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),"requirements",activation));
                Map<String,Object> meta=new LinkedHashMap<>(artifactMeta("requirements",material,n.role()));
                meta.putAll(inferenceMeta(answer,n.role()));meta.put("opinionSha256",answer.sha256());
                meta.put("receivedOpinionTaskIds",exchange.stream().map(row->row.get("taskId")).filter(Objects::nonNull).distinct().toList());
                return result(Map.of("opinion",answer.content()),meta);
            }
            case "review.plan":{
                String material=value(in,"artifact");evidence.validation(history,type,material);
                var reviews=BpmnPeerReview.requireBoth(mapper,evidence,history,material);
                var producer=history.get(evidence.currentIndex(history,type,material));
                var findings=BpmnPeerReview.actionable(mapper,evidence,reviews,material,locks(history,type));
                boolean integrate=BpmnPeerReview.mayIntegrate(producer,evidence)&&!findings.isEmpty();
                return result(Map.of("reviewAction",integrate?"INTEGRATE":"HUMAN"),Map.of("artifactType",type,"artifactSha256",Workflow.hash(material),
                    "reviewTaskIds",reviews.values().stream().map(Work::taskId).toList(),"actionable",findings.size(),"boundedIntegration",true));
            }
            case "agent.integrate":{
                String material=value(in,"artifact");evidence.validation(history,type,material);
                var producer=history.get(evidence.currentIndex(history,type,material));
                if(!BpmnPeerReview.mayIntegrate(producer,evidence))throw blocked();
                var reviews=BpmnPeerReview.requireBoth(mapper,evidence,history,material);
                var locks=locks(history,type);
                var findings=BpmnPeerReview.actionable(mapper,evidence,reviews,material,locks);
                if(findings.isEmpty())throw blocked();
                var ctx=reviewContext(history);tracker.verifyTask(x.run(),ctx.taskId(),"analyst",type);
                var pin=modelPins.get("analyst");if(pin==null)throw blocked();
                String raw=mapper.createObjectNode().put("schemaVersion","sdd-review-1").set("remarks",mapper.valueToTree(findings)).toString();
                String feedback=BpmnReviewFeedback.bind(mapper,raw,material,"team-review","team-review");
                var adapter=new Node(n.activityId(),Kind.AGENT,"analyst","agent.rework",1,Map.of(),Map.of(),
                    "Устрани только обоснованные замечания цифровых архитектора и QA. Не меняй бизнес-смысл без основания. Если замечание спорное, оставь документ без этой правки; человек увидит заключение. Не меняй защищённый человеческий текст.",
                    Map.of("artifactType","requirements"),"EXISTING");
                var candidate=agents.execute(adapter,x.story(),config.service(),ctx.contextId(),Map.of("task",ctx.taskId(),"previousRevision",material,
                    "feedback",feedback,"context",ctx.contextId().toString()),dependencyContent(history,type),locks,pin.revision(),pin.sha256(),withCorrection(x,Map.of()),ctx.story(),null,SharedStoryContext.snapshot(mapper,evidence,history,ctx.contextId(),type,activation));
                Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,candidate.content(),"analyst"));
                meta.putAll(inferenceMeta(candidate,"analyst"));meta.put("peerReviewTaskIds",reviews.values().stream().map(Work::taskId).toList());
                meta.put("peerReviewBaseSha256",Workflow.hash(material));meta.put("actionable",findings.size());
                return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),meta);
            }
            case "agent.execute","agent.rework":{
                verifyAssignment(x,value(in,"task"),n.role(),type);
                if("agent.rework".equals(key)&&BpmnHumanEdit.reference(mapper,value(in,"feedback"))){
                    // The authored BPMN already routes REWORK -> Kaneo -> rework -> validate.
                    // This admitted provider mode applies a real human proposal, not a model result.
                    var applied=BpmnHumanEdit.resolve(mapper,evidence,history,type,value(in,"previousRevision"),
                        value(in,"feedback"),config.humans(),locks(history,type));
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
                    .map(w->w.result().get("story")).filter(String.class::isInstance).map(String.class::cast).findFirst().orElseThrow(BpmnProductService::blocked);
                var facts=new LinkedHashMap<>(factualEvidence(history,type));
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
                var candidate=agents.execute(n,x.story(),config.service(),ctx,in,dependencyContent(history,type),locks(history,type),pin.revision(),pin.sha256(),withCorrection(x,facts),originalStory,null,SharedStoryContext.snapshot(mapper,evidence,history,ctx,type,activation));
                Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,candidate.content(),n.role()));m.put("modelProfile",pin.profile());m.put("modelRevision",candidate.modelRevision());m.put("modelSha256",candidate.modelSha256());m.put("roleSha256",candidate.roleSha256());m.put("contextId",ctx.toString());m.put("inference",candidate.inference());
                if(facts.get("technicalRepair") instanceof TechnicalRepair.Plan repair)
                    m.put("technicalRepair",Map.of("source",repair.hash(),"rules",repair.edits().stream().map(TechnicalRepair.Edit::rule).distinct().toList()));
                return result(Map.of("artifact",candidate.content(),"outcome","COMPLETED"),m);
            }
            case "artifact.validate":return validateArtifact(x,reconcile,false);
            case "approval.plan":{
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
            case "artifact.accept":{
                String material=value(in,"artifact");
                if(!BpmnCollectiveReview.policyOf(n).isBlank())evidence.requireCollectiveFinal(history,type,material,BpmnCollectiveReview.policyOf(n));
                evidence.approved(history,type,material);
                Map<String,Object> m=new LinkedHashMap<>(artifactMeta(type,material,""));m.put("dependencies",evidence.hashes(evidence.dependencies(history,type)));
                return result(Map.of("artifactRevision",material),m);
            }
            case "kaneo.task.publish":{
                String material=value(in,"artifact");evidence.requireAccepted(history,type,material);
                if("code".equals(type))throw blocked(); // PR is the only closure of implementation.
                var stage=assignment(x,value(in,"taskId"),type);
                String revision=tracker.updateStage(x.run(),x.operation(),stage,material,Workflow.hash(material),false,reconcile);
                // Reconciliation first confirms Kaneo, then checks the immutable Git paths before writing.
                var receipt=new LinkedHashMap<String,Object>(artifactMeta(type,material,""));
                receipt.put("kaneoTaskIds",stage.cards());
                receipt.put("stageOnly",stage.cards().isEmpty());
                receipt.put("gitDocument",stage(x.run(),history,type,material));
                return result(Map.of("taskRevision",revision,"resultRef",material),receipt);
            }
            case "kaneo.task.rework":{
                String revision=value(in,"revision");
                if(!revision.matches("[a-f0-9]{40}|[a-f0-9]{64}"))revision=Workflow.hash(revision);
                var stage=assignment(x,value(in,"taskId"),"");
                return result(Map.of("taskRevision",tracker.updateStage(x.run(),x.operation(),stage,value(in,"feedback"),revision,true,reconcile)),
                    Map.of("kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty()));
            }
            case "git.checkout":{
                var accepted=evidence.accepted(history);
                for(String required:Set.of("requirements","implementation-plan","architecture","architecture-model","api","test-plan","contract-tests")){
                    var artifact=accepted.get(required);if(artifact==null)throw blocked();
                    evidence.requireAccepted(history,required,artifact.content());
                }
                var specs=openSpec(x);
                var validation=BpmnOpenSpecCli.admitted().validate(x.run(),specs);
                var checkout=git.prepareOpenSpec(x.run(),x.operation(),value(in,"baseSha"),specs,reconcile);
                Map<String,String> digests=new TreeMap<>();specs.forEach((path,content)->digests.put(path,Workflow.hash(content)));
                return result(Map.of("repoRef",checkout.repository(),"branch",checkout.branch(),"headSha",checkout.headSha()),
                    Map.of("openSpecChange",BpmnOpenSpec.changeId(x.run()),"openSpecFiles",digests,"openSpecCommit",checkout.headSha(),
                    "openSpecValidation",validation,"openSpecPath","https://github.com/"+checkout.repository()+"/tree/"+checkout.headSha()+"/"+BpmnOpenSpec.root(x.run())));
            }
            case "git.commit":{
                String changes=value(in,"changes"),tests=value(in,"tests");
                evidence.requireAccepted(history,"code",changes);evidence.requireAccepted(history,"automated-tests",tests);
                var specs=requireOpenSpec(x,value(in,"baseSha"));
                String sha=(reconcile||resume&&!git.atBase(x.run(),value(in,"branch"),value(in,"baseSha")))?git.reconcileCommit(x.run(),x.operation(),value(in,"branch"),value(in,"baseSha"),changes,tests):git.commit(x.run(),x.operation(),value(in,"branch"),value(in,"baseSha"),changes,tests);
                git.verifyOpenSpec(sha,specs);
                return result(Map.of("headSha",sha),Map.of("codeSha256",Workflow.hash(changes),"testsSha256",Workflow.hash(tests),"openSpecChange",BpmnOpenSpec.changeId(x.run())));
            }
            case "git.pr.upsert":{
                String prTask=assignment(x,value(in,"taskId"),"code").prReference(x.story());
                if("REQUIRED".equals(n.settings().get("checkedCommit"))){
                    String sha=value(in,"headSha");
                    Work commit=verifiedCommit(history,sha);
                    Work tested=history.stream().filter(w->"COMPLETE".equals(w.state())&&"sandbox.test".equals(w.operation())&&
                        sha.equals(evidence.meta(w).path("commitSha").asText())).reduce((a,b)->b).orElseThrow(BpmnProductService::blocked);
                    var receipt=evidence.meta(tested).path("receipt");
                    if(!"PASS".equals(tested.result().get("verdict"))||!"PASS".equals(receipt.path("status").asText())||
                        !sha.equals(receipt.path("commitSha").asText())||!x.run().toString().equals(receipt.path("runId").asText())||
                        !Objects.equals(tested.result().get("receipt"),receipt.path("receiptId").asText()))throw blocked();
                    var pr=git.upsertChecked(x.run(),prTask,value(in,"branch"),sha,
                        evidence.meta(commit).path("codeSha256").asText(),evidence.meta(commit).path("testsSha256").asText(),receipt.path("receiptId").asText(),reconcile);
                    return result(Map.of("prRef",Integer.toString(pr.number()),"headSha",pr.headSha()),
                        Map.of("url",pr.url(),"headSha",pr.headSha(),"verifiedReceipt",receipt.path("receiptId").asText(),"ownerRole","developer"));
                }
                var pr=reconcile?git.reconcilePull(x.run(),prTask,value(in,"branch"),value(in,"headSha")):git.upsert(x.run(),prTask,value(in,"branch"),value(in,"headSha"));
                return result(Map.of("prRef",Integer.toString(pr.number()),"headSha",pr.headSha()),Map.of("url",pr.url(),"headSha",pr.headSha()));
            }
            case "sandbox.test":{
                String sha=value(in,"artifact");
                if("REQUIRED".equals(n.settings().get("commitFirst")))verifiedCommit(history,sha);
                else if(history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"git.pr.upsert".equals(w.operation())&&sha.equals(w.result().get("headSha"))))throw blocked();
                String snapshot=Workflow.hash(x.run()+"|"+sha);
                requireOpenSpec(x,sha);
                var exactFiles=git.readFiles(sha);
                var modules=BuildModules.parse((activation==null?projectMemory:activation.policy()).get("buildModules"));
                var proofs=BuildModules.run(modules,new BuildModules.Unit(sha,exactFiles),
                    config.sandboxImageId()+"|"+config.admissionPolicySha256()+"|"+resource(),this::readModule,(module,unit,digest)->{
                        UUID root=BpmnProductRuntimeSupport.operationId(x.run(),"module|"+digest);
                        String prior=effects.last(root,"MODULE_ID");
                        UUID moduleKey=prior.isEmpty()?root:UUID.fromString(prior);
                        if(resume)moduleKey=sandbox.next(root,moduleKey,x.run(),digest);
                        if(!reconcile)effects.append(root,"MODULE_ID",moduleKey.toString());
                        BpmnSandboxExecutor.Evidence proof;
                        try{proof=sandbox.reconcile(moduleKey,x.run(),digest,unit.commit(),unit.files());}
                        catch(ApiError missing){
                            if(reconcile||!"tool-http-404".equals(missing.code()))throw missing;
                            proof=sandbox.execute(moduleKey,x.run(),digest,unit.commit(),unit.files(),false,resource());
                        }
                        return new BuildModules.Proof(module.name(),digest,proof.receiptId(),proof.status());
                    });
                if(!proofs.isEmpty()&&!"PASS".equals(proofs.getLast().status()))
                    return result(Map.of("receipt",proofs.getLast().receiptId(),"verdict","FAIL"),
                        Map.of("commitSha",sha,"modules",proofs,"failedModule",proofs.getLast().name()));
                String latest=effects.last(x.operation(),"SANDBOX_ID");
                UUID sandboxKey=latest.isEmpty()?x.operation():UUID.fromString(latest);
                if(resume)sandboxKey=sandbox.next(x.operation(),sandboxKey,x.run(),snapshot);
                if(!reconcile)effects.append(x.operation(),"SANDBOX_ID",sandboxKey.toString());
                var checked=reconcile?sandbox.reconcile(sandboxKey,x.run(),snapshot,sha,exactFiles)
                    :sandbox.execute(sandboxKey,x.run(),snapshot,sha,exactFiles,false,resource());
                effects.append(sandboxKey,"VERIFIED",checked.status());
                var resultMeta=new LinkedHashMap<String,Object>();
                resultMeta.put("commitSha",sha);resultMeta.put("receipt",checked);
                if(!proofs.isEmpty())resultMeta.put("modules",proofs);
                if(exactFiles.containsKey(BpmnGitHubExecutor.UI_TEST)){
                    resultMeta.put("browserSuite",BpmnGitHubExecutor.UI_TEST);
                    if("PASS".equals(checked.status())){
                        resultMeta.put("verifiedWidths",List.of(360,1280));
                        resultMeta.put("verifiedCases",json(exactFiles.get(BpmnGitHubExecutor.UI_TEST)).path("cases").findValuesAsText("id"));
                    }
                }
                return result(Map.of("receipt",checked.receiptId(),"verdict",checked.status()),resultMeta);
            }
            case "git.pr.await":{
                String pr=value(in,"prRef"),sha=value(in,"headSha");
                var reviewed=git.review(x.run(),Integer.parseInt(pr),sha);
                if("WAITING".equals(reviewed.decision()))return new Result(Map.of(),Map.of("waiting",reviewed.feedback()),true);
                if("APPROVE".equals(reviewed.decision())&&history.stream().noneMatch(w->"COMPLETE".equals(w.state())&&"sandbox.test".equals(w.operation())&&sha.equals(evidence.meta(w).path("commitSha").asText())&&"PASS".equals(w.result().get("verdict"))))throw blocked();
                return result(Map.of("decision",reviewed.decision(),"feedback",reviewed.feedback()),Map.of("commitSha",sha,"acceptanceMode",config.github().acceptance().name()));
            }
            case "kaneo.task.completePr":{
                String pr=value(in,"prRef"),sha=value(in,"headSha");evidence.prAccepted(history,pr,sha);
                var latest=git.review(x.run(),Integer.parseInt(pr),sha);if(!"APPROVE".equals(latest.decision()))throw blocked();
                var stage=assignment(x,value(in,"taskId"),"code");
                String accepted="PR "+pr+" · "+sha+" · "+config.github().acceptance().name();
                String rev=tracker.updateStage(x.run(),x.operation(),stage,accepted,Workflow.hash(accepted),false,reconcile);
                var code=evidence.accepted(history).get("code");if(code==null)throw blocked();
                return result(Map.of("taskRevision",rev,"resultRef",accepted),Map.of("commitSha",sha,"artifactType","code","artifactSha256",code.sha256(),
                    "kaneoTaskIds",stage.cards(),"stageOnly",stage.cards().isEmpty(),"gitDocument",stage(x.run(),history,"code",code.content())));
            }
            case "product.ready":{
                evidence.completeProduct(history);
                return result(Map.of("package","Подтверждённые артефакты и PR проекта "+config.service(),"verdict","READY"),Map.of("scope","RELEASE_PREPARATION_ONLY","acceptanceMode",config.github().acceptance().name()));
            }
            default:throw ApiError.invalid("bpmn-operation-not-admitted");
        }
    }
    private static ApiError blocked(){return new ApiError(HttpStatus.CONFLICT,"bpmn-evidence-required");}
    public Result human(Context x,Access.Identity actor,String artifact,String decision,String feedback){
        return human(x,actor,artifact,decision,feedback,Map.of());
    }
    Result human(Context x,Access.Identity actor,String artifact,String decision,String feedback,Map<String,String> targets){
        Node n=x.node();String type=n.settings().getOrDefault("artifactType","");
        if(n.kind()!=Kind.HUMAN||!actor.id().equals(config.humans().get(n.role())))throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        actor.require("approve:"+n.role());var in=x.input();var history=x.history();
        if("implementation-plan".equals(type)&&!artifact.isBlank()&&
            ("APPROVE".equals(decision)||"human.produce".equals(n.operationKey())||"human.rework".equals(n.operationKey())))
            PlanTasks.read(json(artifact));
        if("human.work".equals(n.operationKey()))throw ApiError.invalid("bpmn-untyped-human-work");
        if("human.produce".equals(n.operationKey())||"human.rework".equals(n.operationKey())){
            if(!type.equals(evidence.artifactType(artifact)))throw blocked();
            BpmnArtifactProtection.verify(json(artifact),locks(history,type));
            return result(Map.of("artifact",artifact,"outcome","COMPLETED"),artifactMeta(type,artifact,n.role()));
        }
        if(!Set.of("APPROVE","REWORK","REJECT").contains(decision)||BpmnHumanEdit.reference(mapper,feedback))
            throw ApiError.invalid("bpmn-human-decision");
        String before=value(in,"artifact");
        if(!type.equals(evidence.artifactType(before)))throw blocked();
        if("implementation-plan".equals(type)&&artifact.isBlank()&&"APPROVE".equals(decision))PlanTasks.read(json(before));
        List<Map<String,String>> handoffs=List.of();
        if("APPROVE".equals(decision)&&feedback.startsWith(StageHandoff.PREFIX)){
            String policy=BpmnCollectiveReview.policyOf(n);
            if(!"human.review".equals(n.operationKey())||!before.equals(artifact)||policy.isBlank()||
                !n.role().equals(BpmnCollectiveReview.policy(policy).owner()))throw StageHandoff.invalid();
            evidence.requireCollectiveFinal(history,type,before,policy);
            Work plan=history.stream().filter(w->"COMPLETE".equals(w.state())&&"collective.plan".equals(w.operation())&&
                type.equals(evidence.type(w))).reduce((a,b)->b).orElseThrow(StageHandoff::invalid);
            handoffs=StageHandoff.resolve(mapper,plan,before,feedback,targets,actor.id());
            feedback="Итоговые решения по замечаниям: "+handoffs.size();
        }else if("APPROVE".equals(decision)&&!BpmnCollectiveReview.policyOf(n).isBlank()&&
            BpmnCollectiveReview.pending(evidence,history,type,before))throw ApiError.invalid("bpmn-decision-required");
        boolean reviewerEdit="human.decide".equals(n.operationKey())&&!artifact.isBlank()&&!artifact.equals(before);
        if(reviewerEdit){
            // Only the v2 scoped artifact decision can submit an exact human-authored amendment.
            // It is a return for revalidation, not APPROVE on the old or the unvalidated new material.
            String scope=n.settings().getOrDefault("approvalScope","");
            if(!Set.of("APPROVE","REWORK").contains(decision)||scope.isBlank()||feedback.length()>1000||
                feedback.stripLeading().startsWith("{\"schemaVersion\":\"sdd-review-1\""))
                throw ApiError.invalid("bpmn-human-edit-requires-rework");
            evidence.validation(history,type,before);
            var proposal=BpmnHumanEdit.prepare(mapper,before,artifact,n.role(),actor.id(),feedback,locks(history,type));
            Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,before,n.role()));
            meta.putAll(new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,before,scope));
            meta.put("humanEditProposal",proposal);
            // The graph uses REWORK to apply and validate the material. This is NOT a second human decision:
            // an explicit APPROVE of the edited document becomes effective only after exact readback and PASS.
            if("APPROVE".equals(decision)){
                meta.put("humanEditApprovalIntent",true);
                meta.put("humanEditApproval",new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,proposal.artifact(),scope));
            }
            return result(Map.of("decision","REWORK","feedback",BpmnHumanEdit.reference(mapper,proposal)),meta);
        }
        if(!"APPROVE".equals(decision)&&feedback.isBlank())throw ApiError.invalid("bpmn-human-decision");
        if("human.review".equals(n.operationKey())){
            evidence.currentIndex(history,type,before);
            if(artifact.isBlank())artifact=before;
            if("APPROVE".equals(decision)&&before.equals(artifact)){
                for(int i=history.size()-1;i>=0;i--){
                    var check=history.get(i);
                    if("artifact.validate".equals(check.operation())&&"COMPLETE".equals(check.state())&&before.equals(check.inputs().get("artifact"))){
                        if("FAIL".equals(check.result().get("verdict")))throw ApiError.invalid("bpmn-validation-failed");
                        break;
                    }
                }
            }
            if(!type.equals(evidence.artifactType(artifact)))throw blocked();
            BpmnArtifactProtection.edited(json(before),json(artifact),locks(history,type));
            String boundFeedback=BpmnReviewFeedback.bind(mapper,feedback,artifact,n.role(),actor.id());
            Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,artifact,n.role()));
            if(!handoffs.isEmpty())meta.put("stageHandoffs",handoffs);
            String scope=n.settings().getOrDefault("approvalScope","");
            if(!scope.isBlank()){
                meta.putAll(new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,artifact,scope));
                meta.put("reviewIntent",decision);
            }
            return result(Map.of("artifact",artifact,"decision",decision,"feedback",boundFeedback),meta);
        }
        if(!"human.decide".equals(n.operationKey())||!artifact.isBlank()&&!artifact.equals(before))throw blocked();
        if("APPROVE".equals(decision))evidence.validation(history,type,before);
        String boundFeedback=BpmnReviewFeedback.bind(mapper,feedback,before,n.role(),actor.id());
        Map<String,Object> meta=new LinkedHashMap<>(artifactMeta(type,before,n.role()));
        String scope=n.settings().getOrDefault("approvalScope","");
        if(!scope.isBlank())meta.putAll(new BpmnReviewPlan(mapper,evidence).decisionMeta(history,type,before,scope));
        return result(Map.of("decision",decision,"feedback",boundFeedback),meta);
    }
}
