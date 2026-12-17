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
    static void require(boolean valid){
        if(!valid)throw ApiError.invalid("bpmn-assembly-object-facts");
    }
    static String encode(JsonNode facts){
        require(facts.isObject()&&facts.size()==3&&facts.path("unitTest").isTextual()&&facts.path("source").isTextual()
            &&facts.path("scenario").asText().matches("[A-Z][A-Z0-9_]{2,63}"));
        String path=facts.path("unitTest").asText();
        var match=PATH.matcher(path);
        require(path.length()<=160&&match.matches());
        JavaChecks.tests(facts.path("source").asText(),match.group(1),null);
        return PREFIX+TeamObjectMemory.canonical(facts);
    }
    static boolean present(JsonNode nodes){
        for(var n:nodes)if("IMPLEMENTATION".equals(n.path("kind").asText())&&n.path("statement").asText().startsWith(PREFIX))return true;
        return false;
    }
    static boolean independent(String id){return id.startsWith("SCN_WEB_")||id.startsWith("SCN_E2E_");}
    static Set<String> requiredScenarios(JsonNode deps){
        var mandatory=new TreeSet<String>();
        var business=new HashSet<String>();
        for(var dep:deps)for(var n:dep.path("nodes")){
            if("CRITERION".equals(n.path("kind").asText())&&n.path("statement").asText().startsWith("RULE/1 "))
                business.add(n.path("id").asText());
            if("CONTRACT_TEST".equals(n.path("kind").asText()))n.path("links").forEach(l->mandatory.add(l.asText()));
        }
        var scenarios=new HashSet<String>();
        for(var dep:deps)if("test-plan".equals(dep.path("stepId").asText()))for(var n:dep.path("nodes")){
            if(!"SCENARIO".equals(n.path("kind").asText()))continue;
            String id=n.path("id").asText();
            scenarios.add(id);
            if(id.startsWith("SCN_UNIT_")||n.hasNonNull("operationId"))mandatory.add(id);
            for(var link:n.path("links"))if(business.contains(link.asText()))mandatory.add(id);
        }
        mandatory.retainAll(scenarios);
        mandatory.removeIf(DeveloperTests::independent);
        return mandatory;
    }
    static String target(String file){return file.substring(file.lastIndexOf('/')+1,file.length()-5);}
    static Set<String> checkedMethods(JsonNode f,String path){
        require(f!=null&&path.startsWith("src/main/java/")&&path.endsWith(".java"));
        return JavaChecks.tests(f.path("source").asText(),target(f.path("unitTest").asText()),target(path));
    }
    static List<String> missing(JsonNode doc,Set<String> required){
        var todo=new TreeSet<>(required);
        var files=new TreeSet<String>();
        doc.path("files").fields().forEachRemaining(e->{
            if(e.getKey().startsWith("src/main/java/")&&e.getKey().endsWith(".java")&&JavaChecks.executable(e.getValue().asText()))
                files.add(e.getKey());
        });
        for(var node:doc.path("nodes")){
            if(!"IMPLEMENTATION".equals(node.path("kind").asText())||!node.path("statement").asText().startsWith(PREFIX))continue;
            var f=ModelFacts.parse("IMPLEMENTATION",node.path("statement").asText());
            require(f!=null);
            String path=node.path("file").asText();
            var names=checkedMethods(f,path);
            todo.remove(f.path("scenario").asText());
            todo.removeAll(names);
            files.remove(path);
        }
        var result=new ArrayList<String>();
        files.forEach(f->result.add("UNIT_FILE:"+f));
        todo.forEach(id->result.add("UNIT_SCENARIO:"+id));
        return result;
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
            var methods=checkedMethods(facts,file);
            var links=new TreeSet<String>();
            links.add(facts.path("scenario").asText());
            for(String method:methods)if(scenarios.contains(method))links.add(method);
            require(links.size()<=20&&(links.size()==1||methods.containsAll(links)));
            var linked=facts.putArray("covered");
            links.forEach(linked::add);
            require(units.putIfAbsent(facts.path("unitTest").asText(),facts)==null);
        }
        require(!required||!units.isEmpty()&&missing(code,requiredScenarios(deps)).isEmpty());
        return units;
    }
    static void verify(JsonNode doc,Map<String,JsonNode> units){
        units.forEach((path,f)->{
            require(doc.path("files").path(path).equals(f.path("source")));
            for(var n:doc.path("nodes"))if("AUTOTEST".equals(n.path("kind").asText())&&path.equals(n.path("file").asText()))
                if(!f.path("covered").isEmpty()){
                    var ids=new HashSet<String>();
                    n.path("links").forEach(link->ids.add(link.asText()));
                    boolean all=true;
                    for(var id:f.path("covered"))all&=ids.contains(id.asText());
                    if(all)return;
                }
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
            node.set("links",f.get("covered").deepCopy());
            node.put("statement",ModelFacts.render("AUTOTEST",mapper.createObjectNode().put("given",scenario)
                .put("when","JUnit 5 · "+node.path("title").asText()).put("then","Все утверждения теста выполнены")));
        });
        return doc.toString();
    }
}
