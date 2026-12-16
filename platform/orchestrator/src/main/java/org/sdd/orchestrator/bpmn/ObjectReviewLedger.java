package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Stored atomically with the role's opinion. The parent receipt pins role, model, knowledge and dependencies. */
final class ObjectReviewLedger {
    private ObjectReviewLedger(){}
    static void attach(ObjectMapper mapper,Map<String,Object> meta,String raw,String material,String stage,String role){
        var doc=BpmnReviewFeedback.parse(mapper,material);
        var open=new HashSet<String>();
        for(var f:BpmnCollectiveReview.parse(mapper,raw,material,stage,role).findings())open.add(f.target());
        JsonNode data=mapper.valueToTree(meta);
        for(var c:data.path("inference").path("checks"))
            if(!"VERIFIED".equals(c.path("status").asText()))open.add(c.path("target").asText());
        var indexed=new HashSet<String>();
        for(var id:data.at("/inference/context/indexedLocal"))indexed.add(id.asText());
        var bodies=ObjectLedger.bodies(doc);
        boolean global=!bodies.keySet().containsAll(open)||open.contains("DOCUMENT");
        var rows=new TreeMap<String,Object>();
        for(var e:bodies.entrySet()){
            String id=e.getKey();
            String mode=data.has("reusedOpinionTaskId")?
                (data.has("unaffectedChanges")?"OUT_OF_SCOPE_OR_LAYOUT":"REPLAY"):
                data.path("retainedObjects").has(id)?"RETAINED":indexed.contains(id)?"INDEX_ONLY":"REVIEW";
            rows.put(id,Map.of("sha",Workflow.hash(e.getValue()),"mode",mode,"open",global||open.contains(id)));
        }
        meta.put("objectReviews",rows);
    }
    static boolean compatible(JsonNode previous,JsonNode base,Set<String> required){
        for(var c:previous.path("inference").path("checks"))
            if(!"VERIFIED".equals(c.path("status").asText()))required.add(c.path("target").asText());
        // Legacy receipts remain usable only after the caller verifies the exact prior artifact and opinion.
        if(!previous.has("objectReviews"))return true;
        var rows=previous.path("objectReviews");
        var bodies=ObjectLedger.bodies(base);
        if(!rows.isObject()||rows.size()!=bodies.size())return false;
        for(var e:bodies.entrySet()){
            var row=rows.path(e.getKey());
            if(!Workflow.hash(e.getValue()).equals(row.path("sha").asText())||!row.path("open").isBoolean())return false;
            if(row.path("open").asBoolean()||"INDEX_ONLY".equals(row.path("mode").asText()))required.add(e.getKey());
        }
        return true;
    }
}
