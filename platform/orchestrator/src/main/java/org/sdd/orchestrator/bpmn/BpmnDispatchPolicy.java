package org.sdd.orchestrator.bpmn;

import java.util.Set;
import org.sdd.common.ApiError;

/** Retry only read-only calls. Unknown writes and model invocations need independent reconciliation. */
public final class BpmnDispatchPolicy {
    public static final int MAX_ATTEMPTS=3;
    private static final Set<String> READ_ONLY=Set.of("kaneo.story.read","git.pr.await");
    private BpmnDispatchPolicy(){}
    public static boolean readOnly(String operation){return READ_ONLY.contains(operation);}
    public static boolean retry(String operation,int attempt,RuntimeException failure){
        return readOnly(operation)&&attempt<MAX_ATTEMPTS&&failure instanceof ApiError e
            &&Set.of(429,502,503,504).contains(e.status().value());
    }
    public static int delaySeconds(int attempt){return Math.min(60,5*(1<<Math.min(3,Math.max(0,attempt-1))));}
    public static String failureCode(RuntimeException failure){
        if(failure instanceof ApiError e&&e.code()!=null&&e.code().matches("[a-z0-9-]{1,100}"))return e.code();
        return "bpmn-internal-failure";
    }
}
