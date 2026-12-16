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
        return "\nДаже если findings пуст, заполни все строки opinionTemplate.checks. "+
            "Сохрани каждый id из verifyIds ровно один раз. Не подставляй target, topic, ID задачи или чужие замечания. "+
            "Сверь замечание OWNER_INTEGRATION с текущей редакцией. Для status выбери VERIFIED только при доказанном исправлении, "+
            "иначе OPEN. APPLIED не доказывает исправление. В reason укажи конкретное подтверждение или оставшийся риск "+
            "одной фразой до 240 символов. Только поля id, status, reason.";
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
            // Accept an exact ID-keyed mapping too. Never infer identity from array order or target.
            if(checks.isObject()){
                var rows=mapper.createArrayNode();
                checks.fields().forEachRemaining(e->{
                    if(!(e.getValue() instanceof ObjectNode item)||item.has("id"))throw rejected("shape");
                    rows.add(item.deepCopy().put("id",e.getKey()));
                });
                checks=rows;
            }
            if(!checks.isArray())throw rejected("shape");
            Set<String> seen=new HashSet<>();
            for(JsonNode check:checks) {
                if(!check.isObject())throw rejected("shape");
                String id=check.path("id").textValue();
                if(id==null||id.isBlank())throw rejected("id");
                if(!seen.add(id))throw rejected("duplicate");
                Issue issue=remaining.remove(id);
                if(issue==null)throw rejected("unknown");
                String status=check.path("status").asText("").strip();
                if(!Set.of("VERIFIED","OPEN").contains(status))throw rejected("status");
                String reason=check.path("reason").asText("").strip();
                if(!check.path("reason").isTextual()||reason.isEmpty())throw rejected("reason");
                if(reason.length()>240)throw rejected("length");
                if(check.size()!=3)throw rejected("fields");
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
    private static ApiError rejected(String cause){return ApiError.invalid("bpmn-collective-reply-checks-"+cause);}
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
