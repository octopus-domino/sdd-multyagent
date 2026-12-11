package org.sdd.orchestrator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** Детерминированный автомат. Не содержит HTTP, SQL, моделей или полномочий на внешние действия. */
public final class Workflow {
    /** Максимум сетевых попыток на всю историю, включая ошибки и доработки. */
    public static final int MAX_ATTEMPTS = 48;
    /** Максимум возвратов на доработку каждого этапа. */
    public static final int MAX_REWORK = 2;

    /** Состояние исполнения, не свидетельство фактической готовности продукта. */
    public enum Status { READY, RUNNING, WAITING_HUMAN, BLOCKED, COMPLETE }
    /** Три контрольные точки. */
    public enum Stage { DESIGN, IMPLEMENT, RELEASE }
    /** Ролевые задания и явно разрешённые входные результаты. */
    public record Step(String id, String role, Stage stage, String instruction, List<String> inputs) {}
    /** Результат модели: всегда проект, даже если в тексте есть утверждение об успехе. */
    public record Draft(String stepId, String role, Stage stage, int attempt, String content, String sha256,
                        String modelRevision, String modelSha256, String contractSha256, Validation validation,
                        Integer reusedFromAttempt,String editedBy,Integer editedFromAttempt) {
        public Draft(String stepId,String role,Stage stage,int attempt,String content,String sha256,
                     String modelRevision,String modelSha256,String contractSha256,Validation validation,Integer reusedFromAttempt) {
            this(stepId,role,stage,attempt,content,sha256,modelRevision,modelSha256,contractSha256,
                validation,reusedFromAttempt,null,null);
        }
        public Draft(String stepId,String role,Stage stage,int attempt,String content,String sha256,
                     String modelRevision,String modelSha256,String contractSha256,Validation validation) {
            this(stepId,role,stage,attempt,content,sha256,modelRevision,modelSha256,contractSha256,validation,null);
        }
        /** Конструктор прежних синтетических тестов автомата; не используется исполнителем агента. */
        public Draft(String stepId,String role,Stage stage,int attempt,String content,String sha256,
                     String modelRevision,String modelSha256,String contractSha256) {
            this(stepId,role,stage,attempt,content,sha256,modelRevision,modelSha256,contractSha256,null);
        }
    }
    /** Доверенный результат автоматизированных проверок, не поле ответа модели. */
    public record Validation(String receiptId,String snapshotSha256,String policySha256,String bundleSha256,
                             String status,List<ValidationCheck> checks) {}
    /** Нормализованное замечание валидатора. */
    public record ValidationCheck(String ruleId,String validator,String status,String location,String message) {}
    /** Зафиксированное решение человека по точному набору результатов. */
    public record Decision(Stage stage, String decision, String actor, String snapshotSha256,
                           String evidenceRef, String externalRef, String feedback, Boolean architectureReviewRequired) {}
    /** Полное неизменяемое состояние процесса, сериализуемое в PostgreSQL. */
    public record Run(UUID id, String storyId, String service, String story, String query,
                      boolean externalApprovalRequired, String creator, String workflowSha256,
                      UUID contextPackageId, int version, Status status, int step, int attempts,
                      String failure, List<Draft> current, List<Draft> history, List<Decision> decisions,
                      Integer graphVersion,List<Draft> reuse,Boolean stageGate) {
        public Run {
            graphVersion=graphVersion==null?1:graphVersion;
            if(graphVersion<1||graphVersion>4)throw new IllegalArgumentException("Unknown graph version");
            stageGate=graphVersion<3?status==Status.WAITING_HUMAN:Boolean.TRUE.equals(stageGate);
            reuse=reuse==null?List.of():List.copyOf(reuse);
        }
        /** Текущий этап; завершённый процесс сохраняет последний этап для отображения. */
        public Stage stage() { var graph=steps(this);return graph.get(Math.min(step,graph.size()-1)).stage(); }
        /** Human checkpoints: story, individual artifact, then stage gate. */
        public String approvalPhase() {
            if(status!=Status.WAITING_HUMAN)return "NONE";
            if(graphVersion<3||stageGate)return "GATE";
            if(graphVersion==4&&step==0&&!current.isEmpty()&&!requirementsReviewed())return "REVIEW";
            return current.isEmpty()?"STORY":"ARTIFACT";
        }
        /** Review belongs to this exact revision, not merely the step or content hash. */
        public boolean requirementsReviewed() {
            if(current.isEmpty()||!"requirements".equals(current.getFirst().stepId()))return false;
            Draft draft=current.getFirst();
            String key="artifact:requirements:"+draft.attempt()+":"+draft.sha256();
            return decisions.stream().anyMatch(d->"REVIEWED".equals(d.decision())&&key.equals(d.evidenceRef()));

        }
        /** Архитектурное ревью по умолчанию обязательно; исключение утверждается человеком на этапе проектирования. */
        public boolean requiresArchitectureReview() {
            return decisions.stream().filter(d->d.stage()==Stage.DESIGN && "APPROVE".equals(d.decision()))
                .reduce((first,last)->last).map(d->!Boolean.FALSE.equals(d.architectureReviewRequired())).orElse(true);
        }
        /** Контрольная сумма содержания и редакций текущих результатов и источника знаний. */
        public String snapshotSha256() {
            StringBuilder value = new StringBuilder(workflowSha256).append('|').append(id)
                    .append('|').append(hash(story)).append('|').append(contextPackageId).append('|').append(stage());
            for (Draft draft : current) value.append('|').append(draft.stepId()).append(':')
                    .append(draft.attempt()).append(':').append(draft.sha256()).append(':')
                    .append(draft.modelSha256()).append(':').append(draft.contractSha256())
                    .append(':').append(draft.validation()==null?"legacy":draft.validation().policySha256()+":"+draft.validation().bundleSha256()+":"+draft.validation().receiptId());
            return hash(value.toString());
        }
    }

    /** Граф пилота: все зависимости относятся к ранее выполненным шагам.
     * Ревью выполняет иная роль; формальное утверждение остаётся у людей. */
    public static final List<Step> LEGACY_STEPS = List.of(
            new Step("requirements","analyst",Stage.DESIGN,
                    "Подготовь проект ТЗ: требования с ID, сценарии, ошибки, критерии приёмки, открытые вопросы.",List.of()),
            new Step("architecture","architect",Stage.DESIGN,
                    "Проект архитектуры, влияние, альтернативы, ADR, границы доверия и проект API First. Не утверждай решения.",List.of("requirements")),
            new Step("test-plan","qa",Stage.DESIGN,
                    "Независимые сценарии, ожидаемые результаты и способы проверки. Проверь требования и архитектуру.",List.of("requirements","architecture")),
            new Step("contract-tests","sdet",Stage.DESIGN,
                    "План автоматизации и контрактных тестов до реализации; замечания к контракту.",List.of("requirements","architecture","test-plan")),
            new Step("implementation-plan","lead",Stage.DESIGN,
                    "Ревью проектных материалов, зависимости, декомпозиция, блокеры и план реализации.",List.of("requirements","architecture","test-plan","contract-tests")),
            new Step("code","developer",Stage.IMPLEMENT,
                    "Проект читаемого Java-кода и документации. Опиши требования к модульным тестам; файлы тестов создаются на automated-tests. Не заявляй о сборке или запуске.",List.of("requirements","architecture","implementation-plan")),
            new Step("automated-tests","sdet",Stage.IMPLEMENT,
                    "Проект независимых автотестов по утверждённым сценариям и контракту; не изменяй ожидаемые результаты.",List.of("architecture","test-plan","contract-tests","code")),
            new Step("quality-review","qa",Stage.IMPLEMENT,
                    "Независимое ревью кода и автотестов: покрытие, отрицательные сценарии, замечания и недостающие доказательства.",List.of("requirements","test-plan","code","automated-tests")),
            new Step("developer-review","developer",Stage.IMPLEMENT,
                    "Отдельный сеанс технического ревью проекта кода: алгоритмы, читаемость, комментарии, модульные тесты. Это консультация, не независимое человеческое утверждение.",List.of("requirements","code","automated-tests")),
            new Step("architecture-review","architect",Stage.IMPLEMENT,
                    "Проверь проект реализации на соответствие ADR, API, требованиям безопасности и архитектурным ограничениям.",List.of("architecture","code","automated-tests","quality-review")),
            new Step("pr-review","lead",Stage.IMPLEMENT,
                    "ИТ-лид владеет ревью Pull Request: консолидация замечаний, проверка технической готовности и перечня обязательных доказательств. Не сливай изменения; отрицательная оценка QA блокирует готовность.",List.of("code","automated-tests","quality-review","developer-review","architecture-review")),
            new Step("deployment","devops",Stage.RELEASE,
                    "Проект скриптов, плана поставки, проверок и отката; никаких действий в средах.",List.of("architecture","implementation-plan","code","quality-review","pr-review")),
            new Step("runbook","operations",Stage.RELEASE,
                    "Проект руководства сопровождения, наблюдаемость, диагностика и отказоустойчивость.",List.of("requirements","architecture","deployment")),
            new Step("release-review","lead",Stage.RELEASE,
                    "Сводное ревью готовности, риски, блокеры и необходимые фактические доказательства; не разрешай поставку.",List.of("quality-review","pr-review","deployment","runbook"))
    );

    /** V2: самостоятельные ADR, модель, API; старый граф остаётся для чтения истории. */
    public static final List<Step> STEPS = List.of(
        LEGACY_STEPS.get(0),
        new Step("architecture","architect",Stage.DESIGN,
            "Подготовь только ADR: варианты, ограничения, решение, обоснование и границы доверия. Без файлов модели/API.",List.of("requirements")),
        new Step("architecture-model","architect",Stage.DESIGN,
            "Подготовь самостоятельную архитектурную модель, интерфейсы и идентификаторы будущих операций. Без OpenAPI.",List.of("requirements","architecture")),
        new Step("api","architect",Stage.DESIGN,
            "Подготовь самостоятельный контракт OpenAPI по принятой модели и ADR либо обоснованное решение об отсутствии изменения API. Не переписывай модель.",List.of("requirements","architecture","architecture-model")),
        new Step("test-plan","qa",Stage.DESIGN,LEGACY_STEPS.get(2).instruction(),List.of("requirements","architecture","architecture-model","api")),
        new Step("contract-tests","sdet",Stage.DESIGN,LEGACY_STEPS.get(3).instruction(),List.of("requirements","architecture","api","test-plan")),
        new Step("implementation-plan","lead",Stage.DESIGN,LEGACY_STEPS.get(4).instruction(),List.of("requirements","architecture","architecture-model","api","test-plan","contract-tests")),
        new Step("code","developer",Stage.IMPLEMENT,LEGACY_STEPS.get(5).instruction(),List.of("requirements","architecture","architecture-model","api","implementation-plan")),
        new Step("automated-tests","sdet",Stage.IMPLEMENT,LEGACY_STEPS.get(6).instruction(),List.of("architecture","api","test-plan","contract-tests","code")),
        LEGACY_STEPS.get(7),LEGACY_STEPS.get(8),
        new Step("architecture-review","architect",Stage.IMPLEMENT,LEGACY_STEPS.get(9).instruction(),List.of("architecture","architecture-model","api","code","automated-tests","quality-review")),
        LEGACY_STEPS.get(10),
        new Step("deployment","devops",Stage.RELEASE,LEGACY_STEPS.get(11).instruction(),List.of("architecture","architecture-model","api","implementation-plan","code","quality-review","pr-review")),
        LEGACY_STEPS.get(12),LEGACY_STEPS.get(13));

    public static List<Step> steps(Run run) {return run.graphVersion()>=2?STEPS:LEGACY_STEPS;}
    public static String bundleVersion(Run run) {return run.graphVersion()>=2?"2.0":"1.0";}

    /** Вспомогательный класс не имеет экземпляров. */
    private Workflow() {}

    /** Версия 3 начинает работу с отдельного согласования истории. */
    public static Run create(UUID id, String storyId, String service, String story, String query,
                             boolean external, String creator, String workflowSha256) {
        return new Run(id,storyId,service,story,query,external,creator,workflowSha256,null,0,
                Status.WAITING_HUMAN,0,0,null,List.of(),List.of(),List.of(),3,List.of(),false);
    }

    /** Версия 4 принимает историю от владельца продукта и требует первичного ревью ТЗ. */
    public static Run createProductStory(UUID id, String storyId, String service, String story, String query,
                                         boolean external, String creator, String workflowSha256) {
        return new Run(id,storyId,service,story,query,external,creator,workflowSha256,null,0,
                Status.READY,0,0,null,List.of(),List.of(),List.of(),4,List.of(),false);
    }

    /** Захватывает одну попытку до внешнего вызова. */
    public static Run claim(Run run) {
        require(run.status() == Status.READY && run.attempts() < MAX_ATTEMPTS, "not-ready");
        return copy(run, Status.RUNNING,run.step(),run.attempts()+1,null,run.contextPackageId(),
                run.current(),run.history(),run.decisions());
    }

    /** Записывает результат и останавливается на границе этапа. */
    public static Run succeed(Run run, UUID packageId, Draft draft) {
        require(run.status() == Status.RUNNING, "not-running");
        var graph=steps(run);
        Step step = graph.get(run.step());
        require(draft.stepId().equals(step.id()) && draft.role().equals(step.role())
                && draft.stage() == step.stage() && draft.attempt() == run.attempts()
                && draft.sha256().equals(hash(draft.content())), "invalid-draft");
        require(packageId != null && (run.contextPackageId()==null || run.contextPackageId().equals(packageId)), "context-changed");
        List<Draft> current = append(run.current(),draft);
        List<Draft> history = append(run.history(),draft);
        if(run.graphVersion()>=3)
            return copy(run,Status.WAITING_HUMAN,run.step(),run.attempts(),null,packageId,current,history,
                run.decisions(),withoutReuse(run,step.id()),false);
        int next = run.step()+1;
        if(next<graph.size() && "architecture-review".equals(graph.get(next).id()) && !run.requiresArchitectureReview()) next++;
        boolean gate = next == graph.size() || graph.get(next).stage() != step.stage();
        boolean exhausted=!gate && run.attempts()>=MAX_ATTEMPTS;
        return copy(run,gate ? Status.WAITING_HUMAN : exhausted ? Status.BLOCKED : Status.READY,gate ? run.step() : next,
                run.attempts(),exhausted?"attempt-budget-exhausted":null,packageId,current,history,run.decisions(),
                withoutReuse(run,step.id()));
    }

    /** Called only by ApprovalEngine after all current immutable BPMN rounds are proven APPROVED.
     * No human task or model may call this transition directly. */
    public static Run afterArtifactApproval(Run run) {
        require(run.graphVersion()>=3&&run.status()==Status.WAITING_HUMAN&&!run.stageGate()&&!"REVIEW".equals(run.approvalPhase()),"artifact-approval-conflict");
        if(run.current().isEmpty()) {
            require(run.graphVersion()==3&&run.step()==0&&run.attempts()==0,"story-approval-conflict");
            return copy(run,Status.READY,0,run.attempts(),null,run.contextPackageId(),run.current(),
                run.history(),run.decisions(),run.reuse(),false);
        }
        var graph=steps(run);
        require(run.current().getLast().stepId().equals(graph.get(run.step()).id()),"artifact-approval-step");
        int next=run.step()+1;
        if(next<graph.size()&&"architecture-review".equals(graph.get(next).id())&&!run.requiresArchitectureReview())next++;
        boolean gate=next==graph.size()||graph.get(next).stage()!=run.stage();
        boolean exhausted=!gate&&run.attempts()>=MAX_ATTEMPTS;
        return copy(run,gate?Status.WAITING_HUMAN:exhausted?Status.BLOCKED:Status.READY,
            gate?run.step():next,run.attempts(),exhausted?"attempt-budget-exhausted":null,
            run.contextPackageId(),run.current(),run.history(),run.decisions(),run.reuse(),gate);
    }

    /** The analyst explicitly hands the exact reviewed revision to the formal approval route. */
    public static Run submitRequirementsReview(Run run,String actor,String snapshot,int attempt,String sha,String comment) {
        require(run.graphVersion()==4&&"REVIEW".equals(run.approvalPhase())&&!run.creator().equals(actor)
            &&run.snapshotSha256().equals(snapshot),"requirements-review-conflict");
        Draft draft=run.current().getFirst();
        require(draft.attempt()==attempt&&draft.sha256().equals(sha)&&draft.validation()!=null
            &&"PASS".equals(draft.validation().status()),"requirements-review-revision");
        Decision reviewed=new Decision(Stage.DESIGN,"REVIEWED",actor,snapshot,
            "artifact:requirements:"+attempt+":"+sha,null,comment,null);
        return copy(run,Status.WAITING_HUMAN,0,run.attempts(),null,run.contextPackageId(),
            run.current(),run.history(),append(run.decisions(),reviewed),run.reuse(),false);
    }

    /** Explicit human revision of the requirements, after a real validator receipt.
     * Requirements are upstream of the design; all later current results become historical. */
    static Run editRequirements(Run run,String actor,Draft original,Draft edited,String reason) {
        require(run.graphVersion()>=3&&run.stage()==Stage.DESIGN
            &&(run.status()==Status.WAITING_HUMAN||run.status()==Status.BLOCKED),"requirements-edit-state");
        require(!run.creator().equals(actor)&&run.attempts()<MAX_ATTEMPTS&&reason!=null&&!reason.isBlank(),
            "requirements-edit-identity");
        require(!run.current().isEmpty()&&run.current().getFirst().equals(original)
            &&"requirements".equals(original.stepId())&&"requirements".equals(edited.stepId())
            &&"analyst".equals(edited.role())&&edited.stage()==Stage.DESIGN
            &&edited.attempt()==run.attempts()+1&&actor.equals(edited.editedBy())
            &&java.util.Objects.equals(edited.editedFromAttempt(),original.attempt())
            &&!original.sha256().equals(edited.sha256())&&hash(edited.content()).equals(edited.sha256()),
            "requirements-edit-revision");
        require(edited.validation()!=null&&"PASS".equals(edited.validation().status())
            &&edited.validation().receiptId()!=null&&run.snapshotSha256().equals(edited.validation().snapshotSha256()),
            "requirements-edit-validation");
        Decision decision=new Decision(Stage.DESIGN,"EDIT",actor,run.snapshotSha256(),
            "artifact:requirements:"+original.attempt()+":"+original.sha256(),null,reason,null);
        return copy(run,Status.WAITING_HUMAN,0,edited.attempt(),null,run.contextPackageId(),List.of(edited),
            append(run.history(),edited),append(run.decisions(),decision),List.of(),false);
    }

    /** Только проверенный пакет передаётся следующему агенту. */
    public static Run validatedSuccess(Run run, UUID packageId,Draft draft) {
        require(draft.validation()!=null && "PASS".equals(draft.validation().status())
                && draft.validation().receiptId()!=null && draft.validation().snapshotSha256().equals(run.snapshotSha256()),
                "artifact-validation-required");
        return succeed(run,packageId,draft);
    }

    /** Отклонённый результат сохраняется в истории, но не становится входом других ролей. */
    public static Run validationFailed(Run run, UUID packageId,Draft draft) {
        require(run.status()==Status.RUNNING && draft.validation()!=null && !"PASS".equals(draft.validation().status()),"invalid-validation-failure");
        Step step=steps(run).get(run.step());
        require(step.id().equals(draft.stepId()) && step.role().equals(draft.role()) && step.stage()==draft.stage()
                && draft.attempt()==run.attempts() && hash(draft.content()).equals(draft.sha256()),"invalid-draft");
        require(packageId!=null && (run.contextPackageId()==null || run.contextPackageId().equals(packageId)), "context-changed");
        return copy(run,Status.BLOCKED,run.step(),run.attempts(),"artifact-validation-failed",packageId,
                run.current(),append(run.history(),draft),run.decisions(),withoutReuse(run,step.id()));
    }

    /** Блокирует выполнение без автоматического повтора. */
    public static Run block(Run run, String reason) {
        require(run.status()==Status.RUNNING, "not-running");
        return copy(run,Status.BLOCKED,run.step(),run.attempts(),reason,run.contextPackageId(),
                run.current(),run.history(),run.decisions(),withoutReuse(run,steps(run).get(run.step()).id()));
    }

    /** Повтор требует решения оператора; бюджет не восстанавливается. */
    public static Run retry(Run run) {
        require(run.status()==Status.BLOCKED && run.attempts()<MAX_ATTEMPTS, "retry-not-allowed");
        return copy(run,Status.READY,run.step(),run.attempts(),null,run.contextPackageId(),
                run.current(),run.history(),run.decisions());
    }

    /** Возврат с выбранного шага текущего этапа; сохраняет проверенный префикс пакета. */
    public static Run reworkFrom(Run run,String actor,String snapshot,String stepId,int attempt,String sha,String feedback) {
        return reworkFrom(run,actor,snapshot,stepId,attempt,sha,feedback,java.util.Set.of());
    }

    /** Reuse candidates are derived server-side from trusted graph and actual references. */
    public static Run reworkFrom(Run run,String actor,String snapshot,String stepId,int attempt,String sha,String feedback,
                                 java.util.Set<String> independent) {
        var graph=steps(run);
        require(run.status()==Status.BLOCKED||run.status()==Status.WAITING_HUMAN,"rework-state");
        require(run.snapshotSha256().equals(snapshot)&&!run.creator().equals(actor)
                &&feedback!=null&&!feedback.isBlank(),"rework-identity");
        int index=-1;
        for(int i=0;i<graph.size();i++)if(graph.get(i).id().equals(stepId))index=i;
        require(index>=0&&index<=run.step()&&graph.get(index).stage()==run.stage(),"rework-step");
        Draft target=run.current().stream().filter(d->d.stepId().equals(stepId)).findFirst().orElse(null);
        if(target==null&&run.status()==Status.BLOCKED&&index==run.step())
            target=run.history().stream().filter(d->d.stepId().equals(stepId)).reduce((x,y)->y).orElse(null);
        require(target!=null&&target.attempt()==attempt&&target.sha256().equals(sha),"rework-revision");
        long count=run.decisions().stream().filter(d->d.stage()==run.stage()&&"REWORK".equals(d.decision())).count();
        require(count<MAX_REWORK&&run.attempts()<MAX_ATTEMPTS,"rework-limit");
        List<Draft> keep=new ArrayList<>(), reuse=new ArrayList<>();
        for(Draft d:run.current()) {
            int position=-1;
            for(int i=0;i<graph.size();i++)if(graph.get(i).id().equals(d.stepId()))position=i;
            require(position>=0,"unknown-step");
            if(position<index)keep.add(d);
            else if(position>index&&independent.contains(d.stepId())&&d.validation()!=null
                    &&"PASS".equals(d.validation().status())&&hash(d.content()).equals(d.sha256()))reuse.add(d);
        }
        Decision decision=new Decision(run.stage(),"REWORK",actor,snapshot,"artifact:"+stepId+":"+attempt+":"+sha,
                null,feedback,null);
        return copy(run,Status.READY,index,run.attempts(),null,run.contextPackageId(),
                List.copyOf(keep),run.history(),append(run.decisions(),decision),List.copyOf(reuse),false);
    }

    /** Применяет только решение по текущей контрольной точке и точному набору материалов. */
    public static Run decide(Run run, String actor, String snapshot, String decision,
                             String evidence, String external, String feedback) {
        return decide(run,actor,snapshot,decision,evidence,external,feedback,null);
    }

    /** Решение о проектировании фиксирует необходимость архитектурной проверки кода. */
    public static Run decide(Run run, String actor, String snapshot, String decision,
                             String evidence, String external, String feedback, Boolean architectureReviewRequired) {
        require(run.status()==Status.WAITING_HUMAN && (run.graphVersion()<3||run.stageGate()) && run.snapshotSha256().equals(snapshot), "gate-conflict");
        require(!run.creator().equals(actor), "independent-approval-required");
        require(evidence != null && !evidence.isBlank(), "evidence-required");
        Stage stage = run.stage();
        require(architectureReviewRequired==null || (stage==Stage.DESIGN && "APPROVE".equals(decision)), "classification-not-allowed");
        require(!Boolean.FALSE.equals(architectureReviewRequired) || (!run.externalApprovalRequired()
                && feedback!=null && !feedback.isBlank()),"architecture-skip-requires-justification");
        Decision item = new Decision(stage,decision,actor,snapshot,evidence,external,feedback,architectureReviewRequired);
        List<Decision> decisions = append(run.decisions(),item);
        if ("QA_PASS".equals(decision) || "QA_FAIL".equals(decision)) {
            require(stage==Stage.IMPLEMENT && run.decisions().stream().filter(d->d.stage()==Stage.IMPLEMENT
                    && d.snapshotSha256().equals(snapshot) && d.decision().startsWith("QA_")).count()<8,"qa-transition-rejected");
            require(!"QA_PASS".equals(decision) || run.decisions().stream().noneMatch(d->d.stage()==Stage.IMPLEMENT
                    && d.snapshotSha256().equals(snapshot) && "QA_FAIL".equals(d.decision())),"qa-failure-requires-rework");
            return copy(run,Status.WAITING_HUMAN,run.step(),run.attempts(),null,run.contextPackageId(),run.current(),run.history(),decisions);
        }
        if ("APPROVE".equals(decision)) {
            if(stage==Stage.IMPLEMENT) {
                Decision qa=run.decisions().stream().filter(d->d.stage()==Stage.IMPLEMENT && d.snapshotSha256().equals(snapshot)
                        && d.decision().startsWith("QA_")).reduce((first,last)->last).orElse(null);
                require(qa!=null && "QA_PASS".equals(qa.decision()) && !actor.equals(qa.actor()) && evidence.equals(qa.evidenceRef()),"independent-qa-pass-required");
            }
            require(stage!=Stage.DESIGN || !run.externalApprovalRequired()
                    || (external!=null && !external.isBlank()), "external-approval-required");
            int next = run.step()+1;
            boolean exhausted=next<steps(run).size() && run.attempts()>=MAX_ATTEMPTS;
            return copy(run,next==steps(run).size()?Status.COMPLETE:exhausted?Status.BLOCKED:Status.READY,next,run.attempts(),
                    exhausted?"attempt-budget-exhausted":null,run.contextPackageId(),run.current(),run.history(),decisions);
        }
        require("REWORK".equals(decision) && feedback!=null && !feedback.isBlank(), "feedback-required");
        long count=run.decisions().stream().filter(d->d.stage()==stage && "REWORK".equals(d.decision())).count();
        require(count<MAX_REWORK && run.attempts()<MAX_ATTEMPTS, "rework-limit");
        int first=0;
        while(steps(run).get(first).stage()!=stage) first++;
        List<Draft> keep=run.current().stream().filter(d->d.stage()!=stage).toList();
        return copy(run,Status.READY,first,run.attempts(),null,run.contextPackageId(),keep,run.history(),decisions,List.of(),false);
    }

    /** Вычисляет SHA-256 исходного UTF-8 текста. */
    public static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch(NoSuchAlgorithmException error) { throw new IllegalStateException("SHA-256 unavailable"); }
    }

    /** Создаёт следующую версию состояния, сохраняя исходную историю и границы. */
    private static Run copy(Run r, Status status,int step,int attempts,String failure,UUID packageId,
                            List<Draft> current,List<Draft> history,List<Decision> decisions) {
        return copy(r,status,step,attempts,failure,packageId,current,history,decisions,r.reuse());
    }
    private static Run copy(Run r, Status status,int step,int attempts,String failure,UUID packageId,
                            List<Draft> current,List<Draft> history,List<Decision> decisions,List<Draft> reuse) {
        return copy(r,status,step,attempts,failure,packageId,current,history,decisions,reuse,
            status==Status.WAITING_HUMAN&&r.stageGate());
    }
    private static Run copy(Run r, Status status,int step,int attempts,String failure,UUID packageId,
                            List<Draft> current,List<Draft> history,List<Decision> decisions,List<Draft> reuse,boolean stageGate) {
        return new Run(r.id(),r.storyId(),r.service(),r.story(),r.query(),r.externalApprovalRequired(),
                r.creator(),r.workflowSha256(),packageId,r.version()+1,status,step,attempts,failure,
                List.copyOf(current),List.copyOf(history),List.copyOf(decisions),r.graphVersion(),reuse,stageGate);
    }
    private static List<Draft> withoutReuse(Run r,String step) {
        return r.reuse().stream().filter(d->!d.stepId().equals(step)).toList();
    }

    /** Добавление без изменения предыдущей версии. */
    private static <T> List<T> append(List<T> old,T value) {
        List<T> next=new ArrayList<>(old);
        next.add(value);
        return List.copyOf(next);
    }

    /** Ошибка перехода с устойчивой причиной. */
    private static void require(boolean condition,String code) {
        if (!condition) throw new IllegalStateException(code);
    }
}
