package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonParser;
import java.util.*;
import java.util.regex.Pattern;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;

/** Compile exact, approved HTTP examples only. No inference from prose and no execution here. */
final class TestCompiler {
    private static final ObjectMapper STRICT=new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern PACKAGE=Pattern.compile("(?m)^package ([a-zA-Z_]\\w*(?:\\.[a-zA-Z_]\\w*)*);");
    private static final Pattern HTTP=Pattern.compile("(GET|POST|PUT|PATCH|DELETE) (/[a-zA-Z0-9_/-]*)");
    private static final Pattern RESPONSE=Pattern.compile("HTTP ([2-5][0-9]{2}) (\\{.*})");
    record Check(String path,String source,String id,JsonNode facts){}
    record Plan(List<Check> checks,boolean complete){
        List<String> ids(){return checks.stream().map(Check::id).toList();}
        String merge(ObjectMapper json,String input){
            var doc=(ObjectNode)BpmnReviewFeedback.parse(json,input);
            var files=doc.withObject("/files");
            var nodes=doc.withArray("nodes");
            Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            files.fieldNames().forEachRemaining(names::add);
            var ids=new HashSet<String>();
            nodes.forEach(n->ids.add(n.path("id").asText()));
            for(var c:checks){
                String id="AT_HTTP_"+Workflow.hash(c.id()).substring(0,16).toUpperCase(Locale.ROOT);
                if(!names.add(c.path())||!ids.add(id))throw ApiError.invalid("bpmn-assembly-object-facts");
                files.put(c.path(),c.source());
                nodes.addObject().put("id",id).put("kind","AUTOTEST").put("file",c.path())
                    .put("title","MockMvc · "+c.id()).put("statement",ModelFacts.render("AUTOTEST",c.facts()))
                    .putArray("links").add(c.id());
            }
            return doc.toString();
        }
        DerivedArtifacts.Output finish(ObjectMapper json,Map<String,JsonNode> units,JsonNode deps,BpmnArtifactProtection.Locks locks){
            if(!complete||checks.isEmpty()&&units.isEmpty())return null;
            var doc=json.createObjectNode().put("schemaVersion","1.0").put("stepId","automated-tests")
                .put("title",checks.isEmpty()?"Модульные проверки разработчика":"Проверки HTTP API").put("apiChange","NONE")
                .put("summary",checks.isEmpty()?"Сценарии связаны с UNIT/1. Выполнение ожидается в Sandbox.":"JUnit и MockMvc по принятым примерам. Результаты выполнения ожидаются от Sandbox.");
            doc.putObject("files");doc.putArray("nodes");
            String raw=DeveloperTests.attach(json,merge(json,doc.toString()),units);
            if(raw.length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)return null;
            return new DerivedArtifacts.Output(ModelResponseProcessor.artifact(json,raw,"automated-tests",locks),
                Map.of("mode",checks.isEmpty()?"UNIT_REUSE":"HTTP_TEST_COMPILER","generatedChecks",ids(),"developerTests",units.size(),
                    "modelCalled",false,"sourceSha256",Workflow.hash(TeamObjectMemory.canonical(deps))));
        }
    }
    static final Plan EMPTY=new Plan(List.of(),false);
    private TestCompiler(){}
    static Plan plan(JsonNode deps,Map<String,JsonNode> units){
        String pkg=null;
        boolean ui=false;
        var scenarios=new TreeMap<String,JsonNode>();
        var contract=new HashSet<String>();
        for(var d:deps){
            String stage=d.path("stepId").asText();
            if("code".equals(stage))for(var it=d.path("files").fields();it.hasNext();){
                var file=it.next();
                if(file.getKey().endsWith("index.html"))ui=true;
                String body=file.getValue().asText();
                if(!file.getKey().startsWith("src/main/java/")||!file.getKey().endsWith(".java")||!body.contains("@SpringBootApplication"))continue;
                var m=PACKAGE.matcher(body);
                if(pkg!=null||!m.find())return EMPTY;
                pkg=m.group(1);
                if(!file.getKey().startsWith("src/main/java/"+pkg.replace('.','/')+"/"))return EMPTY;
            }
            for(var n:d.path("nodes")){
                if("test-plan".equals(stage)){
                    String id=n.path("id").asText();
                    if(!"SCENARIO".equals(n.path("kind").asText())||!id.matches("[A-Z][A-Z0-9_]{2,63}")||
                        scenarios.putIfAbsent(id,n)!=null)return EMPTY;
                }
                if("contract-tests".equals(stage)&&"CONTRACT_TEST".equals(n.path("kind").asText()))
                    n.path("links").forEach(l->contract.add(l.asText()));
            }
        }
        if(pkg==null||scenarios.isEmpty())return EMPTY;
        for(var unit:units.values())for(var id:unit.path("covered"))if(!DeveloperTests.independent(id.asText()))scenarios.remove(id.asText());
        if(scenarios.isEmpty()&&!ui&&!units.isEmpty())return new Plan(List.of(),true);
        var checks=new ArrayList<Check>();
        for(var entry:scenarios.entrySet()){
            String id=entry.getKey();
            if(DeveloperTests.independent(id)||!contract.contains(id)||checks.size()>=128)continue;
            var facts=ModelFacts.parse("SCENARIO",entry.getValue().path("statement").asText());
            if(facts==null)continue;
            var when=HTTP.matcher(facts.path("when").asText());
            var then=RESPONSE.matcher(facts.path("then").asText());
            if(!when.matches()||!then.matches()||when.group(2).contains("//"))continue;
            String given=facts.path("given").asText(),expected=then.group(2);
            try{
                String verb=when.group(1).toLowerCase(Locale.ROOT);
                boolean withoutBody=Set.of("get","delete").contains(verb);
                if(withoutBody?!given.equals("-"):!STRICT.readTree(given).isObject())continue;
                if(!STRICT.readTree(expected).isObject())continue;
                String name="Contract"+Workflow.hash(id).substring(0,16)+"Test";
                String path="src/test/java/"+pkg.replace('.','/')+"/"+name+".java";
                if(path.length()>160||units.containsKey(path))continue;
                String request=verb+"("+STRICT.writeValueAsString(when.group(2))+")";
                if(!withoutBody)request+=".contentType(MediaType.APPLICATION_JSON)\n                .content("+STRICT.writeValueAsString(given)+")";
                String java=SOURCE.formatted(pkg,verb,id,name,request,
                    then.group(1),STRICT.writeValueAsString(expected));
                JavaChecks.tests(java,name,null);
                checks.add(new Check(path,java,id,facts));
            }catch(java.io.IOException|ApiError invalid){/* leave unsupported cases to SDET */}
        }
        return checks.isEmpty()?EMPTY:new Plan(List.copyOf(checks),!ui&&checks.size()==scenarios.size());
    }
    private static final String SOURCE="""
        package %s;

        import org.junit.jupiter.api.Test;
        import org.springframework.beans.factory.annotation.Autowired;
        import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
        import org.springframework.boot.test.context.SpringBootTest;
        import org.springframework.http.MediaType;
        import org.springframework.test.json.JsonCompareMode;
        import org.springframework.test.web.servlet.MockMvc;
        import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.%s;
        import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
        import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

        /** Accepted scenario %s. */
        @SpringBootTest
        @AutoConfigureMockMvc
        class %s {
            /** In-process HTTP client. */
            @Autowired
            private MockMvc mvc;

            /**
             * Checks the status and the complete response.
             * @throws Exception if the request fails
             */
            @Test
            void matchesContract() throws Exception {
                mvc.perform(%s)
                    .andExpect(status().is(%s))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(content().json(%s, JsonCompareMode.STRICT));
            }
        }
        """;
}
