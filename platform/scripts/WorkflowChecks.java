import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.sdd.orchestrator.Workflow;

/** Независимые проверки автомата на Java 21 без Spring, Maven и базы данных. */
public final class WorkflowChecks {
    /** Фиксированный учебный пакет. */
    private static final UUID PACKAGE=UUID.fromString("00000000-0000-0000-0000-000000000001");
    /** Количество реально пройденных условий. */
    private static int checks;
    /** Вспомогательный класс не имеет экземпляров. */
    private WorkflowChecks() {}
    /** Проверяет условие и учитывает его только при успехе. */
    private static void check(boolean ok) {
        if(!ok) throw new AssertionError("check "+checks);
        checks++;
    }
    /** Проверяет обязательный отказ перехода. */
    private static void rejects(Runnable action) {
        try { action.run(); throw new AssertionError("expected rejection"); }
        catch(IllegalStateException expected) { checks++; }
    }
    /** Создаёт новую учебную историю. */
    private static Workflow.Run initial() {
        return Workflow.afterArtifactApproval(Workflow.create(UUID.randomUUID(),"US-DEMO","service","story","query",true,"author","workflow"));
    }
    /** Формирует искусственный результат для текущего задания, без вызова модели. */
    private static Workflow.Draft draft(Workflow.Run run) {
        var step=Workflow.STEPS.get(run.step());
        String content="draft "+step.id()+" "+run.attempts();
        return new Workflow.Draft(step.id(),step.role(),step.stage(),run.attempts(),content,
                Workflow.hash(content),"fixture","a".repeat(64),"b".repeat(64),
                new Workflow.Validation("fixture-receipt",run.snapshotSha256(),"c".repeat(64),"d".repeat(64),"PASS",
                        java.util.List.of(new Workflow.ValidationCheck("FIXTURE","test","PASS","bundle","Synthetic transition only"))));
    }
    /** Выполняет только чистые переходы до человеческой контрольной точки. */
    private static Workflow.Run toGate(Workflow.Run run) {
        if("STORY".equals(run.approvalPhase()))run=Workflow.afterArtifactApproval(run);
        while(run.status()==Workflow.Status.READY) {
            var claimed=Workflow.claim(run);
            check(claimed.version()==run.version()+1);
            run=Workflow.validatedSuccess(claimed,PACKAGE,draft(claimed));
            check(run.version()==claimed.version()+1);
            check("ARTIFACT".equals(run.approvalPhase()));
            run=Workflow.afterArtifactApproval(run);
        }
        check(run.status()==Workflow.Status.WAITING_HUMAN);
        return run;
    }
    /** Применяет учебное решение отдельной идентичности. */
    private static Workflow.Run approve(Workflow.Run run) {
        if(run.stage()==Workflow.Stage.IMPLEMENT) {
            run=Workflow.decide(run,"qa-human",run.snapshotSha256(),"QA_PASS","TEST-EVIDENCE",null,null);
        }
        return Workflow.decide(run,"human",run.snapshotSha256(),"APPROVE","TEST-EVIDENCE","TEST-EXTERNAL",null);
    }
    /** Проверяет граф, границы согласования, повтор, возврат на доработку и исчерпание бюджета. */
    public static void main(String[] args) {
        Set<String> seen=new HashSet<>(),roles=new HashSet<>();
        for(var step:Workflow.STEPS) {
            check(seen.containsAll(step.inputs()));
            check(seen.add(step.id()));
            roles.add(step.role());
        }
        check(roles.size()==8);
        var start=initial();
        rejects(()->Workflow.decide(start,"human",start.snapshotSha256(),"APPROVE","x","y",null));
        var claimed=Workflow.claim(start);
        rejects(()->Workflow.claim(claimed));
        var acceptedDraft=draft(claimed);
        var rejectedDraft=new Workflow.Draft(acceptedDraft.stepId(),acceptedDraft.role(),acceptedDraft.stage(),
                acceptedDraft.attempt(),acceptedDraft.content(),acceptedDraft.sha256(),acceptedDraft.modelRevision(),
                acceptedDraft.modelSha256(),acceptedDraft.contractSha256(),
                new Workflow.Validation(null,claimed.snapshotSha256(),"c".repeat(64),null,"ERROR",java.util.List.of()));
        rejects(()->Workflow.validatedSuccess(claimed,PACKAGE,rejectedDraft));
        var invalid=Workflow.validationFailed(claimed,PACKAGE,rejectedDraft);
        check(invalid.status()==Workflow.Status.BLOCKED && invalid.current().isEmpty() && invalid.history().size()==1);
        check(Workflow.retry(invalid).contextPackageId().equals(PACKAGE));
        var blocked=Workflow.block(claimed,"fixture-failure");
        check(blocked.status()==Workflow.Status.BLOCKED && blocked.attempts()==1);
        var retry=Workflow.retry(blocked);
        check(retry.status()==Workflow.Status.READY && retry.attempts()==1);
        var gate=toGate(retry);
        check(gate.stage()==Workflow.Stage.DESIGN && gate.current().size()==7);
        rejects(()->Workflow.claim(gate));
        rejects(()->Workflow.decide(gate,"author",gate.snapshotSha256(),"APPROVE","x","y",null));
        rejects(()->Workflow.decide(gate,"human","invalid","APPROVE","x","y",null));
        rejects(()->Workflow.decide(gate,"human",gate.snapshotSha256(),"APPROVE","x",null,null));
        rejects(()->Workflow.decide(gate,"human",gate.snapshotSha256(),"APPROVE","", "y",null));
        rejects(()->Workflow.decide(gate,"human",gate.snapshotSha256(),"REWORK","x",null,null));
        var rework=Workflow.decide(gate,"human",gate.snapshotSha256(),"REWORK","x",null,"исправить");
        check(rework.current().isEmpty() && rework.history().size()==7 && rework.step()==0);
        var gate2=toGate(rework);
        check(!gate2.snapshotSha256().equals(gate.snapshotSha256()) && gate2.history().size()==14);
        var implementation=toGate(approve(gate2));
        check(implementation.stage()==Workflow.Stage.IMPLEMENT && implementation.current().size()==13);
        rejects(()->Workflow.decide(implementation,"human",implementation.snapshotSha256(),"APPROVE","x",null,null));
        var failed=Workflow.decide(implementation,"qa-human",implementation.snapshotSha256(),"QA_FAIL","x",null,null);
        rejects(()->Workflow.decide(failed,"human",failed.snapshotSha256(),"APPROVE","x",null,null));
        rejects(()->Workflow.decide(failed,"qa-human",failed.snapshotSha256(),"QA_PASS","x",null,null));
        var accepted=Workflow.decide(implementation,"qa-human",implementation.snapshotSha256(),"QA_PASS","receipt-a",null,null);
        rejects(()->Workflow.decide(accepted,"human",accepted.snapshotSha256(),"APPROVE","receipt-b",null,null));
        rejects(()->Workflow.decide(accepted,"qa-human",accepted.snapshotSha256(),"APPROVE","receipt-a",null,null));
        var release=toGate(approve(implementation));
        var local=toGate(Workflow.create(UUID.randomUUID(),"US","service","story","query",false,"author","workflow"));
        var localImpl=toGate(Workflow.decide(local,"human",local.snapshotSha256(),"APPROVE","x",null,"Локальное изменение",false));
        check(localImpl.current().size()==12 && localImpl.current().stream().noneMatch(d->d.stepId().equals("architecture-review")));
        check(release.stage()==Workflow.Stage.RELEASE && release.current().size()==16);
        var complete=approve(release);
        check(complete.status()==Workflow.Status.COMPLETE && complete.history().size()==23);
        check(complete.decisions().size()==5 && complete.attempts()==24);
        rejects(()->Workflow.claim(complete));
        var busy=Workflow.claim(initial());
        rejects(()->Workflow.succeed(busy,PACKAGE,new Workflow.Draft("bad","bad",Workflow.Stage.DESIGN,1,
                "x",Workflow.hash("x"),"fixture","a","b")));
        var repeated=initial();
        for(int i=0;i<Workflow.MAX_ATTEMPTS;i++) {
            repeated=Workflow.block(Workflow.claim(repeated),"failure");
            if(i+1<Workflow.MAX_ATTEMPTS) repeated=Workflow.retry(repeated);
        }
        var exhausted=repeated;
        rejects(()->Workflow.retry(exhausted));
        System.out.println("PASS: "+checks+" workflow assertions");
    }
}
