package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.sdd.common.ApiError;

/** Read model over the launch receipt, pinned package, operator decision and measured calls. */
public final class RunPassport {
    private RunPassport(){}
    public record Activation(UUID contextId,Map<String,String> policy,String actor,String createdAt,String checkpoint){}
    public record Contract(String version,String sha256,String mission,List<String> outputs){}
    public record Knowledge(String documentId,String revision,String approvalRef,String sha256){}
    public record Trace(int calls,int bytes,int batches,int reads,int repeats,int omittedBytes,int writes,int earlierPages,int earlierBytes,int unknownPageSizes,Map<String,Integer> pageKinds){
        public Trace(int calls,int bytes,int batches,int reads,int repeats,int omittedBytes,int writes,int earlierPages){
            this(calls,bytes,batches,reads,repeats,omittedBytes,writes,earlierPages,0,earlierPages,Map.of());
        }
    }
    public record Usage(String role,String stage,String operation,String model,Long input,Long output,Long cached,long calls,
        String epoch,String strategy,long requestBytes,long mcpCalls,long mcpBytes,long unconfirmed,String startedAt,Trace trace,String taskKey,
        String dispatchReason,String previousFailure,TokenLedger.Packet packet){
        public Usage(String role,String stage,String operation,String model,Long input,Long output,Long cached,long calls,
            String epoch,String strategy,long requestBytes,long mcpCalls,long mcpBytes,long unconfirmed,String startedAt,Trace trace,String taskKey,
            String dispatchReason,String previousFailure){
            this(role,stage,operation,model,input,output,cached,calls,epoch,strategy,requestBytes,mcpCalls,mcpBytes,unconfirmed,
                startedAt,trace,taskKey,dispatchReason,previousFailure,TokenLedger.decode(strategy));
        }
        public Usage{
            if(packet!=null&&strategy!=null&&strategy.contains("|packet1|"))strategy=strategy.substring(0,strategy.indexOf("|packet1|"));
        }
        public Usage(String role,String stage,String operation,String model,Long input,Long output,Long cached,long calls,
            String epoch,String strategy,long requestBytes,long mcpCalls,long mcpBytes,long unconfirmed,String startedAt,Trace trace,String taskKey){
            this(role,stage,operation,model,input,output,cached,calls,epoch,strategy,requestBytes,mcpCalls,mcpBytes,unconfirmed,
                startedAt,trace,taskKey,null,null);
        }
        public Usage(String role,String stage,String operation,String model,Long input,Long output,Long cached,long calls){
            this(role,stage,operation,model,input,output,cached,calls,null,null,0,0,0,0,null,null,null);
        }
    }
    public record View(String currentCommit,Map<String,Contract> contracts,UUID contextId,Map<String,String> policy,
                       Activation activation,String checkpoint,String availability,boolean collective,List<Usage> usage,List<HumanDecisionLedger.Reply> replies,
                       Map<String,String> pausedTaskKeys,List<ActiveInference.Snapshot> live){
        View observe(String scope){
            return new View(currentCommit,contracts,contextId,policy,activation,checkpoint,availability,collective,usage,replies,
                pausedTaskKeys,ActiveInference.read(scope));
        }
        public View(String currentCommit,Map<String,Contract> contracts,UUID contextId,Map<String,String> policy,
                    Activation activation,String checkpoint,String availability,boolean collective,List<Usage> usage,List<HumanDecisionLedger.Reply> replies,
                    Map<String,String> pausedTaskKeys){
            this(currentCommit,contracts,contextId,policy,activation,checkpoint,availability,collective,usage,replies,pausedTaskKeys,List.of());
        }
        public View(String currentCommit,Map<String,Contract> contracts,UUID contextId,Map<String,String> policy,
                    Activation activation,String checkpoint,String availability,boolean collective,List<Usage> usage,List<HumanDecisionLedger.Reply> replies){
            this(currentCommit,contracts,contextId,policy,activation,checkpoint,availability,collective,usage,replies,Map.of());
        }
    }
    static final class BudgetPause extends RuntimeException {
        final String code;
        BudgetPause(String code){super(code);this.code=code;}
    }
    interface Account extends java.util.function.Consumer<Meter> {
        default UUID dispatchId(String op){return UUID.randomUUID();}
        default boolean focused(){return false;}
        default String sessionScope(){return ""; }
        default String taskKey(){return "";}
        List<Usage> totals();
        default void operationBudget(int limit){throw new BudgetPause("missing-token-usage");}
        default Map<String,String> timingPolicy(){return Map.of();}
        default Runnable startTimer(org.sdd.common.CodexTiming timing){return ()->{};}
        default java.util.Set<String> checkpointTransports(){return java.util.Set.of();}
        default void trace(UUID dispatch,Trace trace,String pages){}
        default void dispatch(UUID id,String role,String stage,String operation,String strategy,int bytes){}
        default List<ObjectLedger.Entry> objects(SharedStoryContext context,com.fasterxml.jackson.databind.JsonNode data){
            throw ApiError.unavailable("memory-store-unavailable");
        }
        default ProjectRegistry.Settings module(UUID project,int version){throw ApiError.invalid("bpmn-module-project");}
        default TeamPractice.Revision practice(){return TeamPractice.BASE;}
        default EffectJournal effects(){return EffectJournal.NONE;}
        default DocumentAssembly.Store assembly(){return null;}
    }
    static boolean rejected(Work w){
        String code=Objects.toString(w.failureCode(),"");
        if("snapshot-capacity".equals(code)&&"SERVICE".equals(w.kind())&&"UNKNOWN".equals(w.state())
                &&Set.of("sandbox.test","artifact.validate").contains(w.operation()))return true;
        return "AGENT".equals(w.kind())&&"UNKNOWN".equals(w.state())&&w.attempts()>0&&
            (Set.of("agent.rework","agent.integrate","collective.integrate").contains(w.operation())&&
                (code.equals("bpmn-collective-resolution-unproven")||!BpmnAgentPatch.correction(code).isEmpty())||
             code.startsWith("bpmn-collective-reply-")||code.startsWith("bpmn-assembly-")||BpmnAgentOutputBudget.oversized(code)||
             Set.of("bpmn-agent-artifact-invalid","bpmn-agent-assembled-artifact-limit").contains(code));
    }
    static boolean configurable(Work w){
        if("UNKNOWN".equals(w.state())&&"AGENT".equals(w.kind())&&w.attempts()>0&&
            Objects.toString(w.failureCode(),"").matches("model-gateway-http-(504-codex-adapter-http-504-codex-(idle-)?timeout|502-codex-adapter-http-502-codex-exit-(error|[a-z]+-n?[0-9]{1,10}))"))return true;
        return rejected(w)||paused(w)||"HUMAN".equals(w.kind())&&"PENDING".equals(w.state());
    }
    static boolean paused(Work w){
        return "AGENT".equals(w.kind())&&"PENDING".equals(w.state())&&
            Set.of("operation-token-limit","story-token-limit","stage-token-limit","missing-token-usage").contains(Objects.toString(w.failureCode(),""));
    }
    static void checkBudget(SharedStoryContext.Policy policy,String stage,List<Usage> usage){
        long total=0,local=0;
        for(var row:usage){
            boolean here=stage.equals(row.stage());
            if(row.input()==null||row.output()==null){
                if(policy.storyBudget()>0||here&&policy.stageBudget()>0)throw new BudgetPause("missing-token-usage");
                continue;
            }
            long tokens=row.input()+row.output(); // cached tokens already included
            total+=tokens;
            if(here)local+=tokens;
        }
        if(policy.storyBudget()>0&&total>=policy.storyBudget())throw new BudgetPause("story-token-limit");
        if(policy.stageBudget()>0&&local>=policy.stageBudget())throw new BudgetPause("stage-token-limit");
    }
    record Meter(UUID request,String role,String stage,String operation,String model,Long input,Long output,Long cached,
                 UUID dispatch,int mcpCalls,int mcpBytes){
        Meter(UUID request,String role,String stage,String operation,String model,Long input,Long output,Long cached){
            this(request,role,stage,operation,model,input,output,cached,null,0,0);
        }
        Meter linked(UUID id,int calls,int bytes){
            return new Meter(request,role,stage,operation,model,input,output,cached,id,calls,bytes);
        }
        Meter pinned(String revision,String digest){
            if(model!=null||revision==null||digest==null||!digest.matches("[a-f0-9]{64}"))return this;
            return new Meter(request,role,stage,operation,"profile-"+org.sdd.orchestrator.Workflow.hash(revision+"|"+digest),
                input,output,cached,dispatch,mcpCalls,mcpBytes);
        }
        static Meter read(JsonNode body,String role,String stage,String operation){
            JsonNode u=body.path("usage");
            Long in=count(u.path("input_tokens")),out=count(u.path("output_tokens")),cache=count(u.path("cached_input_tokens"));
            if(in==null||out==null){in=null;out=null;}
            String model=body.path("configuredModel").asText("");
            return new Meter(UUID.fromString(body.path("id").asText()),role,stage,operation,
                model.matches("[A-Za-z0-9._-]{1,100}")?model:null,in,out,cache!=null&&in!=null&&cache<=in?cache:null);
        }
        private static Long count(JsonNode n){return n.isIntegralNumber()&&n.canConvertToInt()&&n.intValue()>=0?n.longValue():null;}
    }
    static List<Knowledge> documents(JsonNode items){
        var result=new LinkedHashSet<Knowledge>();
        for(JsonNode i:items)result.add(new Knowledge(i.path("documentId").asText(),i.path("revision").asText(),
            i.path("approvalRef").asText(),i.path("sha256").asText()));
        return List.copyOf(result);
    }
    static Map<String,String> validate(Map<String,String> settings){
        try{
            var policy=SharedStoryContext.Policy.read(settings);
            if("LEGACY".equals(policy.mode()))throw new IllegalArgumentException();
            return Map.copyOf(settings);
        }catch(IllegalArgumentException ex){throw ApiError.invalid("bpmn-memory-policy");}
    }
    static UUID pinned(List<Work> work){
        return work.stream().filter(w->"knowledge.pin".equals(w.operation())&&"COMPLETE".equals(w.state()))
            .map(w->UUID.fromString(String.valueOf(w.result().get("contextPackage")))).reduce((a,b)->b).orElse(null);
    }
    static View view(String commit,Instance run,List<Work> work,boolean compatible,boolean collective,Activation activation,
                     Map<String,Contract> contracts,List<Usage> usage){
        UUID pin=pinned(work);
        var settings=new TreeMap<String,String>();
        for(var w:work)if("knowledge.pin".equals(w.operation())&&"COMPLETE".equals(w.state())){
            settings.clear();
            if(w.result().get("_sdd") instanceof Map<?,?> m&&m.get("storySettings") instanceof Map<?,?> config)
                config.forEach((k,v)->settings.put(k.toString(),v.toString()));
        }
        if(activation!=null&&activation.contextId().equals(pin)){settings.clear();settings.putAll(activation.policy());}
        settings.putIfAbsent("contextMode","LEGACY");
        var pending=work.stream().filter(w->!"COMPLETE".equals(w.state())&&!"CANCELLED".equals(w.state())).toList();
        String availability;
        if(!"ACTIVE".equals(run.state()))availability="FINISHED";
        else if(!compatible||!collective)availability="INCOMPATIBLE";
        else if(pin==null)availability="NO_PIN";
        else if(activation!=null&&!pin.equals(activation.contextId()))availability="PIN_CHANGED";
        else if(!"LEGACY".equals(settings.get("contextMode")))availability="ENABLED";
        else if(pending.isEmpty()||pending.stream().anyMatch(w->!configurable(w)))
            availability="BUSY";
        else availability="READY";
        var keys=work.stream().map(w->List.of(w.taskId(),w.state(),w.inputSha256(),String.valueOf(w.attempts())).toString()).sorted().toList();
        String checkpoint=Workflow.hash(run.id()+"|"+run.publicationId()+"|"+pin+"|"+keys+"|"+(activation==null?"":activation.checkpoint()));
        // Use the same run-local key as RunMemoryStore.usage, across retries and policy changes.
        var pausedKeys=new TreeMap<String,String>();
        for(var w:pending)if(paused(w))pausedKeys.put(w.taskId(),Workflow.hash(run.id()+"|"+w.taskId()));
        return new View(commit,contracts,pin,Map.copyOf(settings),activation,checkpoint,availability,collective,DispatchReasons.annotate(run.id(),work,usage),HumanDecisionLedger.read(work),Map.copyOf(pausedKeys));
    }
}
