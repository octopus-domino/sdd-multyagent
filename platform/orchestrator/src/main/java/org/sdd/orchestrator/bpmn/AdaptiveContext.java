package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;

/** Select transport on copies. The checkpoint protocol and the authoritative task never change. */
final class AdaptiveContext {
    private AdaptiveContext(){}
    static boolean enabled(AgentInference gateway,SharedStoryContext story){
        return story!=null&&"COMPACT".equals(story.policy().mode())&&gateway.meter() instanceof RunPassport.Account a
            &&"true".equals(a.timingPolicy().get("adaptive"));
    }
    static Map<String,Object> prepare(AgentInference gateway,SharedStoryContext story,ObjectNode body,ObjectNode data,String role,boolean review){
        if(!enabled(gateway,story))return ContextManager.prepare(story,body,data,role,review);
        var p=story.policy();
        boolean object="OBJECT".equals(p.strategy());
        boolean delta=review&&!data.path("retainedObjects").isEmpty();
        var rows=p.mcpReads()==0?List.<ObjectLedger.Entry>of():((RunPassport.Account)gateway.meter()).objects(story,data);
        // Keep the write protocol for every producer, including partially written documents.
        boolean required=story.board().containsKey("modelPin")||object&&!review||rows.stream().anyMatch(e->"product".equals(e.stage()));
        Integer inlineBytes=null;
        if(!required){
            var input=data.deepCopy();
            var wire=body.deepCopy();
            int omitted=delta?ReviewInputs.slice(input):0;
            if(delta){
                var kept=input.remove("retainedObjects");
                kept.fieldNames().forEachRemaining(input.putArray("retainedObjects")::add);
                input.withObject("/artifact").withArray("nodes").removeIf(n->kept.has(n.path("id").asText()));
                input.put("scope","Проверь оставшиеся объекты, их связи и все verifyIds. По retainedObjects действует прежнее заключение.");
            }
            var plan=new SharedStoryContext.Policy(p.mode(),p.inputBytes(),p.reviewTokens(),p.verify(),p.targeted(),
                "GRAPH",p.tokenBudget(),p.reuse(),p.stageBudget(),p.storyBudget(),p.expand(),0,p.batchNodes());
            try{
                var m=new LinkedHashMap<>(ContextManager.prepare(new SharedStoryContext(plan,story.revision(),story.board()),wire,input,role,review));
                if(omitted>0)m.put("retainedOnlyInputs",omitted);
                inlineBytes=(int)m.get("requestBytes");
                int soft=p.tokenBudget()==0?90000:Math.min(90000,p.tokenBudget()*3);
                boolean preferMcp=review&&p.mcpReads()>0&&!rows.isEmpty()&&ReviewInputs.preferTools(((RunPassport.Account)gateway.meter()).totals(),
                    data.path("artifactType").asText(),role,inlineBytes,delta);
                if(p.mcpReads()==0||!preferMcp&&inlineBytes<=soft&&(int)m.get("indexedNodes")==0&&!input.toString().contains("INDEX_ONLY")){
                    body.removeAll();body.setAll(wire);
                    data.removeAll();data.setAll(input);
                    m.put("inline",true);
                    m.put("route",delta?"DELTA":Boolean.TRUE.equals(m.get("graphApplied"))?"GRAPH":"DIRECT");
                    return m;
                }
            }catch(ApiError ex){
                if(p.mcpReads()==0||!"context-budget-exceeded".equals(ex.code()))throw ex;
            }
        }
        var m=new LinkedHashMap<>(ContextManager.prepare(story,body,data,role,review));
        if(inlineBytes!=null)m.put("inlineBytes",inlineBytes);
        m.put("route",delta?"DELTA_MCP":"MCP");
        if(object&&!story.board().containsKey("modelPin"))prefetch(rows,body,data,m,p.inputBytes());
        return m;
    }
    static void prefetch(List<ObjectLedger.Entry> rows,ObjectNode body,ObjectNode data,Map<String,Object> metrics,int limit){
        var focus=new LinkedHashSet<String>();
        for(String key:List.of("artifact","previousArtifact"))
            for(var n:data.path(key).path("nodes"))for(var link:n.path("links"))focus.add(link.asText());
        var batch=data.arrayNode();
        var seen=new HashSet<String>();
        for(var e:rows){
            if(batch.size()==8)break;
            if(!focus.contains(e.id())||e.body().length()>1600||!seen.add(e.stage()+"/"+e.id()))continue;
            boolean absent=false;
            for(var dep:data.path("acceptedDependencies"))if(e.stage().equals(dep.path("stepId").asText())){
                absent=dep.path("nodes").findValuesAsText("id").stream().noneMatch(e.id()::equals);
                for(var card:dep.path("cards"))
                    if(e.id().equals(card.path("id").asText())&&"FULL".equals(card.path("projection").asText()))absent=false;
            }
            if(!absent)continue;
            var row=data.objectNode().put("stage",e.stage()).put("id",e.id()).put("version",e.version()).put("sha256",e.sha()).put("body",e.body());
            if(Input.utf8Bytes(batch.toString())+Input.utf8Bytes(row.toString())<6000)batch.add(row);
        }
        if(batch.isEmpty())return;
        data.set("prefetchedObjects",batch);
        var msg=(ObjectNode)body.at("/messages/1");
        String old=msg.path("content").asText();
        msg.put("content",data.toString());
        int bytes=Input.utf8Bytes(body.toString());
        if(bytes>limit-4096){msg.put("content",old);data.remove("prefetchedObjects");return;}
        metrics.put("prefetched",batch.size());metrics.put("requestBytes",bytes);
        metrics.put("estimatedTokens",(bytes+2)/3);
    }
}
