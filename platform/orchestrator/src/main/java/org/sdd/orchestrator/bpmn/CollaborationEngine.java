package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** Routes owner changes back to the original reviewer within the existing mandatory review turn. */
final class CollaborationEngine {
    private CollaborationEngine() {}
    record Assignment(List<Map<String,Object>> messages,List<Issue> checks) {}
    record Review(String opinion,List<Map<String,String>> checks) {}

    static Assignment assign(ObjectMapper mapper,SharedStoryContext story,String role,List<Map<String,Object>> messages) {
        if(story==null) return new Assignment(messages,List.of());
        var routed=new ArrayList<Map<String,Object>>();
        var checks=new ArrayList<Issue>();
        for(var message:messages) {
            if(!"OWNER_INTEGRATION".equals(message.get("kind"))) {
                routed.add(message);
                continue;
            }
            JsonNode row=mapper.valueToTree(message);
            Set<String> visible=new HashSet<>(), applied=new HashSet<>();
            for(JsonNode r:row.path("resolutions"))
                if("APPLIED".equals(r.path("status").asText())) applied.add(r.path("id").asText());
            var selected=new ArrayList<Issue>();
            for(JsonNode item:row.path("issues")) {
                Issue issue=mapper.convertValue(item,Issue.class);
                boolean mine=role.equals(issue.from());
                if(mine && applied.contains(issue.id()) && story.policy().verify()) checks.add(issue);
                if(!story.policy().targeted() || mine || !applied.contains(issue.id()) ||
                    Set.of("BLOCKER","QUESTION").contains(issue.severity())) {
                    selected.add(issue);
                    visible.add(issue.id());
                }
            }
            var copy=new TreeMap<>(message);
            copy.put("issues",selected);
            var resolutions=mapper.createArrayNode();
            for(JsonNode r:row.path("resolutions")) if(visible.contains(r.path("id").asText())) resolutions.add(r);
            copy.put("resolutions",resolutions);
            routed.add(copy);
        }
        return new Assignment(List.copyOf(routed),List.copyOf(checks));
    }
    static String instruction(List<Issue> checks) {
        if(checks.isEmpty()) return "";
        return "\nДобавь к JSON поле checks. Для каждого ID из verifyIds проверь устранение в текущей редакции. "+
            "Формат [{\"id\":\"qa-1\",\"status\":\"VERIFIED\",\"reason\":\"конкретное подтверждение до 240 символов\"}]. "+
            "Если исправление не подтверждено, укажи OPEN. Не считай APPLIED доказательством.";
    }

    /** Normalize to the v4 opinion schema, preserving separate, auditable verification receipts. */
    static Review verify(ObjectMapper mapper,String raw,List<Issue> expected) {
        if(expected.isEmpty()) return new Review(raw,List.of());
        ObjectNode opinion=(ObjectNode)BpmnReviewFeedback.parse(mapper,raw);
        JsonNode checks=opinion.remove("checks");
        Map<String,Issue> remaining=new LinkedHashMap<>();
        expected.forEach(i->remaining.put(i.id(),i));
        List<Map<String,String>> results=new ArrayList<>();
        if(checks!=null) {
            if(!checks.isArray()) throw invalid();
            for(JsonNode check:checks) {
                Issue issue=remaining.remove(check.path("id").asText());
                String status=check.path("status").asText(), reason=check.path("reason").asText().strip();
                if(issue==null || check.size()!=3 || !Set.of("VERIFIED","OPEN").contains(status)
                    || !check.path("reason").isTextual() || reason.isEmpty() || reason.length()>240) throw invalid();
                results.add(receipt(issue,status,reason));
            }
        }
        for(Issue i:remaining.values()) results.add(receipt(i,"OPEN","Автор замечания не подтвердил исправление"));
        return new Review(opinion.toString(),List.copyOf(results));
    }
    private static Map<String,String> receipt(Issue i,String status,String reason) {
        return Map.of("id",i.id(),"sourceTaskId",i.sourceTaskId(),"from",i.from(),"target",i.target(),
            "status",status,"reason",reason,"recommendation",i.recommendation(),"topic",Objects.toString(i.topic(),""));
    }
    private static ApiError invalid(){return ApiError.invalid("bpmn-change-verification");}

    /** An unconfirmed change is a blocker for the next owner pass or a human decision at the round limit. */
    static void appendOpen(List<Issue> issues,JsonNode inference,String role,String owner,String task,JsonNode document) {
        Set<String> targets=new HashSet<>();
        document.path("nodes").forEach(n->targets.add(n.path("id").asText()));
        document.path("files").fieldNames().forEachRemaining(f->targets.add("FILE:"+f));
        for(JsonNode check:inference.path("checks")) {
            if(!"OPEN".equals(check.path("status").asText())) continue;
            if(!role.equals(check.path("from").asText())) throw invalid();
            String target=check.path("target").asText();
            issues.add(new Issue("verify-"+check.path("id").asText(),task,role,owner,
                targets.contains(target)?target:"DOCUMENT","BLOCKER",check.path("reason").asText(),
                check.path("recommendation").asText(),check.path("topic").asText()));
        }
    }
}
