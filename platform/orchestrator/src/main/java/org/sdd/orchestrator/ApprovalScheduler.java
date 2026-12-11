package org.sdd.orchestrator;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Восстанавливает задачи и обрабатывает сроки с ограниченной циклической выборкой.
 * Никаких внешних рассылок, автоматических утверждений или исполнения агента.
 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="sdd.bpmn.cutover.enabled",havingValue="false",matchIfMissing=true)
public final class ApprovalScheduler {
    private static final Logger LOG=LoggerFactory.getLogger(ApprovalScheduler.class);
    private final ApprovalEngine engine;
    private final OrchestratorSettings settings;
    private UUID cursor;
    public ApprovalScheduler(ApprovalEngine engine,OrchestratorSettings settings) {this.engine=engine;this.settings=settings;}
    @Scheduled(fixedDelayString="${approval.poll-ms:30000}")
    public void tick() {
        try {
            var ids=engine.dueRuns(settings.scope(),cursor);
            for(UUID id:ids) {
                try{engine.synchronize(settings.scope(),id);}
                catch(RuntimeException e){LOG.warn("Approval synchronization blocked for run={}",id);}
                cursor=id;
            }
            if(ids.size()<30)cursor=null;
        }catch(RuntimeException e){LOG.warn("Approval scheduler blocked; inspect local service");}
    }
}
