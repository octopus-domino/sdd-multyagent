package org.sdd.orchestrator.bpmn;

import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.sdd.common.Input;

/** Per-dispatch views over the authorised snapshot. Never retain prompts across claims. */
final class FocusedContext {
    private FocusedContext(){}
    static String standard(String value){
        // Keep mission, responsibilities, acceptance and escalation. Only drop the CV.
        int a=value.indexOf("## Компетенции"),b=value.indexOf("## Ответственность");
        return a>0&&b>a?value.substring(0,a)+value.substring(b):value;
    }
    static void restrict(List<ObjectLedger.Entry> rows,JsonNode input,String role){
        var ids=new HashSet<String>();
        input.path("skillIds").forEach(s->ids.add("SKILL:"+s.asText()));
        rows.removeIf(e->switch(e.stage()){
            case "passports" -> !e.id().equals("ROLE:"+role)&&!(ids.contains("SKILL:frontend")&&e.id().equals("ROLE:frontend"));
            // Selected team instructions are already bound to teamPractice for this role and stage.
            case "skills" -> !ids.contains(e.id());
            default -> false;
        });
    }
    static boolean direct(ObjectMapper mapper,ObjectNode request,JsonNode source,SharedStoryContext context,
                          List<ObjectLedger.Entry> rows,Map<String,Object> metrics){
        if(!(source instanceof ObjectNode original)||!source.path("artifact").path("nodes").isArray()||
            source.has("question")||!"COMPACT".equals(context.policy().mode()))return false;
        int limit=Math.min(context.policy().inputBytes()-1024,72000);
        if(context.policy().tokenBudget()>0)limit=Math.min(limit,context.policy().tokenBudget()*3);
        if(limit<1)return false;
        var copy=request.deepCopy();
        var data=original.deepCopy();
        data.set("sharedStory",mapper.valueToTree(context.modelBoard()));
        int room=limit;
        for(var e:rows)if("product".equals(e.stage())){
            room-=Input.utf8Bytes(e.body());
            if(room<0)return false;
            data.withArray("productObjects").addObject().put("id",e.id()).put("version",e.version())
                .put("kind",e.kind()).put("body",e.body()).set("links",mapper.valueToTree(e.links()));
        }
        // Generated projections are optional references. A required source never disappears.
        for(var e:rows)if("generated".equals(e.stage())){
            room-=Input.utf8Bytes(e.body());
            if(room<0)return false;
            data.withArray("derived").addObject().put("id",e.id()).put("content",e.body()).set("sources",mapper.valueToTree(e.links()));
        }
        int omitted=ReviewInputs.slice(data);
        var retained=data.get("retainedObjects");
        var artifact=data.withObject("/artifact");
        if(retained!=null&&!retained.isEmpty()){
            if(!retained.isObject())return false;
            // Keep every unbound or shared file and every changed file. Only hide verified independent objects.
            var hiddenFiles=new HashSet<String>();
            for(var n:artifact.path("nodes"))if(retained.has(n.path("id").asText())&&n.hasNonNull("file"))
                hiddenFiles.add(n.path("file").asText());
            for(var n:artifact.path("nodes"))if(!retained.has(n.path("id").asText()))hiddenFiles.remove(n.path("file").asText());
            if(artifact.get("files") instanceof ObjectNode files)files.remove(hiddenFiles);
            var hidden=data.putArray("retainedObjects");
            retained.fieldNames().forEachRemaining(hidden::add);
            artifact.withArray("nodes").removeIf(n->retained.has(n.path("id").asText()));
            if(artifact.path("nodes").isEmpty())return false;
            data.put("scope","Проверь оставшиеся объекты, связи и verifyIds. Не переоценивай retainedObjects.");
        }
        // Keep all knowledge, prior decisions, attachments, author checks and project-specific skills.
        // Never disable tools if the selected view has an unresolved pointer.
        for(var dep:data.path("acceptedDependencies"))if(dep instanceof ObjectNode d&&d.has("nodes")){
            if(retained!=null&&!retained.isEmpty()){
                // No trimming of inputs with unresolved references in a tool-free request.
                if(d.has("mcpFiles")||d.has("objectIds"))return false;
            }
            if(d.has("objects"))return false;
            d.set("objects",d.remove("nodes"));
        }
        if(data.toString().contains("INDEX_ONLY")||data.has("objectTask")||data.has("requiredReview"))return false;
        for(var n:artifact.path("nodes"))if(n instanceof ObjectNode item&&!item.has("facts")){
            var typed=ModelFacts.project(n);
            if(typed.has("facts")){item.remove("statement");item.setAll(typed);}
        }
        var user=(ObjectNode)copy.at("/messages/1");
        user.put("content",data.toString());
        var system=(ObjectNode)copy.at("/messages/0");
        String prompt=system.path("content").asText();
        int help=prompt.lastIndexOf("\nMCP team_memory: до ");
        if(help>=0){
            int end=prompt.indexOf('\n',help+1);
            prompt=prompt.substring(0,help)+(end<0?"":prompt.substring(end));
        }
        system.put("content",prompt+"\nПроверка за один ответ. Все материалы в сообщении. Инструменты недоступны. Верни только JSON по opinionTemplate.");
        var measured=new HashMap<String,Object>();
        GraphExchange.pack(mapper,copy,measured);
        int size=Input.utf8Bytes(copy.toString());
        if(size>limit){metrics.put("inlineBytes",size);return false;}
        request.set("messages",copy.get("messages"));
        metrics.putAll(measured);
        if(omitted>0)metrics.put("retainedOnlyInputs",omitted);
        metrics.put("route",retained==null||retained.isEmpty()?"DIRECT":"DELTA");
        metrics.put("inline",true);
        metrics.put("indexedNodes",0);
        metrics.put("requestBytes",size);
        metrics.put("estimatedTokens",(size+2)/3);
        metrics.remove("estimateExceeded");
        // Earlier metrics describe the rejected MCP candidate.
        for(String key:List.of("inlineRefs","indexRefs","indexedLocal","parts","refsTruncated"))metrics.remove(key);
        return true;
    }
    static void prefetch(ObjectMapper mapper,ObjectNode request,JsonNode original,int limit,Map<String,Object> metrics){
        if(!(request.at("/messages/1") instanceof ObjectNode message))return;
        String raw=message.path("content").asText();
        if(!raw.startsWith("{"))return;
        var packet=(ObjectNode)BpmnReviewFeedback.parse(mapper,raw);
        if(!packet.has("objectTask")||packet.has("savedObjects")||packet.has("continuePiece"))return;
        int cap=Math.min(limit-1536,Input.utf8Bytes(request.toString())+7500);
        int count=0;
        if(original.at("/executionEvidence/impact").isObject()&&packet.path("executionEvidence").isTextual()){
            var hint=packet.withObject("/objectTask");
            hint.set("impact",original.at("/executionEvidence/impact"));
            message.put("content",packet.toString());
            if(Input.utf8Bytes(request.toString())>cap)hint.remove("impact");else count++;
        }
        for(String key:List.of("originalStory","workOrder","conversation")){
            if(!original.has(key)||!("INDEX_ONLY: assignment/"+key).equals(packet.path(key).asText()))continue;
            var old=packet.replace(key,original.get(key));
            message.put("content",packet.toString());
            if(Input.utf8Bytes(request.toString())>cap)packet.set(key,old);else count++;
        }
        // Supply complete small knowledge cards to avoid listing and re-reading them every turn.
        if(packet.path("knowledgeCandidates").isArray()&&original.path("knowledgeCandidates").isArray()
            &&packet.path("knowledgeCandidates").size()==original.path("knowledgeCandidates").size()){
            var cards=packet.withArray("knowledgeCandidates");
            for(int i=0;i<cards.size();i++){
                var item=original.path("knowledgeCandidates").get(i);
                if(!item.has("content")||!item.path("documentId").equals(cards.get(i).path("documentId"))
                    ||!item.path("revision").equals(cards.get(i).path("revision")))continue;
                var old=cards.set(i,item);
                message.put("content",packet.toString());
                if(Input.utf8Bytes(request.toString())>cap)cards.set(i,old);else count++;
            }
        }
        message.put("content",count==0?raw:packet.toString());
        if(count>0)metrics.put("prefetched",count);
    }
}
