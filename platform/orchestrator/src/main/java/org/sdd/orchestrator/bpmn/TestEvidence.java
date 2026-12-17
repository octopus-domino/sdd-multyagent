package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;

/** Diagnostic evidence only. A link, or even a successful build, cannot prove method execution. */
final class TestEvidence {
    private TestEvidence(){}
    static Map<String,String> methods(JsonNode node){
        if(node.isMissingNode())return Map.of();
        if(!node.isObject()||node.size()>512)throw ApiError.unavailable("bpmn-sandbox-evidence");
        var result=new TreeMap<String,String>();
        node.fields().forEachRemaining(e->{
            if(!e.getKey().matches("[a-f0-9]{64}")||!Set.of("PASS","FAIL","SKIP","UNKNOWN").contains(e.getValue().asText()))
                throw ApiError.unavailable("bpmn-sandbox-evidence");
            result.put(e.getKey(),e.getValue().asText());
        });
        return Map.copyOf(result);
    }
    static Map<String,String> match(JsonNode tests,Map<String,String> files,Map<String,String> methods,Collection<String> browser){
        var result=new TreeMap<String,String>();
        var owners=new HashMap<String,Set<String>>();
        for(var n:tests.path("nodes"))if("AUTOTEST".equals(n.path("kind").asText()))
            for(var id:n.path("links"))if(!DeveloperTests.independent(id.asText())||!n.path("id").asText().startsWith("DEV_TEST_"))owners.computeIfAbsent(n.path("file").asText(),k->new HashSet<>()).add(id.asText());
        for(var entry:owners.entrySet()){
            String path=entry.getKey(),source=files.get(path);
            if(source==null||!source.equals(tests.path("files").path(path).asText(null)))continue;
            if(path.equals(BpmnGitHubExecutor.UI_TEST)){
                for(String id:entry.getValue())if(browser.contains(id))result.merge(id,"PASS",TestEvidence::combine);
                continue;
            }
            if(methods.isEmpty()||!path.matches("src/test/java/(?:[A-Za-z_$][A-Za-z0-9_$]*/)*[A-Za-z_$][A-Za-z0-9_$]*\\.java"))continue;
            String name=path.substring("src/test/java/".length(),path.length()-5).replace('/','.');
            Set<String> names;
            try{names=JavaChecks.tests(source,DeveloperTests.target(path),null);}
            catch(ApiError unsupported){continue;}
            for(String id:entry.getValue()){
                if(id.startsWith("SCN_WEB_"))continue;
                String method=names.contains(id)?id:names.size()==1&&entry.getValue().size()==1?names.iterator().next():null;
                if(method==null)continue;
                String outcome=methods.get(Workflow.hash(name+"#"+method));
                if(outcome!=null)result.merge(id,outcome,TestEvidence::combine);
            }
        }
        return result;
    }
    private static String combine(String a,String b){
        return a.equals(b)?a:"FAIL".equals(a)||"FAIL".equals(b)?"FAIL":"UNKNOWN";
    }
}
