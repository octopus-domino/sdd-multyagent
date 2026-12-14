package org.sdd.orchestrator.bpmn;

import java.time.Instant;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** A bounded, explicit new inference attempt, not reconciliation of the previous result. */
public final class BpmnAgentRetry {
    private BpmnAgentRetry(){}
    record Policy(int attempts,int automatic,int tokens) {
        static Policy read(Map<String,String> settings) {
            int attempts=Integer.parseInt(settings.getOrDefault("maxAttempts","3"));
            int automatic=Integer.parseInt(settings.getOrDefault("autoCorrections","1"));
            int tokens=Integer.parseInt(settings.getOrDefault("retryTokens","8192"));
            if(attempts<1||attempts>5||automatic<0||automatic>2||tokens<256||tokens>8192)
                throw new IllegalArgumentException("agent correction policy");
            return new Policy(attempts,Math.min(automatic,attempts-1),tokens);
        }
    }
    static int budget(Map<String,Object> facts,int ceiling){
        return facts.remove("retryOutputTokens") instanceof Integer limit?Math.min(limit,ceiling):ceiling;
    }
    public record View(String status,int maxAttempts,boolean canRetry,int filled,int total){}
    static View view(Work work,Policy policy){
        String status=switch(work.state()){
            case "COMPLETE" -> "COMPLETED";
            case "PENDING" -> work.attempts()>0?"CORRECTION_PENDING":"PENDING";
            case "UNKNOWN" -> blockedStatus(work,policy);
            default -> work.state();
        };
        return new View(status,policy.attempts(),allowed(work,policy),0,0);
    }
    private static String blockedStatus(Work work,Policy policy){
        String code=Objects.toString(work.failureCode(),"");
        if(work.attempts()>=policy.attempts())return "RETRY_EXHAUSTED";
        if(Set.of("bpmn-agent-patch-source","bpmn-agent-protected-human-content","bpmn-collective-stored-opinion").contains(code))
            return "HUMAN_REQUIRED";
        if(code.startsWith("bpmn-assembly-")||BpmnAgentOutputBudget.oversized(code)||!BpmnAgentPatch.correction(code).isEmpty()||code.startsWith("bpmn-collective-reply-")||
            Set.of("bpmn-collective-resolution-unproven","bpmn-agent-artifact-invalid","bpmn-agent-assembled-artifact-limit").contains(code))
            return "RESPONSE_REJECTED";
        return "UNKNOWN";
    }
    static boolean allowed(Work work){return allowed(work,Policy.read(Map.of()));}
    static boolean allowed(Work work,Policy policy){
        return "UNKNOWN".equals(work.state())&&"AGENT".equals(work.kind())&&
            Set.of("agent.execute","agent.rework","agent.review","agent.integrate","collective.review","collective.integrate").contains(work.operation())&&
            work.attempts()>=1&&work.attempts()<policy.attempts()&&
            !Set.of("bpmn-agent-patch-source","bpmn-collective-stored-opinion").contains(Objects.toString(work.failureCode(),""));
    }
    private static List<Object> previous(Map<String,Object> result){
        Object meta=result.get("_sdd");
        if(meta instanceof Map<?,?> m&&m.get("agentRetryHistory") instanceof List<?> rows)return new ArrayList<>(rows);
        return new ArrayList<>();
    }
    static boolean splitRetry(Map<String,Object> result){
        return previous(result).stream().anyMatch(entry->entry instanceof Map<?,?> row&&
            BpmnAgentOutputBudget.oversized(Objects.toString(row.get("failureCode"),"")));
    }
    static String correction(Map<String,Object> result){
        Set<String> hints=new LinkedHashSet<>();
        int oversized=0;
        for(Object entry:previous(result))if(entry instanceof Map<?,?> row){
            String code=Objects.toString(row.get("failureCode"),"");
            if(BpmnAgentOutputBudget.oversized(code)){oversized++;continue;}
            if(code.startsWith("bpmn-assembly-"))hints.add("Верни ровно один JSON. Для незаполненного statement используй \"statement\":{\"$part\":\"что описать\"}. Задание от 1 до 300 символов. Сохрани уникальные id, типы и массивы links. Для файлов используй такие же объекты в files. Не добавляй список parts.");
            hints.add(BpmnAgentPatch.correction(code));
            hints.add(BpmnCollectiveReview.correction(code));
        }
        hints.add(BpmnAgentOutputBudget.sizeCorrection(oversized));
        hints.remove("");
        return String.join(" ",hints);
    }
    static Map<?,?> diagnostic(Map<String,Object> result){
        return result.get("_sdd") instanceof Map<?,?> meta&&meta.get("rejection") instanceof Map<?,?> d?d:Map.of();
    }
    static boolean correct(Work work,Policy policy,ModelResponseProcessor.Rejected failure){
        if(work.attempts()>policy.automatic()||work.attempts()>=policy.attempts()||
            !BpmnDispatchPolicy.correctable(work.operation(),failure.error))return false;
        for(var entry:previous(work.result()))if(entry instanceof Map<?,?> row&&
            (failure.error.code().equals(row.get("failureCode"))||failure.diagnostic.get("responseSha256").equals(row.get("responseSha256"))))return false;
        return true;
    }
    static Map<String,Object> automatic(int attempt,String failure,String inputHash){
        return rejection(Map.of(),attempt,failure,inputHash,Map.of(),true);
    }
    static Map<String,Object> rejection(Map<String,Object> prior,int attempt,String failure,String inputHash,
                                        Map<String,Object> shape,boolean automatic){
        var history=previous(prior);
        if(automatic)history.add(Map.of("previousAttempt",attempt,"failureCode",failure,"responseSha256",shape.getOrDefault("responseSha256",""),
            "actor",RuntimeAdmission.WORKER,"time",Instant.now().toString(),"inputSha256",inputHash,
            "decision",failure.startsWith("bpmn-collective-")?"CORRECT_COLLECTIVE_RESPONSE":"CORRECT_REJECTED_PATCH","diagnostic",shape));
        return Map.of("_sdd",Map.of("agentRetryHistory",List.copyOf(history),"rejection",shape));
    }
    public static Map<String,Object> record(Work work,String actor,String reason){
        return record(work,actor,reason,Policy.read(Map.of()));
    }
    static Map<String,Object> record(Work work,String actor,String reason,Policy policy){
        if(!allowed(work,policy)||reason==null||reason.isBlank()||reason.length()>1000)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        Input.rejectKeyMaterial(reason);
        List<Object> history=previous(work.result());
        if(history.size()>=policy.attempts()-1)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        history.add(Map.of("previousAttempt",work.attempts(),"failureCode",Objects.toString(work.failureCode(),"unknown"),
            "diagnostic",diagnostic(work.result()),"actor",actor,"reason",reason,"time",Instant.now().toString(),"inputSha256",work.inputSha256(),"decision",!BpmnAgentPatch.correction(work.failureCode()).isEmpty()?"CORRECT_REJECTED_PATCH":
            !BpmnCollectiveReview.correction(work.failureCode()).isEmpty()?"RETRY_COLLECTIVE_RESPONSE":"DISCARD_UNKNOWN_RESULT_AND_RETRY_INFERENCE"));
        return Map.of("_sdd",Map.of("agentRetryHistory",List.copyOf(history),"rejection",diagnostic(work.result())));
    }
    public static Map<String,Object> preserve(Map<String,Object> prior,Map<String,Object> evidence){
        List<Object> history=previous(prior);
        if(history.isEmpty())return evidence;
        var merged=new LinkedHashMap<>(evidence);merged.put("agentRetryHistory",List.copyOf(history));return merged;
    }
}
