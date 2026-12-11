package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.*;
import org.sdd.orchestrator.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectRegistryTest {
    private final ObjectMapper json=new ObjectMapper();
    private final UUID publication=UUID.randomUUID();
    private BpmnProductService product()throws Exception{
        var humans=new HashMap<String,String>();
        var clients=new ArrayList<Access.Client>();
        var profiles=new HashMap<String,String>();
        for(String role:List.of("analyst","architect","lead","developer","qa","sdet","devops","operations","product","peer","security")){
            humans.put(role,role+"-reviewer");
            clients.add(new Access.Client(role+"-reviewer",UUID.randomUUID().toString(),"demo",Set.of("approve:"+role)));
            profiles.put(role,"reasoning");
        }
        String endpoint="http://127.0.0.1:8088",policy="a".repeat(64);
        var settings=new OrchestratorSettings("demo",endpoint,"k".repeat(32),endpoint,"g".repeat(32),"lexical",8192,150,profiles,
            false,endpoint,"e".repeat(32),"v".repeat(32),policy);
        var board=new KaneoTaskExecutor.Config("team","calc","todo","todo","done",humans);
        var git=new BpmnGitHubExecutor.Config("org/calc",11,"main","b".repeat(40),Set.of("reviewer"),BpmnGitHubExecutor.Acceptance.REVIEW);
        var cfg=new BpmnProductService.Config("demo","team","calc","calculator","calculatorpilot","r1",policy,"sha256:"+policy,
            board,git,humans,policy,true,null);
        return new BpmnProductService(settings,new Access.Settings(clients),mock(LocalJsonClient.class),json,mock(KaneoStoryProvider.class),
            json.writeValueAsString(cfg),"K".repeat(32),"G".repeat(32),"S".repeat(32));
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
        assertTrue(local.rolePassports().toString().contains("Verify cancellation conditions"));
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
    @Test void operatorCannotInjectCredentialsOrReplaceInfrastructure()throws Exception{
        var registry=new ProjectRegistry(null,json,product());
        for(String field:List.of("token","gatewayEndpoint","sandboxImageId","humans","modelPins","baseSha","acceptance")){
            var body=json.createObjectNode().put(field,"bad");
            assertEquals("unknown-field",assertThrows(ApiError.class,()->registry.prepare("team",publication,body)).code());
        }
    }
    @Test void modelDriftStopsExecution()throws Exception{
        var root=product();
        var pins=new HashMap<>(root.pins());
        pins.put("qa",new BpmnProductService.ModelPin("reasoning","changed","b".repeat(64)));
        var changed=new ProjectRegistry.Settings("Calc","calculator","calc",publication,root.defaults().kaneo(),root.defaults().github(),pins,Map.of());
        assertThrows(ApiError.class,()->root.forProject(changed));
    }
}
