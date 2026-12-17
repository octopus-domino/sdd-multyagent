package org.sdd.orchestrator.bpmn;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MemoryMcpTest {
    private final ObjectMapper json=new ObjectMapper();
    private final HttpClient client=HttpClient.newHttpClient();
    private URI uri;
    private String secret;
    private HttpResponse<String> send(String bearer,String method,Object params)throws Exception{
        var payload=json.writeValueAsString(Map.of("jsonrpc","2.0","id",1,"method",method,"params",params));
        var request=HttpRequest.newBuilder(uri).header("Authorization","Bearer "+bearer)
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        return client.send(request,HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode call(String name,String id)throws Exception{
        return json.readTree(send(secret,"tools/call",Map.of("name",name,"arguments",Map.of("id",id))).body()).path("result");
    }
    @Test void scopedPassportsAndTeamRevision()throws Exception{
        var project=PracticeCatalog.bind("test","web",List.of("frontend"));
        var revision=new TeamPractice.Revision(12,"","",new TeamPractice.Document("",Map.of("qa","team-specific"),
            Map.of(),List.of("frontend"),List.of()));
        var rows=revision.passports(project);
        assertEquals(9,TeamPractice.BASE.passports(project).size());
        assertEquals(8,rows.size());
        assertTrue(rows.stream().allMatch(row->row.version()==12&&row.sha().equals(org.sdd.orchestrator.Workflow.hash(row.body()))));
        assertTrue(rows.stream().anyMatch(row->row.id().equals("ROLE:qa")&&row.body().contains("team-specific")));
        assertFalse(TeamPractice.BASE.passports(project).toString().contains("team-specific"));
        try(var session=new MemoryMcp(json,rows,2)){
            var wire=json.createObjectNode();
            wire.putArray("messages").addObject().put("content","prompt");
            session.attach(wire);
            var file=Path.of(System.getProperty("user.home"),".sdd-memory-"+wire.at("/messages/0/content").asText().split("[ \n]")[1]);
            String[] parts=Files.readString(file).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            assertFalse(wire.toString().contains("team-specific"));
            assertTrue(call("read_object","ROLE:frontend").path("isError").asBoolean());
            var result=json.readTree(call("read_object","ROLE:architect").at("/content/0/text").asText());
            assertEquals(12,result.path("version").asInt());
            assertEquals(64,result.path("sha256").asText().length());
            assertTrue(result.path("text").asText().contains("Версия"));
        }
    }
    @Test void sandboxRulesFollowExecutionProfile(){
        for(String stage:List.of("code","automated-tests")){
            String rules=BpmnAgentExecutor.sandboxContract(stage);
            for(String token:List.of("3.5.8","снимка","@param","PMD","360","1280"))
                assertTrue(rules.contains(token),token);
        }
        assertTrue(BpmnAgentExecutor.sandboxContract("automated-tests").contains("src/test/browser/ui.json"));
        assertTrue(BpmnAgentExecutor.sandboxContract("requirements").isEmpty());
        var custom=new PracticeCatalog.Skill("1.0","qa","custom",false);
        assertSame(custom,PracticeCatalog.effectiveSkill("test-plan",custom));
    }
    @Test void scopedToolsAndBudget()throws Exception{
        var rows=List.of(new ObjectLedger.Entry("requirements",3,"REQ_A","REQUIREMENT","private requirement","",List.of()),
            new ObjectLedger.Entry("architecture",1,"ADR_A","ADR","protected text","",List.of("REQ_A")));
        Path file;
        try(var session=new MemoryMcp(json,rows,4)){
            var wire=json.createObjectNode();
            wire.putArray("messages").addObject().put("content","prompt");
            session.attach(wire);
            file=Path.of(System.getProperty("user.home"),".sdd-memory-"+wire.at("/messages/0/content").asText().split("[ \\n]")[1]);
            String[] parts=Files.readString(file).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            assertFalse(wire.toString().contains(secret));
            assertEquals(403,send("wrong","tools/list",Map.of()).statusCode());
            assertEquals(3,json.readTree(send(secret,"tools/list",Map.of()).body()).at("/result/tools").size());
            assertTrue(call("read_object","REQ_A").toString().contains("private requirement"));
            var links=call("related_objects","REQ_A").toString();
            assertTrue(links.contains("ADR_A"));assertFalse(links.contains("protected text"));
            assertTrue(call("read_object","OTHER_RUN").path("isError").asBoolean());
            assertTrue(call("write","REQ_A").path("isError").asBoolean());
            assertTrue(call("read_object","REQ_A").toString().contains("exhausted"));
            var metrics=new HashMap<String,Object>();session.record(metrics);
            assertEquals(4,metrics.get("mcpCalls"));
        }
        assertFalse(Files.exists(file));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    @SuppressWarnings("unchecked") void objectModeUsesRealMcpForEveryProducerAndReadsOnlyPinnedJson(boolean formal)throws Exception{
        var settings=mock(org.sdd.orchestrator.OrchestratorSettings.class);
        when(settings.maxOutputTokens()).thenReturn(8192);
        var roles=mock(org.sdd.orchestrator.RoleRegistry.class);
        when(roles.teamContract()).thenReturn("Team");
        org.sdd.orchestrator.RoleRegistry.passports().forEach((id,p)->when(roles.role(id))
            .thenReturn(new org.sdd.orchestrator.RoleRegistry.Role(id,p.contract(),p.sha256(),"reasoning")));
        UUID context=UUID.randomUUID();
        String hash="a".repeat(64),version="codex-cli-test";
        var project=new ProjectRegistry.Settings("Team","orders","order",UUID.randomUUID(),null,null,Map.of(),Map.of());
        var gateway=mock(org.sdd.common.LocalJsonClient.class);
        HttpResponse<JsonNode> knowledge=mock(HttpResponse.class),response=mock(HttpResponse.class);
        when(knowledge.body()).thenReturn(json.valueToTree(Map.of("id",context.toString(),"storyId","STORY",
            "items",List.of(Map.of("content","standard","documentId","guide","revision","1","approvalRef","ref","sha256",hash)))));
        when(gateway.getContextPackage(null,context,null,0)).thenReturn(knowledge);
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of("X-Model-Revision",List.of(version),"X-Model-Sha256",List.of(hash)),(k,v)->true));
        var account=mock(RunPassport.Account.class);
        when(account.practice()).thenReturn(TeamPractice.BASE);
        when(account.startTimer(any())).thenReturn(()->{});
        when(account.assembly()).thenReturn(mock(DocumentAssembly.Store.class));
        when(account.objects(any(),any())).thenReturn(List.of(new ObjectLedger.Entry("api",3,"FILE:openapi.json","FILE",
            "{\"paths\":{\"/orders\":{\"get\":{\"operationId\":\"getOrders\"}}}}",hash,List.of())));
        var exec=new BpmnAgentExecutor(settings,roles,gateway,json,account,project);
        var policy=SharedStoryContext.Policy.read(Map.of("contextMode","COMPACT","strategy","OBJECT","mcpReads","8"));
        when(response.body()).thenReturn(json.valueToTree(Map.of("id",UUID.randomUUID().toString(),"choices",List.of(
            Map.of("finish_reason","stop","message",Map.of("content","{\"done\":true}"))))));
        when(gateway.post(isNull(),eq("/v1/chat/completions"),any(),isNull(),eq(650))).thenAnswer(invocation->{
            JsonNode wire=invocation.getArgument(2);
            String prompt=wire.at("/messages/0/content").asText();
            assertTrue(prompt.startsWith("SDD-TIME/1 600 300 "+hash+"\nSDD-MCP/1 "));
            prompt=prompt.substring(prompt.indexOf('\n')+1);
            assertTrue(prompt.contains("stage_objects"));
            assertTrue(prompt.contains("\nSDD-ARTIFACT/1\n"));
            var file=Path.of(System.getProperty("user.home"),".sdd-memory-"+prompt.split("[ \n]")[1]);
            String[] parts=Files.readString(file).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            assertEquals(4,json.readTree(send(secret,"tools/list",Map.of()).body()).at("/result/tools").size());
            assertTrue(call("read_object","FILE:openapi.json#/paths/~1orders/get").toString().contains("getOrders"));
            assertTrue(call("read_object","FILE:openapi.json#/secret").path("isError").asBoolean());
            assertTrue(call("read_object","SKILL:code").toString().contains("Java"));
            var data=json.readTree(wire.at("/messages/1/content").asText());
            String stage=data.path("artifactType").asText();
            var batch=json.createObjectNode();
            batch.putObject("meta").put("title","Title").put("summary","Summary").put("apiChange","NONE");
            var n=batch.putArray("nodes").addObject().put("id","OBJ_ONE").put("kind","REVIEW").put("title","Test").put("statement","Test");
            n.putArray("links");
            if(stage.equals("implementation-plan")){
                n.put("kind","TASK").put("role","developer").put("artifactType","code");
                n.withArray("links").add("REQ_ONE");
            }
            if(formal){
                assertTrue(prompt.contains("MODEL/1"));
                String kind=switch(stage){
                    case "requirements"->"REQUIREMENT";case "implementation-plan"->"TASK";
                    case "architecture"->"ADR";case "architecture-model"->"ARCH_MODEL";
                    case "api"->"INTERFACE";case "test-plan"->"SCENARIO";
                    case "contract-tests"->"CONTRACT_TEST";case "automated-tests"->"AUTOTEST";
                    case "deployment"->"DEPLOYMENT";case "runbook"->"RUNBOOK";case "code"->"IMPLEMENTATION";
                    default->"REVIEW";
                };
                n.put("kind",kind);n.remove("statement");
                if(kind.equals("INTERFACE"))n.put("operationId","example");
                var f=n.putObject("facts");
                ModelFacts.SCHEMA.path(ModelFacts.type(kind)).fieldNames().forEachRemaining(k->f.put(k,"example"));
            }
            var result=json.readTree(send(secret,"tools/call",Map.of("name","stage_objects","arguments",Map.of("batch",batch.toString()))).body());
            assertFalse(result.at("/result/isError").asBoolean(true),result.toString());
            if("code".equals(stage)){
                HttpResponse<JsonNode> large=mock(HttpResponse.class);
                var headers=response.headers();
                when(large.headers()).thenReturn(headers);
                var payload=json.createObjectNode().put("done",true);
                payload.putObject("files").put("src/Main.java","//"+"a".repeat(24000));
                when(large.body()).thenReturn(json.valueToTree(Map.of("id",UUID.randomUUID().toString(),"choices",List.of(
                    Map.of("finish_reason","stop","message",Map.of("content",payload.toString()))))));
                return large;
            }
            return response;
        });
        for(String stage:BpmnProductOperations.artifactTypes()){
            String role=PracticeCatalog.SKILLS.get(stage).role();
            var node=new BpmnOperationContract.Node("task",BpmnOperationContract.Kind.AGENT,role,"agent.execute",1,Map.of(),Map.of(),
                "Prepare",Map.of("artifactType",stage),"EXISTING");
            var result=exec.execute(node,"STORY","orders",context,Map.of(),List.of(),BpmnArtifactProtection.Locks.empty(),
                version,hash,Map.of(),"Story",null,new SharedStoryContext(policy,"v",formal?Map.of("stage",stage,"modelPin","launch"):Map.of("stage",stage)));
            if(formal){
                var receipt=json.valueToTree(result.inference()).path("context");
                assertEquals(1,receipt.path("formalCount").asInt());
                assertTrue(receipt.path("modelChanges").get(0).asText().startsWith("CREATE OBJ_ONE@"));
                assertTrue(receipt.path("readRefs").toString().contains("openapi.json"));
                assertFalse(receipt.path("readRefs").toString().contains("#/secret"));
            }
            assertEquals(stage,json.readTree(result.content()).path("stepId").asText());
            if("code".equals(stage))assertEquals(24002,json.readTree(result.content()).path("files").path("src/Main.java").asText().length());
        }
    }

    private JsonNode read(Map<String,Object> args)throws Exception{
        return json.readTree(send(secret,"tools/call",Map.of("name","read_object","arguments",args)).body()).path("result");
    }
    @Test void batchIsAtomicScopedAndDeduplicatedOnlyWithinThisCall()throws Exception{
        var rows=List.of(new ObjectLedger.Entry("assignment",1,"workOrder","INPUT","inline","a",List.of()),
            new ObjectLedger.Entry("code",1,"A","CODE","bodyA","b",List.of()),
            new ObjectLedger.Entry("code",1,"B","CODE","bodyB","c",List.of()));
        for(int i=0;i<2;i++)try(var session=new MemoryMcp(json,rows,10)){
            var wire=json.createObjectNode();
            var messages=wire.putArray("messages");
            messages.addObject().put("content","prompt");
            messages.addObject().put("content","{\"workOrder\":\"inline\"}");
            session.attach(wire);
            var ticket=wire.at("/messages/0/content").asText().split("[ \n]")[1];
            var parts=Files.readString(Path.of(System.getProperty("user.home"),".sdd-memory-"+ticket)).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            assertTrue(read(Map.of("ids",List.of("A","X"))).path("isError").asBoolean());
            assertTrue(read(Map.of("ids",List.of("A"),"stage","other")).path("isError").asBoolean());
            var result=read(Map.of("ids",List.of("A","B"),"stage","code")).toString();
            assertTrue(result.contains("bodyA")&&result.contains("bodyB"));
            assertTrue(read(Map.of("id","A")).toString().contains("alreadyRead"));
            assertTrue(read(Map.of("id","A","force",true)).toString().contains("bodyA"));
            assertTrue(read(Map.of("id","workOrder")).toString().contains("alreadyRead"));
            assertTrue(read(Map.of("id","A","offset",1)).toString().contains("odyA"));
            assertEquals(1,session.trace().batches());
            assertEquals(3,session.trace().repeats());
            assertEquals(11,session.trace().omittedBytes());
        }
    }

    @Test void reviewRequiresEverySuccessfulPageBeforeStaging()throws Exception{
        var w=new ObjectWorkspace(json,"code",true,json.createObjectNode());
        w.delivery=new ReworkReview.Delivery("🚀".repeat(3501));
        try(var session=new MemoryMcp(json,List.of(w.delivery.entry),10,w)){
            var wire=json.createObjectNode();
            wire.putArray("messages").addObject().put("content","prompt");
            session.attach(wire);
            var file=Path.of(System.getProperty("user.home"),".sdd-memory-"+wire.at("/messages/0/content").asText().split("[ \n]")[1]);
            String[] parts=Files.readString(file).split(" ");
            uri=URI.create("http://127.0.0.1:"+parts[0]+"/mcp");secret=parts[1];
            String batch="{\"fields\":{\"summary\":\"updated\"}}";
            assertFalse(call("read_object","requiredReview").path("isError").asBoolean());
            assertEquals(Set.of(3500),w.delivery.pending);
            assertThrows(org.sdd.common.ApiError.class,()->w.stage(batch));
            var failed=send(secret,"tools/call",Map.of("name","read_object","arguments",
                Map.of("ids",List.of("requiredReview","missing"),"offset",3500)));
            assertTrue(json.readTree(failed.body()).at("/result/isError").asBoolean());
            assertThrows(org.sdd.common.ApiError.class,()->w.stage(batch));
            var ok=send(secret,"tools/call",Map.of("name","read_object","arguments",
                Map.of("id","requiredReview","offset",3500)));
            assertFalse(json.readTree(ok.body()).at("/result/isError").asBoolean(true));
            assertEquals(1,w.stage(batch));
        }
    }
}
