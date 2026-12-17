package org.sdd.orchestrator.bpmn;

import java.util.*;
import com.fasterxml.jackson.databind.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import static org.sdd.orchestrator.bpmn.ProductData.blocked;

/** Only the focused package may delegate a single review slot. Human gates stay in BPMN. */
final class FocusedPolicy {
    private FocusedPolicy(){}
    static boolean matches(Bound bound){
        var pub=bound.publication();
        return pub.sourceMembers().stream().anyMatch(m->m.draftId().equals(pub.draftId())
            &&"SDD_Pilot_Focused_Overview".equals(m.key()))
            &&bound.nodes().values().stream().anyMatch(n->"agent.execute".equals(n.operationKey())
            &&"code".equals(n.settings().get("artifactType"))&&"REQUIRED".equals(n.settings().get("developerTests")));
    }
    static Map<String,String> limits(Map<String,String> base,boolean defaults){
        if(!defaults||!"OBJECT".equals(base.get("strategy")))return base;
        var result=new TreeMap<>(base);
        result.putIfAbsent("operationBudget","350000");
        result.putIfAbsent("stageBudget","700000");
        result.putIfAbsent("storyBudget","4000000");
        return Map.copyOf(result);
    }
    static final Set<String> REPORTS=Set.of("quality-review","architecture-review","developer-review","pr-review","release-review");
    // Select from structured properties only. Never let model prose request a particular reviewer.
    static String reviewer(String type,String fallback,JsonNode doc,JsonNode previous){
        if(type.equals("api")&&"MODIFIED".equals(doc.path("apiChange").asText()))return "lead";
        if(type.equals("architecture")&&doc.path("nodes").findValuesAsText("kind").contains("INTERFACE"))return "developer";
        if(!previous.has("files"))return fallback;
        var names=new TreeSet<String>();
        doc.path("files").fieldNames().forEachRemaining(names::add);
        previous.path("files").fieldNames().forEachRemaining(names::add);
        names.removeIf(k->previous.path("files").path(k).equals(doc.path("files").path(k)));
        if(names.isEmpty())return fallback;
        if(type.equals("code")&&names.stream().allMatch(k->k.startsWith("src/main/resources/static/")))return "qa";
        if(type.equals("code")&&names.stream().anyMatch(k->k.matches(".*/[^/]*(Controller|Resource|Endpoint|Adapter)\\.java")))return "architect";
        if(type.equals("automated-tests")&&names.stream().allMatch(k->k.startsWith("src/test/java/")))return "developer";
        if(type.equals("deployment")&&names.stream().anyMatch(k->k.endsWith(".sh")))return "architect";
        return fallback;
    }
    static String select(ObjectMapper mapper,String type,String fallback,String raw,Work producer){
        // A correction must go back to the reviewer who requested the change.
        if("collective.integrate".equals(producer.operation())){
            JsonNode issues=mapper.valueToTree(producer.result()).path("_sdd").path("issues");
            if(!issues.isEmpty()){
                String role=issues.get(0).path("from").asText(fallback);
                if(!role.equals(fallback)&&!switch(type){
                    case "code" -> Set.of("architect","qa").contains(role);
                    case "api" -> role.equals("lead");
                    case "architecture","automated-tests" -> role.equals("developer");
                    case "deployment" -> role.equals("architect");
                    default -> false;
                })throw blocked();
                return role;
            }
        }
        Object base=producer.inputs().get("previousRevision");
        return reviewer(type,fallback,BpmnReviewFeedback.parse(mapper,raw),
            base instanceof String s&&!s.isBlank()?BpmnReviewFeedback.parse(mapper,s):mapper.createObjectNode());
    }
    static String report(ObjectMapper mapper,String type,String role,String raw,Map<String,Object> facts,UUID run){
        var doc=BpmnReviewFeedback.parse(mapper,raw);
        JsonNode evidence=mapper.valueToTree(facts);
        var sandbox=evidence.path("sandbox");
        var receipt=sandbox.path("_sdd").path("receipt");
        String sha=receipt.path("commitSha").asText();
        String receiptId=receipt.path("receiptId").asText();
        if(receiptId.isBlank()||!receiptId.equals(sandbox.path("receipt").asText())
            ||!receiptId.equals(evidence.at("/pullRequest/_sdd/verifiedReceipt").asText())
            ||!type.equals(doc.path("stepId").asText())||!REPORTS.contains(type)||!sha.matches("[a-f0-9]{40}")||!"PASS".equals(sandbox.path("verdict").asText())
            ||!"PASS".equals(receipt.path("status").asText())||!run.toString().equals(receipt.path("runId").asText())
            ||!sha.equals(sandbox.path("_sdd").path("commitSha").asText())||
            !sha.equals(evidence.path("pullRequest").path("headSha").asText())||doc.path("nodes").isEmpty())throw blocked();
        for(var row:doc.path("nodes"))if(!"REVIEW".equals(row.path("kind").asText())||row.path("links").isEmpty()
            ||row.path("statement").asText().isBlank())throw blocked();
        var opinion=new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,type,Workflow.hash(raw),role,
            "Автопроверка без вызова модели. Проверены связи заключения и совпадение SHA в PR и протоколе Sandbox PASS. Содержательное решение принимает согласующий.",List.of());
        return mapper.valueToTree(opinion).toString();
    }
}
