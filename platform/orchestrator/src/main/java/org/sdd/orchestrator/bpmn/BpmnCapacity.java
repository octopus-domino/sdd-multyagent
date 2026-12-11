package org.sdd.orchestrator.bpmn;

import java.util.Set;
import java.util.function.Supplier;
import org.sdd.common.ApiError;

/** Only synchronous admission refusals are safe to retry. Never replay uncertain inference or writes. */
final class BpmnCapacity {
    private static final Set<String> REFUSED=Set.of(
        "model-gateway-http-429-gateway-busy","model-gateway-http-429-model-busy");
    private BpmnCapacity(){}
    static <T> T inference(Supplier<T> request){
        return bounded(request,REFUSED,Thread::sleep);
    }
    static <T> T directory(Supplier<T> request){
        return bounded(request,Set.of("kaneo-upstream-http-429"),Thread::sleep);
    }
    interface Delay { void pause(long millis) throws InterruptedException; }
    static <T> T bounded(Supplier<T> request,Set<String> codes,Delay delay){
        for(int attempt=0;;attempt++){
            try{return request.get();}
            catch(ApiError error){
                if(attempt>=3||error.status().value()!=429||!codes.contains(error.code()))throw error;
                try{delay.pause(750L<<attempt);}
                catch(InterruptedException stopped){
                    Thread.currentThread().interrupt();
                    throw ApiError.unavailable("request-interrupted");
                }
            }
        }
    }
}
