package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;

final class TokenLedger {
    private TokenLedger(){}
    static final List<String> KEYS=List.of("freshBudget","cacheBudget","outputBudget");
    static void check(Map<String,String> limits,String task,List<RunPassport.Usage> usage){
        boolean input=limits.containsKey("freshBudget"),cache=limits.containsKey("cacheBudget"),out=limits.containsKey("outputBudget");
        if(!input&&!cache&&!out)return;
        long fresh=0,cached=0,output=0;
        for(var u:usage){
            if(!task.equals(u.taskKey()))continue;
            if((input||cache)&&(u.input()==null||u.cached()==null||u.cached()<0||u.cached()>u.input())||out&&u.output()==null)
                throw new RunPassport.BudgetPause("missing-token-usage");
            if(input)fresh+=u.input()-u.cached();
            if(cache)cached+=u.cached();
            if(out)output+=u.output();
        }
        if(input&&fresh>=Integer.parseInt(limits.get("freshBudget"))||
           cache&&cached>=Integer.parseInt(limits.get("cacheBudget"))||
           out&&output>=Integer.parseInt(limits.get("outputBudget")))
            throw new RunPassport.BudgetPause("operation-token-limit");
    }

    static Map<String,Long> earmarks(Map<String,String> limits){
        if(!limits.containsKey("stageReserves"))return Map.of();
        String spec=limits.get("stageReserves");
        var result=new TreeMap<String,Long>();
        if(spec.length()>640||!limits.containsKey("storyBudget"))throw new IllegalArgumentException("stageReserves");
        for(String row:spec.split(",",-1)){
            String[] kv=row.split("=",-1);
            if(kv.length!=2||!BpmnProductOperations.artifactTypes().contains(kv[0])||
                !kv[1].matches("[1-9][0-9]{2,8}")||result.putIfAbsent(kv[0],Long.parseLong(kv[1]))!=null)
                throw new IllegalArgumentException("stageReserves");
        }
        if(result.values().stream().mapToLong(Long::longValue).sum()>Long.parseLong(limits.get("storyBudget")))
            throw new IllegalArgumentException("stageReserves");
        return result;
    }

    // Optional admission floor plus measured P90 per call on this work order.
    // Re-evaluate on resume and before each physical request, including repairs.
    static void admit(Map<String,String> limits,String task,String stage,List<RunPassport.Usage> usage){
        if(!limits.containsKey("dispatchReserve")&&!limits.containsKey("stageReserves"))return;
        var protectedFunds=new TreeMap<>(earmarks(limits));
        if(stage!=null)protectedFunds.remove(stage);
        long floor=Long.parseLong(limits.getOrDefault("dispatchReserve","1"));
        var costs=new ArrayList<Long>();
        long order=0,local=0,run=0;
        for(var u:usage){
            boolean same=Objects.equals(task,u.taskKey()),here=Objects.equals(stage,u.stage());
            if(u.input()==null||u.output()==null){
                if(same&&limits.containsKey("operationBudget")||here&&limits.containsKey("stageBudget")||limits.containsKey("storyBudget"))
                    throw new RunPassport.BudgetPause("missing-token-usage");
                continue;
            }
            long cost=u.input()+u.output();
            if(same){
                order+=cost;
                if(u.calls()>0)costs.add((cost+u.calls()-1)/u.calls());
            }
            if(here)local+=cost;
            if(u.stage()!=null)protectedFunds.computeIfPresent(u.stage(),(key,remaining)->Math.max(0L,remaining-cost));
            run+=cost;
        }
        costs.sort(Long::compare);
        long need=costs.isEmpty()?floor:Math.max(floor,costs.get((int)Math.ceil(costs.size()*.9)-1));
        reserve(limits,"operation",order,need);
        reserve(limits,"stage",local,need);
        reserve(limits,"story",run,need+protectedFunds.values().stream().mapToLong(Long::longValue).sum());
    }
    private static void reserve(Map<String,String> limits,String scope,long spent,long need){
        String cap=limits.get(scope+"Budget");
        if(cap!=null&&Long.parseLong(cap)-spent<need)throw new RunPassport.BudgetPause(scope+"-token-limit");
    }

    // Versioned dispatch strategy. Preserve existing rows and expose only numeric sizes and known field names.
    public record Packet(int batch,int systemBytes,int userBytes,int saved,int focus,int unlinked,
                         int toolLimit,Map<String,Integer> fields,int planned,int outstanding,int excluded,boolean replyDelivery){}
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Set<String> FIELDS=Set.of("savedObjects","workSession","objectTask","providedUnitTests",
        "compiledTests","teamPractice","skillIds","acceptedDependencies","workOrder","executionEvidence","project",
        "originalStory","sharedStory","knowledgeCandidates","productModel","artifact","previousArtifact",
        "reviewRemarks","conversation","continuePiece","missingRequired","protectedHumanContent","patchTemplate");
    static String encode(String strategy,ObjectNode wire,Map<String,Object> metrics){
        try{
            String raw=wire.at("/messages/1/content").asText();
            if(!raw.startsWith("{"))return strategy;
            JsonNode packet=JSON.readTree(raw);
            if(!packet.isObject())return strategy;
            var fields=new TreeMap<String,Integer>();
            packet.fields().forEachRemaining(e->fields.merge(FIELDS.contains(e.getKey())?e.getKey():"other",
                Input.utf8Bytes(e.getValue().toString()),Integer::sum));
            var saved=packet.path("savedObjects");
            int count=0;
            for(String key:List.of("nodes","files","resolutions"))count+=saved.path(key+"Count").asInt(saved.path(key).size());
            var detail=new Packet(packet.path("batch").asInt(packet.has("objectTask")?1:0),
                Input.utf8Bytes(wire.at("/messages/0/content").asText()),Input.utf8Bytes(raw),count,
                packet.at("/workSession/focus").size(),packet.at("/workSession/unlinked").asInt(-1),
                ((Number)metrics.getOrDefault("toolLimit",0)).intValue(),fields,packet.at("/workSession/planned").asInt(),
                packet.at("/workSession/outstanding").asInt(),packet.path("inputsOfRetainedOnly").size(),
                "REPLY".equals(metrics.get("draftDelivery")));
            return strategy+"|packet1|"+JSON.writeValueAsString(detail);
        }catch(Exception ignored){return strategy;}
    }
    static Packet decode(String strategy){
        if(strategy==null||strategy.length()>2048)return null;
        int split=strategy.indexOf("|packet1|");
        if(split<0)return null;
        try{return JSON.readValue(strategy.substring(split+9),Packet.class);}
        catch(Exception ignored){return null;}
    }
}
