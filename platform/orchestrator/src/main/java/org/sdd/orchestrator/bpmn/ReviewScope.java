package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** Deterministic evidence for a new review. A delta never authorises a write or an approval. */
final class ReviewScope {
    private ReviewScope(){}
    static ObjectNode changes(ObjectMapper json,JsonNode before,JsonNode after,Set<String> kept){
        var summary=json.createObjectNode();
        var changed=summary.putArray("changes");
        var old=ObjectLedger.bodies(before);
        var now=ObjectLedger.bodies(after);
        var ids=new TreeSet<>(old.keySet());
        ids.addAll(now.keySet());
        var index=new HashMap<String,JsonNode>();
        before.path("nodes").forEach(n->index.put(n.path("id").asText(),n));
        var target=new HashMap<String,JsonNode>();
        after.path("nodes").forEach(n->target.put(n.path("id").asText(),n));
        int count=0;
        for(var id:ids){
            String a=old.get(id),b=now.get(id);
            if(Objects.equals(a,b))continue;
            count++;
            if(count>48)continue;
            var row=changed.addObject().put("id",id).put("op",a==null?"ADD":b==null?"DELETE":"UPDATE");
            if(a==null||b==null)continue;
            if(id.startsWith("FILE:")){
                String[] x=a.split("\n",-1),y=b.split("\n",-1);
                int start=0,tail=0;
                while(start<Math.min(x.length,y.length)&&x[start].equals(y[start]))start++;
                while(tail<Math.min(x.length,y.length)-start&&x[x.length-tail-1].equals(y[y.length-tail-1]))tail++;
                row.put("line",start+1).put("removed",x.length-start-tail).put("added",y.length-start-tail);
            }else{
                var prev=ModelFacts.project(index.get(id));
                var next=ModelFacts.project(target.get(id));
                var keys=new TreeSet<String>();
                prev.fieldNames().forEachRemaining(keys::add);
                next.fieldNames().forEachRemaining(keys::add);
                var fields=row.putArray("fields");
                for(String k:keys)if(!prev.path(k).equals(next.path(k)))fields.add(k);
            }
        }
        var keys=new TreeSet<String>();
        before.fieldNames().forEachRemaining(keys::add);
        after.fieldNames().forEachRemaining(keys::add);
        for(String key:keys)if(!Set.of("nodes","files").contains(key)&&!before.path(key).equals(after.path(key)))
            summary.withArray("documentFields").add(key);
        summary.put("changed",count).put("retained",kept.size()).put("review",now.size()-kept.size());
        if(count>48||Input.utf8Bytes(summary.toString())>5000){
            summary.remove("changes");
            summary.put("useFullIndex",true);
        }
        return summary;
    }
    // A check can disprove an explicit postcondition. Satisfying one never clears a substantive objection.
    static boolean holds(JsonNode doc,Issue issue){
        String topic=issue.topic(),value=issue.recommendation();
        if(!Set.of("SET_TITLE","REQUIRE_LINK","REQUIRE_FILE").contains(topic))return true;
        if("REQUIRE_FILE".equals(topic))return !doc.path("files").path(value).asText("").isBlank();
        for(var n:doc.path("nodes"))if(issue.target().equals(n.path("id").asText())){
            if("SET_TITLE".equals(topic))return value.equals(n.path("title").asText());
            for(var link:n.path("links"))if(value.equals(link.asText()))return true;
        }
        return false;
    }
    static CollaborationEngine.Review enforce(ObjectMapper mapper,String raw,List<Issue> issues,CollaborationEngine.Review reply){
        if(issues.isEmpty())return reply;
        var doc=BpmnReviewFeedback.parse(mapper,raw);
        var byId=new HashMap<String,Issue>();
        issues.forEach(i->byId.put(i.id(),i));
        var checks=new ArrayList<Map<String,String>>();
        for(var check:reply.checks()){
            var issue=byId.get(check.get("id"));
            if(issue!=null&&"VERIFIED".equals(check.get("status"))&&!holds(doc,issue)){
                var open=new LinkedHashMap<>(check);
                open.put("status","OPEN");
                open.put("reason","Проверка "+issue.topic()+" не пройдена. Ожидаемое значение отсутствует в редакции.");
                checks.add(Map.copyOf(open));
            }else checks.add(check);
        }
        return new CollaborationEngine.Review(reply.opinion(),List.copyOf(checks));
    }
}
