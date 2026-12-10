package org.sdd.orchestrator;

import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.sdd.common.ApiError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Один локальный исполнитель: автоматически подбирает готовые шаги, но не проходит человеческие контрольные точки. */
@Component
public final class WorkflowWorker {
    /** Журнал не содержит содержания истории и ответов модели. */
    private static final Logger LOG=LoggerFactory.getLogger(WorkflowWorker.class);
    /** Единственный слот исполнителя; восстановление не допускается во время локального вызова. */
    private final ReentrantLock lock=new ReentrantLock();
    /** Настройки пилота. */
    private final OrchestratorSettings settings;
    /** Хранилище с оптимистическим контролем редакций. */
    private final RunStore store;
    /** Синхронизация задач согласования после перехода. */
    private final ApprovalEngine approvals;
    /** Исполнитель цифровых ролей. */
    private final AgentRuntime runtime;

    /** Подключает зависимости через конструктор. */
    public WorkflowWorker(OrchestratorSettings settings,RunStore store,AgentRuntime runtime,ApprovalEngine approvals) {
        this.settings=settings;
        this.store=store;
        this.runtime=runtime;
        this.approvals=approvals;
    }

    /** Один шаг на цикл; все сетевые действия выполняются вне транзакции. */
    @Scheduled(fixedDelayString="${orchestrator.poll-ms:1000}")
    public void poll() {
        if(!settings.workerEnabled() || !lock.tryLock()) return;
        try {
            Workflow.Run candidate=store.next(settings.scope(),runtime.workflowDigest());
            if(candidate==null) return;
            runtime.requireWorkflow(candidate);
            approvals.requireInputs(settings.scope(),candidate);
            Workflow.Run claimed=Workflow.claim(candidate);
            if(!store.replace(settings.scope(),candidate,claimed)) return;
            Workflow.Run result;
            try {
                AgentRuntime.Result generated=runtime.execute(claimed);
                result="PASS".equals(generated.draft().validation().status())
                        ?Workflow.validatedSuccess(claimed,generated.packageId(),generated.draft())
                        :Workflow.validationFailed(claimed,generated.packageId(),generated.draft());
            } catch(ApiError error) {
                // Машинный код зависимости не сохраняется: только стабильная категория отказа.
                result=Workflow.block(claimed,"dependency-or-validation-failed");
            } catch(RuntimeException error) {
                result=Workflow.block(claimed,"execution-failed");
            }
            boolean saved=store.replace(settings.scope(),claimed,result);
            LOG.info("workflow run={} step={} status={} persisted={}",claimed.id(),claimed.step(),result.status(),saved);
            if(saved&&result.status()==Workflow.Status.WAITING_HUMAN) {
                try{approvals.synchronize(settings.scope(),result.id());}catch(RuntimeException error){LOG.warn("Approval synchronization pending run={}",result.id());}
            }
        } catch(RuntimeException error) {
            LOG.warn("workflow polling failed; operator inspection required");
        } finally { lock.unlock(); }
    }

    /** Ручное восстановление после подтверждённой остановки прежнего процесса исполнения. */
    public Workflow.Run recover(UUID id,int expectedVersion) {
        if(!lock.tryLock()) throw new ApiError(HttpStatus.CONFLICT,"worker-active");
        try {
            Workflow.Run current=store.get(settings.scope(),id);
            runtime.requireWorkflow(current);
            if(current.version()!=expectedVersion || current.status()!=Workflow.Status.RUNNING)
                throw new ApiError(HttpStatus.CONFLICT,"recovery-conflict");
            Workflow.Run next=Workflow.block(current,"interrupted-requires-review");
            if(!store.replace(settings.scope(),current,next)) throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
            return next;
        } finally { lock.unlock(); }
    }
}
