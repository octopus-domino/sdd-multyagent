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
    static final String GUIDE="Обычный IMPLEMENTATION содержит facts={unit,responsibility,check}. Для JUnit создай отдельный IMPLEMENTATION. "+
        "В facts только unitTest (src/test/java/…/NameTest.java), scenario (ID из test-plan), source (полный многострочный Java без лимита 480 на поле). "+
        "file проверяемого src/main/java/…/Name.java вне facts, в G/1 внутри extra. В @Test проверяй результат вызова этого класса.";
    static String encode(JsonNode facts){
        FactIssue.require(facts.isObject(),"unit");
        FactIssue.require(facts.path("unitTest").isTextual(),"testpath");
        FactIssue.require(facts.path("scenario").asText().matches("[A-Z][A-Z0-9_]{2,63}"),"scenario");
        FactIssue.require(facts.path("source").isTextual()&&!facts.path("source").asText().isBlank(),"source");
        FactIssue.require(facts.size()==3,"unit");
        String path=facts.path("unitTest").asText();
        var match=PATH.matcher(path);
        FactIssue.require(path.length()<=160&&match.matches(),"testpath");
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
        FactIssue.require(f!=null&&path.startsWith("src/main/java/")&&path.endsWith(".java"),"file");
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
            FactIssue.require(f!=null,"unit");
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
    static Set<String> scenarios(JsonNode deps){
        var scenarios=new HashSet<String>();
        for(var dep:deps)if("test-plan".equals(dep.path("stepId").asText()))
            for(var n:dep.path("nodes"))if("SCENARIO".equals(n.path("kind").asText()))scenarios.add(n.path("id").asText());
        return Set.copyOf(scenarios);
    }
    // A file can arrive in a later batch. Scenario IDs and executable tests are already decidable.
    static ObjectNode checkedUnit(JsonNode n,Set<String> scenarios){
        String raw=n.path("statement").asText();
        var facts=ModelFacts.parse("IMPLEMENTATION",raw);
        String file=n.path("file").asText();
        FactIssue.require(facts!=null,"unit");
        FactIssue.require(scenarios.contains(facts.path("scenario").asText()),"scenario");
        FactIssue.require(file.startsWith("src/main/java/")&&file.endsWith(".java"),"file");
        var methods=checkedMethods(facts,file);
        var links=new TreeSet<String>();
        links.add(facts.path("scenario").asText());
        for(String method:methods)if(scenarios.contains(method))links.add(method);
        FactIssue.require(links.size()<=20&&(links.size()==1||methods.containsAll(links)),"coverage");
        var linked=facts.putArray("covered");
        links.forEach(linked::add);
        return facts;
    }
    static Map<String,JsonNode> collect(JsonNode code,JsonNode deps,boolean required){
        var scenarios=scenarios(deps);
        var units=new TreeMap<String,JsonNode>(String.CASE_INSENSITIVE_ORDER);
        for(var n:code.path("nodes")){
            String raw=n.path("statement").asText();
            if(!raw.startsWith(PREFIX)||!"IMPLEMENTATION".equals(n.path("kind").asText()))continue;
            var facts=checkedUnit(n,scenarios);
            FactIssue.require(code.path("files").has(n.path("file").asText()),"file");
            FactIssue.require(units.putIfAbsent(facts.path("unitTest").asText(),facts)==null,"collision");
        }
        FactIssue.require(!required||!units.isEmpty()&&missing(code,requiredScenarios(deps)).isEmpty(),"coverage");
        return units;
    }
    static void verify(JsonNode doc,Map<String,JsonNode> units){
        units.forEach((path,f)->{
            FactIssue.require(doc.path("files").path(path).equals(f.path("source")),"attach");
            for(var n:doc.path("nodes"))if("AUTOTEST".equals(n.path("kind").asText())&&path.equals(n.path("file").asText()))
                if(!f.path("covered").isEmpty()){
                    var ids=new HashSet<String>();
                    n.path("links").forEach(link->ids.add(link.asText()));
                    boolean all=true;
                    for(var id:f.path("covered"))all&=ids.contains(id.asText());
                    if(all)return;
                }
            throw FactIssue.error("attach");
        });
    }
    static String attach(ObjectMapper mapper,String raw,Map<String,JsonNode> units){
        if(units.isEmpty())return raw;
        var doc=(ObjectNode)BpmnReviewFeedback.parse(mapper,raw);
        FactIssue.require(doc.path("files").isObject()&&doc.path("nodes").isArray(),"attach");
        var files=doc.withObject("/files");
        var nodes=doc.withArray("nodes");
        var names=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        files.fieldNames().forEachRemaining(names::add);
        var ids=new HashSet<String>();
        nodes.forEach(n->ids.add(n.path("id").asText()));
        units.forEach((path,f)->{
            String id="DEV_TEST_"+Workflow.hash(path).substring(0,20).toUpperCase(Locale.ROOT);
            FactIssue.require(names.add(path)&&ids.add(id),"collision");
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
