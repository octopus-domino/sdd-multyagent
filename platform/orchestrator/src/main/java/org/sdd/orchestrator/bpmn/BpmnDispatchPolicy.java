package org.sdd.orchestrator.bpmn;

import java.util.Set;
import org.sdd.common.ApiError;

/** Only a locally rejected completed model response may be regenerated within the step budget. Never replay uncertain inference or writes. */
public final class BpmnDispatchPolicy {
    public static final int MAX_ATTEMPTS=3;

    private BpmnDispatchPolicy(){}
    public static boolean readOnly(String operation){return RecoveryPolicy.of(operation)==RecoveryPolicy.READ;}
    public static boolean retry(String operation,int attempt,RuntimeException failure){
        if(attempt==1&&correctable(operation,failure))return true;
        return readOnly(operation)&&attempt<MAX_ATTEMPTS&&failure instanceof ApiError e
            &&Set.of(429,502,503,504).contains(e.status().value());
    }
    static boolean correctable(String operation,RuntimeException failure){
        if(failure instanceof ApiError local&&local.status().value()==400&&"bpmn-assembly-object-facts".equals(local.code())&&
            Set.of("agent.execute","agent.rework","agent.integrate","collective.integrate").contains(operation))return true;
        if(Set.of("agent.rework","agent.integrate","collective.integrate").contains(operation)
            &&failure instanceof ApiError rejected&&rejected.status().value()==400
            &&!"bpmn-agent-assembled-artifact-limit".equals(rejected.code())
            &&!BpmnAgentPatch.correction(rejected.code()).isEmpty())return true;
        if(Set.of("collective.review","collective.integrate","agent.integrate","agent.rework").contains(operation)
            &&failure instanceof ApiError e&&e.status().value()==400
            &&(e.code().startsWith("bpmn-collective-reply-")||"bpmn-collective-resolution-unproven".equals(e.code()))
            &&!BpmnCollectiveReview.correction(e.code()).isEmpty())return true;
        return false;
    }
    public static int delaySeconds(int attempt){return Math.min(60,5*(1<<Math.min(3,Math.max(0,attempt-1))));}
    public static String failureCode(RuntimeException failure){
        if(failure instanceof ApiError e&&e.code()!=null&&e.code().matches("[a-z0-9-]{1,100}"))return e.code();
        return "bpmn-internal-failure";
    }
}
