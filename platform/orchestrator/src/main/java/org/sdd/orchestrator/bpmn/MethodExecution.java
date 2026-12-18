package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;

/** Replayable local steps. A missing proof is routed to review, never interpreted as an approval. */
final class MethodExecution {
    private MethodExecution(){}
    record Step(String action,int missing,List<String> examples){}
    record Result(String method,String revision,String artifactSha256,String inputDigest,List<Step> steps,String next){}
    private static Step step(String name,Collection<String> gaps){
        return new Step(name,gaps.size(),gaps.stream().sorted().limit(12).toList());
    }
    static void attach(Map<String,Object> info, EngineeringDecisions.Choice decision,ObjectMapper mapper,
                       String material,JsonNode input){
        String method=decision.rule().method();
        if(method.equals("NONE"))return;
        String stage=decision.facts().stage();
        var recipe=MethodLibrary.recipes.get(method);
        if(recipe==null||!recipe.stage().equals(stage))throw ApiError.invalid("bpmn-method-package");
        var doc=BpmnReviewFeedback.parse(mapper,material);
        var deps=input.path("acceptedDependencies");
        var evidence=input.path("executionEvidence");
        var missing=new TreeSet<>(BpmnArtifactPolicy.current().rule(stage).dependsOn());
        for(var d:deps)if(!d.path("nodes").isEmpty())missing.remove(d.path("stepId").asText());
        var steps=new ArrayList<Step>();
        steps.add(step("INPUTS",missing));
        var graph=DecisionChecks.observe("REFERENCES",doc,doc,deps);
        steps.add(new Step("REFERENCES",graph.count(),graph.examples()));
        var fields=DecisionChecks.observe("TYPED",doc,doc,deps);
        steps.add(new Step("TYPED",fields.count(),fields.examples()));
        var gaps=new TreeSet<String>();
        var kinds=new HashSet<String>();
        var linked=new HashSet<String>();
        for(var n:doc.path("nodes")){
            kinds.add(n.path("kind").asText());
            for(var ref:n.path("links"))linked.add(ref.asText());
        }
        String expected=switch(stage){
            case "requirements"->"REQUIREMENT";
            case "implementation-plan"->"TASK";
            case "architecture"->"ADR";
            case "architecture-model"->"ARCH_MODEL";
            case "api"->"INTERFACE";
            case "test-plan"->"SCENARIO";
            case "contract-tests"->"CONTRACT_TEST";
            case "code"->"IMPLEMENTATION";
            case "automated-tests"->"AUTOTEST";
            case "deployment"->"DEPLOYMENT";
            case "runbook"->"RUNBOOK";
            default->"REVIEW";
        };
        if(!kinds.contains(expected))gaps.add(expected);
        if(stage.equals("requirements")&&!kinds.contains("CRITERION"))gaps.add("CRITERION");
        if(stage.equals("code")){
            try{gaps.addAll(DeveloperTests.missing(doc,DeveloperTests.requiredScenarios(deps)));}
            catch(ApiError|StackOverflowError bad){gaps.add("UNVERIFIED_JAVA");}
        }
        if(stage.equals("automated-tests")){
            var failure=DecisionChecks.observe("FAILURE",doc,doc,deps);
            if(failure.measure().equals("HTTP_ERROR_WITHOUT_AUTOTEST"))
                steps.add(new Step("FAILURE",failure.count(),failure.examples()));
        }
        if(FocusedPolicy.REPORTS.contains(stage)){
            var report=EvidenceReport.build(mapper,stage,deps,evidence);
            if(report==null||!report.path("sameSnapshot").asBoolean())gaps.add("SANDBOX_COMMIT");
        }
        for(var n:doc.path("nodes")){
            if(!expected.equals(n.path("kind").asText()))continue;
            String id=n.path("id").asText();
            if(stage.equals("requirements")){
                if(!linked.contains(id))gaps.add(id);
            }else if(n.path("links").isEmpty())gaps.add(id);
            if(stage.equals("api")&&n.path("operationId").asText().isBlank())gaps.add(id);
            if(stage.equals("automated-tests")&&!doc.path("files").has(n.path("file").asText()))gaps.add(id);
        }
        steps.add(step("OUTPUT",gaps));
        String next=steps.stream().filter(s->s.missing()>0).map(Step::action).findFirst().orElse("REVIEW");
        String digest=Workflow.hash(method+"|"+decision.digest()+"|"+BpmnArtifactPolicy.current().digest()+"|"+
            TeamObjectMemory.canonical(deps)+"|"+TeamObjectMemory.canonical(evidence));
        info.put("methodResult",new Result(method,"local-2",Workflow.hash(material),digest,List.copyOf(steps),next));
    }
}
