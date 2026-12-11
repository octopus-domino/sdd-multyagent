package org.sdd.orchestrator.bpmn;

import java.time.Instant;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** A bounded, explicit new inference attempt, not reconciliation of the previous result. */
public final class BpmnAgentRetry {
    private BpmnAgentRetry(){}
    public static boolean allowed(Work work){
        return "UNKNOWN".equals(work.state())&&"AGENT".equals(work.kind())&&
            Set.of("agent.execute","agent.rework","agent.review","agent.integrate","collective.review","collective.integrate").contains(work.operation())&&
            work.attempts()>=1&&work.attempts()<BpmnDispatchPolicy.MAX_ATTEMPTS;
    }
    private static List<Object> previous(Map<String,Object> result){
        Object meta=result.get("_sdd");
        if(meta instanceof Map<?,?> m&&m.get("agentRetryHistory") instanceof List<?> rows)return new ArrayList<>(rows);
        return new ArrayList<>();
    }
    static String correction(Map<String,Object> result){
        Set<String> hints=new LinkedHashSet<>();
        for(Object entry:previous(result))if(entry instanceof Map<?,?> row){
            String code=Objects.toString(row.get("failureCode"),"");
            hints.add(BpmnAgentPatch.correction(code));
            hints.add(BpmnCollectiveReview.correction(code));
        }
        hints.remove("");
        return String.join(" ",hints);
    }
    static Map<String,Object> automatic(int attempt,String failure,String inputHash){
        return Map.of("_sdd",Map.of("agentRetryHistory",List.of(Map.of("previousAttempt",attempt,"failureCode",failure,
            "actor",RuntimeAdmission.WORKER,"time",Instant.now().toString(),"inputSha256",inputHash,"decision",failure.startsWith("bpmn-collective-")?"CORRECT_COLLECTIVE_RESPONSE":"CORRECT_REJECTED_PATCH"))));
    }
    public static Map<String,Object> record(Work work,String actor,String reason){
        if(!allowed(work)||reason==null||reason.isBlank()||reason.length()>1000)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        Input.rejectKeyMaterial(reason);
        List<Object> history=previous(work.result());
        if(history.size()>=BpmnDispatchPolicy.MAX_ATTEMPTS-1)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        history.add(Map.of("previousAttempt",work.attempts(),"failureCode",Objects.toString(work.failureCode(),"unknown"),
            "actor",actor,"reason",reason,"time",Instant.now().toString(),"inputSha256",work.inputSha256(),"decision",!BpmnAgentPatch.correction(work.failureCode()).isEmpty()?"CORRECT_REJECTED_PATCH":
            !BpmnCollectiveReview.correction(work.failureCode()).isEmpty()?"RETRY_COLLECTIVE_RESPONSE":"DISCARD_UNKNOWN_RESULT_AND_RETRY_INFERENCE"));
        return Map.of("_sdd",Map.of("agentRetryHistory",List.copyOf(history)));
    }
    public static Map<String,Object> preserve(Map<String,Object> prior,Map<String,Object> evidence){
        List<Object> history=previous(prior);
        if(history.isEmpty())return evidence;
        var merged=new LinkedHashMap<>(evidence);merged.put("agentRetryHistory",List.copyOf(history));return merged;
    }
}
