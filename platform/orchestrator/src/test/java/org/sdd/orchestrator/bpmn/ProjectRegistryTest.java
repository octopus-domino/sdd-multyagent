package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectRegistryTest {
    private static final String BROWSER="2876975ac578a7402774a71d7b9f6bd32f8eeab39b102691b9d5007fb1b94f9e";
    private static final String SPECTRAL="d10fe5dcd03c42da2691de723f34b16b9ecd438d7e625e1205388c2c0321c5a1";
    private final ObjectMapper json=new ObjectMapper();
    private final UUID publication=UUID.randomUUID();
    BpmnProductService product()throws Exception{return product("a".repeat(64),null);}
    private BpmnProductService product(String policy,String previous)throws Exception{
        return product(policy,previous,null);
    }
    private BpmnProductService product(String policy,String previous,String gatewaySha)throws Exception{
        return product(policy,previous,gatewaySha,mock(LocalJsonClient.class));
    }
    BpmnProductService product(String policy,String previous,String gatewaySha,LocalJsonClient client)throws Exception{
        var humans=new HashMap<String,String>();
        var clients=new ArrayList<Access.Client>();
        var profiles=new HashMap<String,String>();
        for(String role:List.of("analyst","architect","lead","developer","qa","sdet","devops","operations","product","peer","security")){
            humans.put(role,role+"-reviewer");
            clients.add(new Access.Client(role+"-reviewer",UUID.randomUUID().toString(),"demo",Set.of("approve:"+role)));
            profiles.put(role,"reasoning");
        }
        String endpoint="http://127.0.0.1:8088";
        var settings=new OrchestratorSettings("demo",endpoint,"k".repeat(32),endpoint,"g".repeat(32),"lexical",8192,150,profiles,
            false,endpoint,"e".repeat(32),"v".repeat(32),policy);
        var board=new KaneoTaskExecutor.Config("team","calc","todo","todo","done",humans);
        var git=new BpmnGitHubExecutor.Config("org/calc",11,"main","b".repeat(40),Set.of("reviewer"),BpmnGitHubExecutor.Acceptance.REVIEW);
        var pins=new HashMap<String,BpmnProductService.ModelPin>();
        if(gatewaySha!=null)RoleRegistry.passports().keySet().stream().filter(k->!k.equals("frontend"))
            .forEach(k->pins.put(k,new BpmnProductService.ModelPin("reasoning","codex-cli-0.170.0-pilot1",gatewaySha)));
        var cfg=new BpmnProductService.Config("demo","team","calc","calculator","calculatorpilot",
            gatewaySha==null?"r1":null,gatewaySha==null?"a".repeat(64):null,"sha256:"+((policy.equals(SPECTRAL)||policy.equals(BpmnProductService.OBJECT_POLICY))?BROWSER:policy),
            board,git,humans,policy,true,gatewaySha==null?null:pins);
        return new BpmnProductService(settings,new Access.Settings(clients),client,json,mock(KaneoStoryProvider.class),
            previous==null?json.writeValueAsString(cfg):((com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(cfg)).put(policy.equals(BpmnProductService.SNAPSHOT_POLICY)?"snapshotUpgradeFrom":"browserUpgradeFrom",previous).toString(),"K".repeat(32),"G".repeat(32),"S".repeat(32));
    }
    @Test void recoveryAcceptsOnlyMatchingPredecessorWithSameModelAndLineEndings()throws Exception{
        var transport=json.readTree(getClass().getResourceAsStream("/practice/snapshot-transport.json"));
        for(int i=0;i<2;i++){
            String suffix="|"+transport.path("gateway").get(i).asText()+"|"+transport.path("protocol").get(i).asText()+"|codex-cli-0.170.0-pilot1|";
            String next=org.sdd.orchestrator.Workflow.hash(transport.path("adapter").get(i).asText()+suffix);
            String old=org.sdd.orchestrator.Workflow.hash(transport.path("beforeRecoveryAdapter").get(i).asText()+suffix);
            var before=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,old);
            var after=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,next);
            var saved=new ProjectRegistry.Snapshot(null,0,new ProjectRegistry(null,json,before).defaults(publication),
                "commit",before.profile(),"xml",before.defaults().sandboxImageId(),BpmnProductService.SNAPSHOT_POLICY,8192,Map.of(),Map.of());
            assertTrue(after.matches("team",before.profile()));
            assertTrue(after.checkpointTransports().contains(old));
            String diagnostics=Workflow.hash(transport.path("beforeBoundedAdapter").get(i).asText()+suffix);
            var active8=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,diagnostics);
            assertTrue(after.checkpointTransports().contains(diagnostics));
            assertTrue(after.matches("team",active8.profile()));
            assertFalse(active8.matches("team",after.profile()));
            assertFalse(after.checkpointTransports().contains(Workflow.hash(transport.path("beforeBoundedAdapter").get(1-i).asText()+suffix)));
            String artifact=Workflow.hash(transport.path("beforeDiagnosticsAdapter").get(i).asText()+suffix);
            var active=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,artifact);
            var running=new ProjectRegistry.Snapshot(null,0,new ProjectRegistry(null,json,active).defaults(publication),
                "commit",active.profile(),"xml",active.defaults().sandboxImageId(),BpmnProductService.SNAPSHOT_POLICY,8192,Map.of(),Map.of());
            assertTrue(after.checkpointTransports().contains(artifact));
            assertTrue(after.matches("team",active.profile()));
            assertEquals(after.pins(),after.runSettings(running).models());
            assertEquals(active.pins(),running.settings().models());
            assertFalse(active.matches("team",after.profile()));
            assertFalse(after.checkpointTransports().contains(Workflow.hash(transport.path("beforeDiagnosticsAdapter").get(1-i).asText()+suffix)));
            String recovery=org.sdd.orchestrator.Workflow.hash(transport.path("beforeArtifactAdapter").get(i).asText()+suffix);
            assertTrue(after.checkpointTransports().contains(recovery));
            assertTrue(after.matches("team",product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,recovery).profile()));
            assertEquals(after.pins(),after.runSettings(saved).models());
            assertEquals(before.pins(),saved.settings().models());
            assertTrue(ProductAdmission.snapshotPredecessors(next,"other").isEmpty());
            assertFalse(before.matches("team",after.profile()));
        }
    }
    @Test void snapshotSwitchPreservesPinnedProjectAndRejectsAnotherModel()throws Exception{
        String old="32b6387e749f8d65e0077bb915abaf94be030b7e6b53994a9a719d0e0d89d93e";
        String current="53224b20e56a70cbafd98f58b0f4d4531366a26a77772b4a641251f1d18e3613";
        String newer="ef3ab958c7968e99723fccc625b996edcd919c126593e72f0f2f2f95121bc6d0";
        var timed=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,newer);
        assertEquals(Set.of(current),timed.checkpointTransports());
        assertTrue(ProductAdmission.snapshotPredecessors(newer,"different").isEmpty());
        String fixed="fb5192543464adf160b9f6d559325287a27dae4f7d7e0944882c56b35164cfdb";
        var recovered=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,fixed);
        assertEquals(Set.of(current,newer),recovered.checkpointTransports());
        assertTrue(recovered.matches("team",timed.profile()));
        assertFalse(timed.matches("team",recovered.profile()));
        var saved=new ProjectRegistry.Snapshot(null,0,new ProjectRegistry(null,json,timed).defaults(publication),
            "commit",timed.profile(),"xml",timed.defaults().sandboxImageId(),BpmnProductService.SNAPSHOT_POLICY,8192,Map.of(),Map.of());
        assertEquals(recovered.pins(),recovered.runSettings(saved).models());
        assertEquals(timed.pins(),saved.settings().models());
        assertThrows(IllegalArgumentException.class,()->BpmnProductService.previousTransports(fixed,"other"));
        var windows=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,
            "8bbd1fb9462f94070aafddef70afc08cfa2875df0833e3102184e9e1bc42f8f6");
        assertTrue(windows.checkpointTransports().contains("7c5b612b4f281c80873dcdcc4869d3acec2c2fd960cec4f9646666fcaceefc7d"));
        assertFalse(windows.matches("team",timed.profile()));
        var prior=product(BpmnProductService.OBJECT_POLICY,null,old);
        var upgraded=product(BpmnProductService.SNAPSHOT_POLICY,"sha256:"+BROWSER,current);
        assertTrue(timed.matches("team",upgraded.profile()));
        assertTrue(timed.matches("team",prior.profile()));
        assertTrue(recovered.matches("team",prior.profile()));
        assertTrue(recovered.matches("team",upgraded.profile()));
        assertFalse(timed.matches("team",product(BpmnProductService.SNAPSHOT_POLICY,null,"c".repeat(64)).profile()));
        // A pilot installed before aadd54f still has the original MCP adapter pin.
        String mcp="c8a49c6cc736996e3724e759cbe66d52c00f4f1f9ad42a9285da188e4938be90";
        var original=product(BpmnProductService.OBJECT_POLICY,null,mcp);
        var project=new ProjectRegistry(null,json,original).defaults(publication);
        var snapshot=new ProjectRegistry.Snapshot(null,0,project,"commit",original.profile(),"xml",
            original.defaults().sandboxImageId(),BpmnProductService.OBJECT_POLICY,8192,Map.of(),Map.of());
        assertTrue(upgraded.matches("team",original.profile()));
        assertEquals(upgraded.pins(),upgraded.runSettings(snapshot).models());
        assertEquals(original.pins(),snapshot.settings().models());
        assertTrue(upgraded.matches("team",product(SPECTRAL,null,"ec36c878b60d00f77d7d20d9b3649a35e4eb76265aa95d0295eb8dc65f314ec0").profile()));
        assertThrows(IllegalArgumentException.class,()->BpmnProductService.previousTransports(mcp,""));
        assertTrue(upgraded.matches("team",prior.profile()));
        assertFalse(upgraded.matches("team",product(BpmnProductService.OBJECT_POLICY,null,"f".repeat(64)).profile()));
        assertTrue(BpmnProductService.acceptsPredecessor(BpmnProductService.SNAPSHOT_POLICY,BpmnProductService.OBJECT_POLICY));
        assertThrows(IllegalArgumentException.class,()->BpmnProductService.previousTransports(current,"other"));
    }
    @Test void launchUsesImmutableProjectRolesAndNoServiceSecrets()throws Exception{
        var root=product();
        var original=new ProjectRegistry(null,json,root).defaults(publication);
        var next=new ProjectRegistry.Settings("Orders","orders","orderpilot",publication,original.kaneo(),original.github(),
            original.models(),Map.of("analyst","Verify cancellation conditions"));
        String serialized=json.writeValueAsString(next);
        assertFalse(serialized.contains("G".repeat(32)));
        var local=root.forProject(json.readValue(serialized,ProjectRegistry.Settings.class));
        assertEquals("orders",local.defaults().service());
        assertEquals(root.rolePassports(),local.rolePassports());
        assertEquals("Verify cancellation conditions",next.effective().focus().get("analyst"));
        assertFalse(next.effective().practice().purpose().contains("Калькулятор"));
        assertFalse(root.rolePassports().toString().contains("Verify cancellation conditions"));
        assertEquals("calculator",root.defaults().service());
        assertEquals(root.assignments(),local.assignments());
        assertEquals(root.rolePassports(),root.forProject(original).rolePassports());
    }
    @Test void rejectsCrossProjectAndPlatformTargetsBeforeNetworkAccess()throws Exception{
        var base=product().defaults();
        assertThrows(ApiError.class,()->ProjectRegistry.validateTarget("org/calc","orders","orders",base));
        assertThrows(ApiError.class,()->ProjectRegistry.validateTarget("octopus-domino/sdd-multyagent","orders","orders",base));
        assertThrows(ApiError.class,()->ProjectRegistry.validateTarget("../calc","orders","orders",base));
        assertThrows(ApiError.class,()->ProjectRegistry.validateTarget("org/demo","../bad","orders",base));
        assertDoesNotThrow(()->ProjectRegistry.validateTarget("org/demo","orders","orders",base));
    }
    @Test void passportRejectsTheSpecificFieldWithoutEchoingSubmittedData()throws Exception{
        var root=product();
        var registry=new ProjectRegistry(null,json,root);
        var body=json.createObjectNode().put("name","CALC7").put("service","calculator")
            .put("query","calculatorpilot").put("projectId","calc").put("repository","org/calc")
            .put("branch","main").put("openStatus","todo").put("reworkStatus","todo")
            .put("doneStatus","done").put("reviewers","reviewer");
        var people=body.putObject("assignees");
        root.defaults().kaneo().assignees().forEach(people::put);
        var profiles=body.putObject("profiles");
        root.pins().forEach((role,pin)->profiles.put(role,pin.profile()));
        body.putObject("focus");
        var memory=body.putObject("memory").put("contextMode","COMPACT").put("strategy","OBJECT").put("mcpReads","16");
        java.util.function.Supplier<String> reason=()->assertThrows(ApiError.class,()->registry.prepare("team",publication,body)).code();
        body.put("projectId","prior");
        assertEquals("passport-projectId-bound",reason.get());
        body.put("projectId","calc").put("service","wrong");
        assertEquals("passport-service-bound",reason.get());
        body.put("service","calculator");
        people.put("analyst","private value");
        assertEquals("passport-assignees-identifier-analyst",reason.get());
        people.put("analyst","user");
        profiles.put("developer","missing");
        assertEquals("passport-profiles-unavailable-developer",reason.get());
        profiles.put("developer","reasoning");
        body.put("doneStatus","todo");
        assertEquals("passport-doneStatus-open",reason.get());
        body.put("doneStatus","done");
        memory.put("mcpReads","99");
        assertEquals("passport-mcpReads-policy",reason.get());
        memory.put("mcpReads","16").put("privateValue","hidden");
        assertEquals("passport-memory-unknown",reason.get());
        memory.remove("privateValue");
        var live=mock(BpmnProductService.class);
        var isolated=spy(root);
        doReturn(live).when(isolated).forProject(any());
        var saved=new ProjectRegistry(null,json,isolated).prepare("team",publication,body);
        assertEquals("OBJECT",saved.memory().get("strategy"));
        verify(live).verifyTarget();
    }
    @Test void identifiesTheRejectedBoardColumn(){
        var columns=Map.of("todo",false,"done",true);
        assertEquals("passport-doneStatus-final",assertThrows(ApiError.class,
            ()->KaneoTaskExecutor.checkColumn(columns,"doneStatus","todo",true)).code());
        assertEquals("passport-reworkStatus-absent",assertThrows(ApiError.class,
            ()->KaneoTaskExecutor.checkColumn(columns,"reworkStatus","missing",false)).code());
        assertEquals("passport-openStatus-active",assertThrows(ApiError.class,
            ()->KaneoTaskExecutor.checkColumn(columns,"openStatus","done",false)).code());
    }
    @Test void operatorCannotInjectCredentialsOrReplaceInfrastructure()throws Exception{
        var registry=new ProjectRegistry(null,json,product());
        for(String field:List.of("token","gatewayEndpoint","sandboxImageId","humans","modelPins","baseSha","acceptance")){
            var body=json.createObjectNode().put(field,"bad");
            assertEquals("unknown-field",assertThrows(ApiError.class,()->registry.prepare("team",publication,body)).code());
        }
    }
    @Test void memoryAdapterPreservesRunningSnapshotWithoutAcceptingOtherModels()throws Exception{
        for(var pair:Map.of(
            "ec36c878b60d00f77d7d20d9b3649a35e4eb76265aa95d0295eb8dc65f314ec0","c8a49c6cc736996e3724e759cbe66d52c00f4f1f9ad42a9285da188e4938be90",
            "1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb","2c41453b82e4c0814fc67d5952c1301297e6fd3b65f2387f877031a1e01aa2e8").entrySet()){
            var old=product(SPECTRAL,null,pair.getKey());
            var upgraded=product(BpmnProductService.OBJECT_POLICY,null,pair.getValue());
            var original=new ProjectRegistry(null,json,old).defaults(publication);
            var snapshot=new ProjectRegistry.Snapshot(null,0,original,"commit",old.profile(),"xml",old.defaults().sandboxImageId(),SPECTRAL,8192,Map.of(),Map.of());
            assertTrue(upgraded.matches("team",old.profile()));
            assertFalse(upgraded.matches("other",old.profile()));
            assertFalse(upgraded.matches("team",product(SPECTRAL,null,"a".repeat(64)).profile()));
            assertEquals(upgraded.pins(),upgraded.forRun(upgraded.runSettings(snapshot),null,null).pins());
            assertEquals(upgraded.pins(),upgraded.integrationSettings("models",snapshot).models());
            assertSame(original,upgraded.integrationSettings("kaneo",snapshot));
            assertEquals(old.pins(),snapshot.settings().models());
        }
    }
    @Test void onlyExactOldValidatorCanSupplyAcceptedPredecessors()throws Exception{
        var next=BpmnProductService.OBJECT_POLICY;
        var prior=product(SPECTRAL,null);
        var upgraded=product(next,null);
        assertTrue(upgraded.matches("team",prior.profile()));
        assertTrue(BpmnProductService.acceptsPredecessor(next,SPECTRAL));
        assertFalse(BpmnProductService.acceptsPredecessor(SPECTRAL,next));
        assertFalse(BpmnProductService.acceptsPredecessor(next,"b".repeat(64)));
    }
    @Test void modelDriftStopsExecution()throws Exception{
        var root=product();
        var pins=new HashMap<>(root.pins());
        pins.put("qa",new BpmnProductService.ModelPin("reasoning","changed","b".repeat(64)));
        var changed=new ProjectRegistry.Settings("Calc","calculator","calc",publication,root.defaults().kaneo(),root.defaults().github(),pins,Map.of());
        assertThrows(ApiError.class,()->root.forProject(changed));
    }
    @Test void spectralUpgradeAcceptsOnlyMatchingPriorConfiguration()throws Exception{
        String pin="1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb";
        var prior=product(BROWSER,null,pin);
        var upgraded=product(SPECTRAL,null,pin);
        assertTrue(upgraded.matches("team",prior.profile()));
        assertFalse(prior.matches("team",upgraded.profile()));
        assertFalse(upgraded.matches("team",product(BROWSER,null,"f".repeat(64)).profile()));
        assertFalse(upgraded.matches("team",product("a".repeat(64),null,pin).profile()));
    }
    @Test void peerRetirementAdmitsOnlyExactFocusedPredecessors()throws Exception{
        for(String policy:List.of(BROWSER,SPECTRAL,BpmnProductService.OBJECT_POLICY,BpmnProductService.SNAPSHOT_POLICY)){
            var current=json.createObjectNode().put("admissionPolicySha256",policy)
                .put("artifactControlsSha256",BpmnArtifactPolicy.current().digest())
                .put("teamContractSha256","current").put("frontendContractSha256","current")
                .put("projectId","CALC8");
            current.putArray("roleContracts").addObject().put("role","developer").put("contractSha256","current");
            var accepted=ProductAdmission.admittedProfiles(json,current,null);
            boolean focused=policy.equals(BpmnProductService.OBJECT_POLICY)||policy.equals(BpmnProductService.SNAPSHOT_POLICY);
            for(String digest:List.of("e423fef784429f55edf4ede4298c0ecd891976617fb877bec1c490782a6cc4fd",
                                      "8945091232a6bb53f15febcafd705eab0718262f26086a7482c4681ee4da9436")){
                var old=current.deepCopy().put("artifactControlsSha256",digest);
                String exact=BpmnProductService.PROFILE+":"+Workflow.hash(json.writeValueAsString(old));
                var overlap=new HashSet<>(ProductAdmission.admittedProfiles(json,old,null));
                overlap.retainAll(accepted);
                assertEquals(focused?Set.of(exact):Set.of(),overlap);
                old.put("projectId","other");
                assertFalse(accepted.contains(BpmnProductService.PROFILE+":"+Workflow.hash(json.writeValueAsString(old))));
            }
        }
    }
    @Test void browserProtocolTransitionPreservesReceiptAndUsesCurrentGateway()throws Exception{
        for(String policy:List.of(BROWSER,SPECTRAL))verifyBrowserTransition(policy);
    }
    private void verifyBrowserTransition(String policy)throws Exception{
        String oldPolicy="81a2b81bfc3f50a64c3c39fb3df2b7a18c9ed8208c6091c2df8d635e5fb18c77";
        String previous="e845ad268246607b97024dfa89acab40104589a8e46a8d65eaadd6071d58f4cf";
        var old=product(oldPolicy,null,previous);
        var original=new ProjectRegistry(null,json,old).defaults(publication);
        var archived=new HashSet<>(List.of(old.dispatchProfiles().split(",")));
        archived.remove(old.profile());
        assertEquals(2,archived.size());
        for(String current:List.of("1cd8aaf304382c296ce24d4cfc9c8072b64d9da14e99dbc3c305d73cdab36ceb",
                                   "2b98e07a90ab0ac94daca6489973a3f072dba9bccc1f26cf61a3f98130cfb68c")){
            String image=old.defaults().sandboxImageId();
            var upgraded=product(policy,image,current);
            var unverified=product(policy,null,current);
            var different=product(policy,image,"f".repeat(64));
            var changedImage=product(policy,"sha256:"+"c".repeat(64),current);
            for(String profile:archived){
                assertTrue(upgraded.matches("team",profile));
                assertTrue(List.of(upgraded.dispatchProfiles().split(",")).contains(profile));
                assertFalse(upgraded.matches("other",profile));
                assertFalse(unverified.matches("team",profile));
                assertFalse(different.matches("team",profile));
                assertFalse(changedImage.matches("team",profile));
                var snapshot=new ProjectRegistry.Snapshot(null,0,original,"commit",profile,"xml",image,oldPolicy,8192,Map.of(),Map.of());
                var settings=upgraded.runSettings(snapshot);
                assertEquals(upgraded.pins(),upgraded.forRun(settings,null,null).pins());
                assertEquals(previous,snapshot.settings().models().get("lead").sha256());
                assertThrows(ApiError.class,()->upgraded.forProject(original));
                var wrong=new ProjectRegistry.Snapshot(null,0,settings,"commit",profile,"xml",image,oldPolicy,8192,Map.of(),Map.of());
                assertThrows(ApiError.class,()->upgraded.runSettings(wrong));
            }
        }
    }
    @Test void browserUpgradeOnlyAdmitsExactPriorConfiguration()throws Exception{
        var old=product("81a2b81bfc3f50a64c3c39fb3df2b7a18c9ed8208c6091c2df8d635e5fb18c77",null);
        var upgraded=product("b".repeat(64),old.defaults().sandboxImageId());
        assertTrue(upgraded.matches("team",old.profile()));
        assertFalse(upgraded.matches("other",old.profile()));
        assertFalse(upgraded.matches("team",product().profile()));
        assertFalse(product("b".repeat(64),null).matches("team",old.profile()));
    }
    @Test void catalogMatchesExecutionAndContainsOnlyProfessionalResponsibilities()throws Exception{
        var service=product();
        var rows=json.valueToTree(service.rolePassports());
        assertFalse(rows.has("projectRoles"));
        assertEquals(9,rows.path("roles").size());
        var contracts=service.contracts(new ProjectRegistry(null,json,service).newDefaults(publication));
        for(var row:rows.path("roles")){
            String id=row.path("role").asText(),text=row.path("contract").asText();
            assertEquals("3.0",row.path("version").asText());
            assertEquals(RoleRegistry.passports().get(id).contract(),text);
            assertEquals(Workflow.hash(text),contracts.get(id).sha256());
            assertEquals(row.path("mission").asText(),contracts.get(id).mission());
            for(String section:List.of("Компетенции","Ответственность","Критерии готовности","Взаимодействие","Границы решений"))
                assertTrue(text.contains("## "+section),id);
            for(String word:List.of("calc","калькулятор","деление на ноль","округлен","codex","kaneo","github","java","spring","reviewer","reasoning"))
                assertFalse((text+rows.path("teamContract").asText()).toLowerCase(Locale.ROOT).contains(word),id+" "+word);
        }
    }
    @Test void archivedProjectKeepsOriginalDescriptionButCannotSupplyInstructions()throws Exception{
        var old=new ProjectRegistry(null,json,product()).newDefaults(publication);
        var parsed=json.valueToTree(old);
        for(String id:List.of("frontend","analyst"))
            ((com.fasterxml.jackson.databind.node.ObjectNode)parsed.at("/practice/roles/"+id))
                .put("version","2.0").put("mission","CANDIDATE CALC");
        var snapshot=json.treeToValue(parsed,ProjectRegistry.Settings.class);
        var effective=snapshot.effective();
        assertEquals("2.0",snapshot.practice().roles().get("frontend").version());
        assertEquals("3.0",effective.practice().roles().get("frontend").version());
        assertEquals(old.practice().skills(),effective.practice().skills());
        assertEquals(old.practice().extras(),effective.practice().extras());
        assertFalse(snapshot.practice().contracts().get("analyst").contains("CANDIDATE"));
        assertEquals("\n"+RoleRegistry.passports().get("frontend").contract(),snapshot.practice().instructions(List.of("frontend")));
    }
}
