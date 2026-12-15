package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.Workflow;

/** Owns MCP session lifetime, gateway dispatch accounting and token admission. */
record AgentInference(OrchestratorSettings settings, LocalJsonClient client, ObjectMapper mapper,
                      java.util.function.Consumer<RunPassport.Meter> meter, ProjectRegistry.Settings project) {
    private java.net.http.HttpResponse<JsonNode> post(ObjectNode wire,SharedStoryContext context,Map<String,Object> metrics,
            MemoryMcp session,String role,String stage,String operation){
        UUID dispatch=UUID.randomUUID();
        if(meter instanceof RunPassport.Account account)
            account.dispatch(dispatch,role,stage,operation,context==null?"LEGACY":context.policy().strategy(),Input.utf8Bytes(wire.toString()));
        var response=client.post(settings.gatewayEndpoint(),"/v1/chat/completions",wire,settings.gatewayToken(),settings.timeoutSeconds());
        var delta=new HashMap<String,Object>();
        try{
            if(session!=null)session.record(delta);
        }finally{
            if(meter!=null)meter.accept(RunPassport.Meter.read(response.body(),role,stage,operation)
                .linked(dispatch,(int)delta.getOrDefault("mcpCalls",0),(int)delta.getOrDefault("mcpBytes",0)));
        }
        if(session!=null){
            for(String key:List.of("mcpCalls","mcpBytes"))metrics.merge(key,delta.get(key),(a,b)->(int)a+(int)b);
            metrics.put("mcpObjects",delta.get("mcpObjects"));
        }
        return response;
    }
    java.net.http.HttpResponse<JsonNode> infer(ObjectNode request,SharedStoryContext context,JsonNode source,
            String revision,Map<String,Object> metrics,ObjectWorkspace workspace,String role,String stage,String operation){
        if(context==null||context.policy().mcpReads()==0)
            return post(request,context,metrics,null,role,stage,operation);
        if(!(meter instanceof RunPassport.Account account)||revision==null||!revision.startsWith("codex-cli-"))
            throw ApiError.unavailable("memory-mcp-profile");
        var rows=new ArrayList<>(account.objects(context,source));
        if(modular())rows.addAll(practice().passports(project.practice()));
        if("OBJECT".equals(context.policy().strategy())){
            rows.addAll(ObjectTasks.entries(source));
            if(workspace!=null)rows.addAll(workspace.entries(1+((Number)metrics.getOrDefault("objectBatches",0)).intValue()));
            if(modular())rows.addAll(practice().skills(project.practice()));
            int k=0;
            for(var item:source.path("knowledgeCandidates")){
                String text=TeamObjectMemory.canonical(item);
                rows.add(new ObjectLedger.Entry("knowledge",1,"KNOWLEDGE:"+k++,"KNOWLEDGE",text,Workflow.hash(text),List.of()));
            }
            if(context.board().get("priorDecisions") instanceof List<?> decisions){
                int i=0;
                for(var decision:decisions){
                    String text=TeamObjectMemory.canonical(mapper.valueToTree(decision));
                    rows.add(new ObjectLedger.Entry("decisions",1,"DECISION:"+i++,"DECISION",text,Workflow.hash(text),List.of()));
                }
            }
        }
        try(var session=new MemoryMcp(mapper,rows,context.policy().mcpReads(),workspace)){
            var wire=request.deepCopy();
            session.attach(wire);
            if(Input.utf8Bytes(wire.toString())>context.policy().inputBytes())throw ApiError.unavailable("context-budget-exceeded");
            return post(wire,context,metrics,session,role,stage,operation);
        }catch(java.io.IOException e){throw ApiError.unavailable("memory-mcp-unavailable");}
    }
    void budget(SharedStoryContext shared,String stage,boolean consult){
        if(shared==null||shared.policy().stageBudget()==0&&shared.policy().storyBudget()==0)return;
        if(!(meter instanceof RunPassport.Account account))throw ApiError.unavailable("missing-token-usage");
        try{RunPassport.checkBudget(shared.policy(),stage,account.totals());}
        catch(RunPassport.BudgetPause pause){
            if(consult)throw ApiError.invalid(pause.code);
            throw pause;
        }
    }
    TeamPractice.Revision practice(){
        return meter instanceof RunPassport.Account a?a.practice():TeamPractice.BASE;
    }
    boolean modular(){return project!=null&&project.practice()!=null;}

    @Override public String toString(){return "AgentInference";}
}
