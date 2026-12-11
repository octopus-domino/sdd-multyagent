package org.sdd.orchestrator.bpmn;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Polls the durable queue outside request threads. The runtime owns claims and all engine transitions. */
@Component
@ConditionalOnProperty(name={"sdd.bpmn.runtime.enabled","sdd.bpmn.product.enabled"},havingValue="true")
public final class BpmnWorkDispatcher {
    private static final Logger LOG=LoggerFactory.getLogger(BpmnWorkDispatcher.class);
    private final BpmnProcessRuntime runtime;
    public BpmnWorkDispatcher(BpmnProcessRuntime runtime){this.runtime=runtime;}
    @Scheduled(fixedDelay=2000,initialDelay=2000)
    public void tick(){
        try{runtime.dispatchTick();}
        catch(RuntimeException failure){LOG.warn("BPMN queue tick failed; next tick will recheck persisted state ({})",BpmnDispatchPolicy.failureCode(failure));}
    }
}
