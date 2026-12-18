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
    // Optional session identity. A missing scope must never become a shared cache key.
    String sessionScope(){
        return meter instanceof RunPassport.Account account?Objects.toString(account.sessionScope(),""):"";
    }
    String sessionTask(){
        return meter instanceof RunPassport.Account account?Objects.toString(account.taskKey(),""):"";
    }
    record Continuation(String scope,String task,String parent,String ticket,java.util.concurrent.atomic.AtomicReference<String> sent){
        // Insert last, after all MCP and timing controls. Optional metadata must never displace source data.
        void attach(ObjectNode wire,String stage,String role,int limit){
            var prompt=(ObjectNode)wire.at("/messages/0");
            String full=prompt.path("content").asText(),marker="SDD-ARTIFACT/1\n";
            int offset=full.indexOf(marker);
            if(offset<0)return;
            int at=offset+marker.length();
            prompt.put("content",full.substring(0,at)+"SDD-SESSION/1 "+scope+" "+task+" "+parent+" "+ticket+" "+stage+" "+role+"\n"+full.substring(at));
            if(Input.utf8Bytes(wire.toString())>Math.min(limit,240000))prompt.put("content",full);
            else sent.set(ticket);
        }
    }
    private java.net.http.HttpResponse<JsonNode> post(ObjectNode wire,SharedStoryContext context,Map<String,Object> metrics,
            MemoryMcp session,ObjectWorkspace workspace,String role,String stage,String operation,String revision,String pin,Continuation continuation){
        if(workspace!=null)wire=workspace.directRequest(wire,context==null?240000:Math.min(240000,context.policy().inputBytes()));
        boolean codex=revision!=null&&revision.startsWith("codex-cli-")&&pin!=null;
        var timing=AgentTiming.read(meter instanceof RunPassport.Account a?a.timingPolicy():Map.of(),stage);
        if(codex){
            wire=wire.deepCopy();
            timing.attach(wire,pin);
            if(continuation!=null){
                continuation.attach(wire,stage,role,context==null?240000:context.policy().inputBytes());
                if(session!=null&&context!=null&&continuation.ticket().equals(continuation.sent().get()))
                    session.authorizeHistory(continuation.ticket(),context.product().stages());
            }
            if(Input.utf8Bytes(wire.toString())>(context==null?240000:context.policy().inputBytes()))
                throw ApiError.unavailable("context-budget-exceeded");
        }
        if(meter instanceof RunPassport.Account a){
            try{
                var limits=a.timingPolicy();
                if(limits.containsKey("operationBudget"))a.operationBudget(Integer.parseInt(limits.get("operationBudget")));
                if(limits.containsKey("stageReserves")||limits.containsKey("dispatchReserve")||TokenLedger.KEYS.stream().anyMatch(limits::containsKey)){
                    var usage=a.totals();
                    TokenLedger.check(limits,a.taskKey(),usage);
                    TokenLedger.admit(limits,a.taskKey(),stage,usage);
                }
            }
            catch(RunPassport.BudgetPause pause){
                if("consultation".equals(operation))throw ApiError.invalid(pause.code);
                throw pause;
            }
        }
        UUID dispatch=meter instanceof RunPassport.Account a?a.dispatchId(operation):UUID.randomUUID();
        if(meter instanceof RunPassport.Account account)
            account.dispatch(dispatch,role,stage,operation,TokenLedger.encode(context==null?"LEGACY":String.valueOf(metrics.getOrDefault("route",context.policy().strategy())),wire,metrics),Input.utf8Bytes(wire.toString()));
        Runnable stop=codex&&meter instanceof RunPassport.Account a?a.startTimer(timing):()->{};
        java.net.http.HttpResponse<JsonNode> response;
        if(workspace!=null&&workspace.review!=null)AgentTiming.observe(stop,workspace::progress);
        var finishLive=ActiveInference.start(dispatch,sessionScope(),sessionTask(),role,stage,operation,
            Input.utf8Bytes(wire.toString()),context==null?0:context.policy().inputBytes(),
            context==null||context.product()==null?Set.of():context.product().stages(),session);
        try{response=client.post(settings.gatewayEndpoint(),"/v1/chat/completions",wire,settings.gatewayToken(),
                codex?timing.caller():settings.timeoutSeconds());}
        finally{
            finishLive.run();
            stop.run();
            if(session!=null&&meter instanceof RunPassport.Account account){
                // Optional telemetry cannot invalidate a paid response or hide a timeout.
                try{account.trace(dispatch,session.trace(),session.pageHashes());}
                catch(RuntimeException unavailable){
                    System.getLogger("bpmn").log(System.Logger.Level.WARNING,"MCP metrics unavailable for dispatch "+dispatch);
                }
            }
        }
        var delta=new HashMap<String,Object>();
        try{
            if(session!=null)session.record(delta);
        }finally{
            if(meter!=null)meter.accept(RunPassport.Meter.read(response.body(),role,stage,operation).pinned(response.headers().firstValue("X-Model-Revision").orElse(null),
                response.headers().firstValue("X-Model-Sha256").orElse(null))
                .linked(dispatch,(int)delta.getOrDefault("mcpCalls",0),(int)delta.getOrDefault("mcpBytes",0)));
        }
        if(session!=null){
            for(String key:List.of("mcpCalls","mcpBytes","sessionPageHits","sessionPageBytes","sessionInstructionBytes"))metrics.merge(key,delta.get(key),(a,b)->(int)a+(int)b);
            metrics.put("mcpObjects",delta.get("mcpObjects"));
            if(delta.get("sessionMode") instanceof String mode)
                metrics.merge("session_"+mode,1,(a,b)->(int)a+(int)b);
            ModelExchange.record(metrics,"readRefs",session.readRefs());
            if(context!=null&&context.product().available()){
                var delivered=new TreeSet<>(session.deliveredStages());
                delivered.retainAll(context.product().stages());
                ModelExchange.record(metrics,"productDelivered",delivered);
            }
        }
        return response;
    }
    // Inline reviews keep their compact input. Expose a private read-only channel for optional references.
    private java.net.http.HttpResponse<JsonNode> inline(ObjectNode request,SharedStoryContext context,Map<String,Object> metrics,
            ObjectWorkspace workspace,String role,String stage,String operation,String revision,String pin,Continuation continuation){
        String scope=sessionScope();
        if(context==null||!context.product().available()||context.policy().mcpReads()==0||scope.isBlank()||
            revision==null||!revision.startsWith("codex-cli-")||pin==null)
            return post(request,context,metrics,null,workspace,role,stage,operation,revision,pin,continuation);
        var wire=request.deepCopy();
        var rows=context.product().extend(mapper,scope,List.of(),metrics);
        int limit=Math.min(context.policy().mcpReads(),6);
        try(var session=new MemoryMcp(mapper,rows,limit,null,true)){
            session.bound();
            session.readOnly();
            session.attach(wire);
            if(Input.utf8Bytes(wire.toString())+160>Math.min(240000,context.policy().inputBytes())){
                metrics.put("productAccess","INLINE_ONLY");
                return post(request,context,metrics,null,workspace,role,stage,operation,revision,pin,continuation);
            }
            metrics.put("productAccess","READ_ONLY");
            return post(wire,context,metrics,session,workspace,role,stage,operation,revision,pin,continuation);
        }catch(java.io.IOException e){throw ApiError.unavailable("memory-mcp-unavailable");}
    }
    java.net.http.HttpResponse<JsonNode> infer(ObjectNode request,SharedStoryContext context,JsonNode source,
            String revision,String pin,Map<String,Object> metrics,ObjectWorkspace workspace,String role,String stage,String operation){
        return infer(request,context,source,revision,pin,metrics,workspace,role,stage,operation,null);
    }
    java.net.http.HttpResponse<JsonNode> infer(ObjectNode request,SharedStoryContext context,JsonNode source,
            String revision,String pin,Map<String,Object> metrics,ObjectWorkspace workspace,String role,String stage,String operation,
            Continuation continuation){
        if(context==null||context.policy().mcpReads()==0||Boolean.TRUE.equals(metrics.get("inline"))&&(workspace==null||workspace.delivery==null))
            return inline(request,context,metrics,workspace,role,stage,operation,revision,pin,continuation);
        if(!(meter instanceof RunPassport.Account account)||revision==null||!revision.startsWith("codex-cli-"))
            throw ApiError.unavailable("memory-mcp-profile");
        var rows=new ArrayList<>(account.objects(context,source));
        if(modular())rows.addAll(practice().passports(project.practice()));
        if("OBJECT".equals(context.policy().strategy())){
            if(context.board().containsKey("modelPin"))rows.addAll(ModelExchange.canonical(rows,source));
            rows.addAll(ObjectTasks.entries(source));
            if(workspace!=null&&workspace.delivery!=null)rows.add(workspace.delivery.entry);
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
        if(workspace!=null)rows.addAll(workspace.entries(1+((Number)metrics.getOrDefault("objectBatches",0)).intValue()));
        rows.addAll(ModelContext.generated(rows,source,stage));
        boolean graph=context.board().containsKey("modelPin")&&account.focused();
        if(graph){
            FocusedContext.restrict(rows,source,role);
            rows.addAll(CheckedRevision.vectors(mapper,rows,source,stage));
            metrics.put("derivedCount",rows.stream().filter(r->"generated".equals(r.stage())).count());
            if(workspace==null&&"collective.review".equals(operation)){
                var candidate=request.deepCopy();
                var direct=new LinkedHashMap<>(metrics);
                if(FocusedContext.direct(mapper,candidate,source,context,rows,direct)){
                    boolean tools=context.policy().mcpReads()>0&&AdaptiveContext.enabled(this,context)&&ReviewInputs.preferTools(account.totals(),stage,role,
                        Input.utf8Bytes(candidate.toString()),!source.path("retainedObjects").isEmpty());
                    if(!tools){
                        request.set("messages",candidate.get("messages"));
                        metrics.clear();metrics.putAll(direct);
                        return inline(request,context,metrics,null,role,stage,operation,revision,pin,continuation);
                    }
                    metrics.put("routeByUsage",true);
                }
            }
            var trace=DerivedArtifacts.trace(mapper,rows,stage);
            rows.addAll(trace);
            if(!trace.isEmpty())metrics.put("derivedCount",rows.stream().filter(r->"generated".equals(r.stage())).count());
            rows.addAll(GraphExchange.impact(mapper,rows));
        }
        int limit=context.policy().mcpReads();
        if(graph){
            int mandatory=workspace!=null&&workspace.delivery!=null?workspace.delivery.pending.size():0;
            int cap="collective.review".equals(operation)?6:workspace==null?8:12;
            limit=Math.min(limit,Math.max(cap,mandatory+3));
            metrics.put("toolLimit",limit);
            metrics.put("route",source.path("retainedObjects").isEmpty()?"MCP":"DELTA_MCP");
        }
        var wire=request.deepCopy();
        if(workspace!=null&&"OBJECT".equals(context.policy().strategy()))
            workspace.plan(wire,source,sessionTask(),rows,context.policy().inputBytes());
        var accessible=context.product().extend(mapper,sessionScope(),rows,metrics);
        if(accessible!=rows)metrics.put("productAccess","READ_ONLY");
        try(var session=new MemoryMcp(mapper,accessible,limit,workspace,AdaptiveContext.enabled(this,context))){
            if(graph){
                session.bound();
                var system=(ObjectNode)wire.at("/messages/0");
                String old=system.path("content").asText().replace("MCP team_memory: до "+context.policy().mcpReads()+" обращений",
                    "MCP team_memory: до "+limit+" обращений");
                old=old.replace("при необходимости force=true.","повторная выдача отключена.");
                system.put("content",old+"\nЛимит MCP "+limit+". Собирай до 8 ID в одном чтении. Повторно текст не возвращается. При недостатке данных явно укажи ограничение.");
                FocusedContext.prefetch(mapper,wire,source,context.policy().inputBytes(),metrics);
                GraphExchange.pack(mapper,wire,metrics);
            }
            if(workspace!=null&&"OBJECT".equals(context.policy().strategy())&&(account.focused()||AdaptiveContext.enabled(this,context))){
                session.readOnly();
                ReplyDelivery.configure(wire);
                metrics.put("draftDelivery","REPLY");
            }
            session.attach(wire);
            ModelContext.attach(wire,rows,source,stage,context.policy().inputBytes(),metrics);
            if(Input.utf8Bytes(wire.toString())>context.policy().inputBytes())throw ApiError.unavailable("context-budget-exceeded");
            return post(wire,context,metrics,session,workspace,role,stage,operation,revision,pin,continuation);
        }catch(java.io.IOException e){throw ApiError.unavailable("memory-mcp-unavailable");}
    }
    void budget(SharedStoryContext shared,String stage,boolean consult){
        if(shared==null)return;
        var policy=shared.policy();
        if(meter instanceof RunPassport.Account a&&a.focused()){
            var settings=a.timingPolicy();
            if(settings.containsKey("stageBudget")||settings.containsKey("storyBudget"))
                policy=SharedStoryContext.Policy.read(settings);
        }
        if(policy.stageBudget()==0&&policy.storyBudget()==0)return;
        if(!(meter instanceof RunPassport.Account account))throw ApiError.unavailable("missing-token-usage");
        try{RunPassport.checkBudget(policy,stage,account.totals());}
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
