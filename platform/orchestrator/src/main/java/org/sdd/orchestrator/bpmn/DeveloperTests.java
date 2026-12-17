package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.Pattern;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Keep the developer's source in the signed implementation. Materialize it only in the
 * test artifact, where the independent validator, Git and Sandbox admit test sources. */
final class DeveloperTests {
    private DeveloperTests(){}
    static final String PREFIX="UNIT/1 ";
    private static final Pattern PATH=Pattern.compile("src/test/java/(?:[A-Za-z][A-Za-z0-9_]*/)*([A-Za-z][A-Za-z0-9_]*Test)\\.java");
    private static final Pattern NON_CODE=Pattern.compile("(?s)/\\*.*?\\*/|//[^\\r\\n]*|\"\"\".*?\"\"\"|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'");
    private static void require(boolean valid){
        if(!valid)throw ApiError.invalid("bpmn-assembly-object-facts");
    }
    static String encode(JsonNode facts){
        require(facts.isObject()&&facts.size()==3&&facts.path("unitTest").isTextual()&&facts.path("source").isTextual()
            &&facts.path("scenario").asText().matches("[A-Z][A-Z0-9_]{2,63}"));
        String path=facts.path("unitTest").asText();
        var match=PATH.matcher(path);
        require(path.length()<=160&&match.matches());
        String code=NON_CODE.matcher(facts.path("source").asText()).replaceAll(" ");
        // Structural admission only. Execution and assertion outcomes belong to Sandbox.
        require(Pattern.compile("\\bclass\\s+"+match.group(1)+"\\b").matcher(code).find()
            &&Pattern.compile("@(?:org\\.junit\\.jupiter\\.api\\.)?Test\\b").matcher(code).find()
            &&Pattern.compile("\\b(?:assert\\w*|andExpect|verify|fail)\\s*\\(").matcher(code).find()
            &&!Pattern.compile("@(?:org\\.junit\\.jupiter\\.api\\.)?Disabled\\b").matcher(code).find());
        return PREFIX+TeamObjectMemory.canonical(facts);
    }
    static boolean present(JsonNode nodes){
        for(var n:nodes)if("IMPLEMENTATION".equals(n.path("kind").asText())&&n.path("statement").asText().startsWith(PREFIX))return true;
        return false;
    }
    static Map<String,JsonNode> collect(JsonNode code,JsonNode deps,boolean required){
        var scenarios=new HashSet<String>();
        for(var dep:deps)if("test-plan".equals(dep.path("stepId").asText()))
            for(var n:dep.path("nodes"))if("SCENARIO".equals(n.path("kind").asText()))scenarios.add(n.path("id").asText());
        var units=new TreeMap<String,JsonNode>(String.CASE_INSENSITIVE_ORDER);
        for(var n:code.path("nodes")){
            String raw=n.path("statement").asText();
            if(!raw.startsWith(PREFIX)||!"IMPLEMENTATION".equals(n.path("kind").asText()))continue;
            var facts=ModelFacts.parse("IMPLEMENTATION",raw);
            String file=n.path("file").asText();
            require(facts!=null&&scenarios.contains(facts.path("scenario").asText())&&file.startsWith("src/main/java/")
                &&file.endsWith(".java")&&code.path("files").has(file));
            require(units.putIfAbsent(facts.path("unitTest").asText(),facts)==null);
        }
        require(!required||!units.isEmpty());
        return units;
    }
    static void verify(JsonNode doc,Map<String,JsonNode> units){
        units.forEach((path,f)->{
            require(doc.path("files").path(path).equals(f.path("source")));
            for(var n:doc.path("nodes"))if("AUTOTEST".equals(n.path("kind").asText())&&path.equals(n.path("file").asText()))
                for(var link:n.path("links"))if(link.equals(f.path("scenario")))return;
            throw ApiError.invalid("bpmn-assembly-object-facts");
        });
    }
    static String attach(ObjectMapper mapper,String raw,Map<String,JsonNode> units){
        if(units.isEmpty())return raw;
        var doc=(ObjectNode)BpmnReviewFeedback.parse(mapper,raw);
        require(doc.path("files").isObject()&&doc.path("nodes").isArray());
        var files=doc.withObject("/files");
        var nodes=doc.withArray("nodes");
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        files.fieldNames().forEachRemaining(names::add);
        var ids=new HashSet<String>();
        nodes.forEach(n->ids.add(n.path("id").asText()));
        units.forEach((path,f)->{
            String id="DEV_TEST_"+Workflow.hash(path).substring(0,20).toUpperCase(Locale.ROOT);
            require(names.add(path)&&ids.add(id));
            files.put(path,f.path("source").asText());
            var node=nodes.addObject().put("kind","AUTOTEST").put("file",path).put("id",id)
                .put("title",path.substring(path.lastIndexOf('/')+1));
            String scenario=f.path("scenario").asText();
            node.putArray("links").add(scenario);
            node.put("statement",ModelFacts.render("AUTOTEST",mapper.createObjectNode().put("given",scenario)
                .put("when","JUnit 5 · "+node.path("title").asText()).put("then","Все утверждения теста выполнены")));
        });
        return doc.toString();
    }
}
