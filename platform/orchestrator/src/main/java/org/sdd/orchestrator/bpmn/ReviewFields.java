package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.function.Function;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;

/** Collapse redundant spacing locally. Never truncate a conclusion to make it fit. */
final class ReviewFields {
    private ReviewFields(){}
    private record Edit(ObjectNode owner,String key,int limit){}
    private static List<String> anchors(String s){
        return java.util.regex.Pattern.compile("\\b[A-Z][A-Z_0-9]{2,}\\b|[-+−]?\\d+(?:[.,]\\d+)?|(?iu)\\b(?:не|нет|без|нельзя|no|not|never)\\b")
            .matcher(s).results().map(java.util.regex.MatchResult::group).toList();
    }
    static String shorten(ObjectMapper mapper,String raw,Function<ObjectNode,String> call){
        Input.rejectKeyMaterial(raw);
        JsonNode tree;
        try{tree=BpmnReviewFeedback.parse(mapper,raw);}catch(ApiError malformed){return raw;}
        if(!(tree instanceof ObjectNode root)||!tree.path("findings").isArray()||tree.path("findings").size()>4)return raw;
        var edits=new ArrayList<Edit>();
        edits.add(new Edit(root,"summary",500));
        for(var f:tree.path("findings")){
            if(!(f instanceof ObjectNode item))return raw;
            edits.add(new Edit(item,"observation",240));
            edits.add(new Edit(item,"recommendation",240));
        }
        var pending=new LinkedHashMap<String,Edit>();
        var fields=mapper.createObjectNode();
        boolean changed=false;
        for(var edit:edits){
            var value=edit.owner().path(edit.key());
            if(!value.isTextual()||value.asText().isBlank())return raw;
            if(value.asText().length()<=edit.limit())continue;
            String text=value.asText().strip();
            if(text.length()<=edit.limit()){edit.owner().put(edit.key(),text);changed=true;continue;}
            if(text.length()>2000)return raw;
            String id="f"+pending.size();
            fields.putObject(id).put("limit",edit.limit()).put("text",text);
            pending.put(id,edit);
        }
        if(pending.isEmpty())return changed?tree.toString():raw;
        if(Input.utf8Bytes(fields.toString())>8000)return raw;
        String reply=call.apply(fields);
        if(reply==null||reply.isBlank()||reply.length()>4000)return raw;
        Input.rejectKeyMaterial(reply);
        JsonNode result;
        try{result=BpmnReviewFeedback.parse(mapper,reply);}catch(ApiError invalid){return raw;}
        if(!result.isObject()||result.size()!=pending.size())return raw;
        for(var e:pending.entrySet()){
            var v=result.path(e.getKey());
            var edit=e.getValue();
            if(!v.isTextual()||v.asText().isBlank()||v.asText().length()>edit.limit()||
               !anchors(v.asText()).equals(anchors(edit.owner().path(edit.key()).asText())))return raw;
            edit.owner().set(edit.key(),v);
        }
        return tree.toString();
    }
    static String repair(AgentInference gateway,SharedStoryContext shared,ObjectNode body,String raw,
                         String role,String stage,String revision,String pin,Map<String,Object> metrics){
        if(gateway==null)return raw;
        var mapper=gateway.mapper();
        String fixed=shorten(mapper,raw,fields->{
            var result=mapper.createObjectNode();
            fields.fields().forEachRemaining(e->{
                String text=e.getValue().path("text").asText().strip();
                // Quoted examples, code and multi-line prose can have significant whitespace.
                if(!text.contains("\\")&&!text.matches("(?s).*[\"‘’“”«»'`\\\r\n].*"))text=text.replaceAll(" {2,}"," ");
                result.put(e.getKey(),text);
            });
            return result.toString();
        });
        if(!fixed.equals(raw)){
            metrics.put("beforeFormatSha256",Workflow.hash(raw));
            metrics.put("localFormatRepair",true);
        }
        return fixed;
    }
}
