package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Factual section only. The approval plan and the independent review continue to own decisions. */
final class EvidenceReport {
    private EvidenceReport(){}
    static ObjectNode build(ObjectMapper json,String stage,JsonNode deps,JsonNode evidence){
        if(!FocusedPolicy.REPORTS.contains(stage))return null;
        var report=json.createObjectNode();
        var rows=report.putArray("inputs");
        var sources=new HashSet<String>();
        var missing=new TreeSet<>(BpmnArtifactPolicy.current().rule(stage).dependsOn());
        for(var d:deps){
            String key=d.path("stepId").asText();
            if(!missing.contains(key))continue;
            if(d.path("nodes").isEmpty()||!sources.add(key))return null;
            var row=rows.addObject().put("stage",key).put("nodes",d.path("nodes").size()).put("files",d.path("files").size());
            row.put("digest",Workflow.hash(TeamObjectMemory.canonical(d)));
        }
        missing.removeAll(sources);
        report.set("missingStages",json.valueToTree(missing));
        var sandbox=evidence.path("sandbox");
        var meta=sandbox.path("_sdd");
        var receipt=meta.path("receipt");
        String sha=receipt.path("commitSha").asText(),ticket=receipt.path("receiptId").asText();
        boolean bound=sha.matches("[a-f0-9]{40}")&&!ticket.isBlank()&&ticket.equals(sandbox.path("receipt").asText())
            &&ticket.equals(evidence.at("/pullRequest/_sdd/verifiedReceipt").asText())&&sha.equals(meta.path("commitSha").asText())
            &&sha.equals(evidence.at("/pullRequest/headSha").asText())&&"PASS".equals(receipt.path("status").asText())
            &&"PASS".equals(sandbox.path("verdict").asText())&&receipt.path("runId").isTextual()&&
            Workflow.hash(receipt.path("runId").asText()+"|"+sha).equals(receipt.path("snapshotSha256").asText());
        report.put("sameSnapshot",bound).put("handoffs",evidence.path("stageHandoffs").size());
        if(bound){
            if(receipt.path("coverage").isObject())report.set("coverage",receipt.get("coverage"));
            report.put("commit",sha).put("browserCases",meta.path("verifiedCases").size())
                .put("sandboxFiles",receipt.path("files").size());
        }
        var scenarios=new TreeSet<String>();
        var covered=new TreeSet<String>();
        for(var d:deps)for(var n:d.path("nodes")){
            if("test-plan".equals(d.path("stepId").asText())&&"SCENARIO".equals(n.path("kind").asText()))scenarios.add(n.path("id").asText());
            if("automated-tests".equals(d.path("stepId").asText())&&"AUTOTEST".equals(n.path("kind").asText())&&
                d.path("files").has(n.path("file").asText()))for(var link:n.path("links")){
                if(!DeveloperTests.independent(link.asText())||!n.path("id").asText().startsWith("DEV_TEST_"))covered.add(link.asText());
            }
        }
        if(!scenarios.isEmpty()){
            report.put("scenarios",scenarios.size());
            var executed=new TreeSet<String>();
            if(bound)for(String id:scenarios)if(covered.contains(id)&&"PASS".equals(meta.path("caseExecution").path(id).asText()))executed.add(id);
            report.put("executionConfirmed",executed.size()).put("unconfirmed",scenarios.size()-executed.size());
            scenarios.removeAll(covered);
            report.put("unlinked",scenarios.size());
            report.set("sampleGaps",json.valueToTree(scenarios.stream().limit(12).toList()));
        }
        report.put("scope",switch(stage){
            case "quality-review"->"Сопоставь прогоны, пробелы в покрытии и ручные проверки";
            case "developer-review"->"Проверь код, граничные условия и регрессии";
            case "architecture-review"->"Сверь реализацию с ADR, моделью и API";
            case "pr-review"->"Разбери разногласия заключений и блокирующие замечания по SHA";
            default->"Проверь решение PR, поставку, восстановление и открытые риски";
        });
        return report;
    }
}
