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
    public record Counts(int technical,int content,int contentLimit,String preflight){}
    public record View(String status,int maxAttempts,boolean canRetry,int filled,int total,boolean canRebuild,
                       int pages,int savedChars,boolean parked,AgentTiming.Progress progress,Counts counts,boolean canRestore,String formatHint){
        View timed(AgentTiming.Progress p){return new View(status,maxAttempts,canRetry,filled,total,canRebuild,pages,savedChars,parked,p,counts,canRestore,formatHint);}
        View assembly(int done,int size,int pageCount,int chars,boolean saved){
            return new View(status,maxAttempts,canRetry,done,size,canRebuild,pageCount,chars,saved,progress,counts,canRestore,formatHint);
        }
    }
    private static final String RESTORE="OPERATOR_RESTORE_V1";

    // One explicit authorisation per completed local rejection, never an automatic retry window.
    static boolean canRestore(Work w){
        if(!"AGENT".equals(w.kind())||!"UNKNOWN".equals(w.state())||w.attempts()<1||
            !Set.of("agent.execute","agent.rework","agent.review","agent.integrate","collective.review","collective.integrate").contains(w.operation()))return false;
        String code=Objects.toString(w.failureCode(),"");
        if(Set.of("bpmn-agent-patch-source","bpmn-agent-protected-human-content","bpmn-collective-stored-opinion","bpmn-assembly-active").contains(code))return false;
        return !BpmnAgentPatch.correction(code).isEmpty()||!BpmnCollectiveReview.correction(code).isEmpty()||
            code.startsWith("bpmn-assembly-object-")||code.startsWith("bpmn-collective-reply-")||
            Set.of("bpmn-agent-plan-invalid","bpmn-agent-artifact-invalid","bpmn-collective-resolution-unproven","bpmn-agent-patch-recovery").contains(code)||
            BpmnAgentOutputBudget.oversized(code);
    }
    static Map<String,Object> restore(Work w,Policy policy,String actor,int expected){
        if(!canRestore(w)||w.attempts()!=expected)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        var history=previous(w.result());
        history.add(Map.of("previousAttempt",expected,"failureCode",w.failureCode(),"actor",actor,"time",Instant.now().toString(),
            "inputSha256",w.inputSha256(),"decision",RESTORE,"diagnostic",diagnostic(w.result()),
            "contentLimit",Math.max(limit(w,policy)-technical(w),expected-technical(w)+1)));
        return Map.of("_sdd",EffectJournal.preserve(w.result(),Map.of("agentRetryHistory",List.copyOf(history),"rejection",diagnostic(w.result()))));
    }
    private static final String REVIEW="REOPEN_REJECTED_RESPONSE_V1";
    private static final String REBUILD="REBUILD_ASSEMBLY_V2";
    private static boolean rebuilt(Map<String,Object> result){
        return previous(result).stream().anyMatch(x->x instanceof Map<?,?> row&&(REBUILD.equals(row.get("decision"))||REVIEW.equals(row.get("decision"))));
    }
    // A single, operator-authorised recovery window for a known, completed local rejection.
    // Timeouts, expired leases, uncertain effects and human decisions are never eligible.
    static boolean canRebuild(Work w,Policy policy){
        String code=Objects.toString(w.failureCode(),"");
        if(!"AGENT".equals(w.kind())||!"UNKNOWN".equals(w.state())||w.attempts()!=limit(w,policy)||rebuilt(w.result()))return false;
        if(Set.of("collective.review","collective.integrate","agent.integrate","agent.rework").contains(w.operation())
            &&(FactIssue.matches(code)||code.startsWith("bpmn-collective-reply-")||!BpmnAgentPatch.correction(code).isEmpty()
               ||"bpmn-collective-resolution-unproven".equals(code)||BpmnAgentOutputBudget.oversized(code)))return true;
        return "agent.execute".equals(w.operation())&&(BpmnAgentOutputBudget.oversized(code)||code.startsWith("bpmn-assembly-object-")||Set.of("bpmn-assembly-invalid","bpmn-assembly-placeholder",
                "bpmn-assembly-placeholder-empty","bpmn-assembly-placeholder-shape","bpmn-assembly-placeholder-length",
                "bpmn-assembly-placeholder-position","bpmn-assembly-structure","bpmn-assembly-structure-json",
                "bpmn-assembly-part-keys","bpmn-assembly-part-json","bpmn-assembly-part-text","bpmn-assembly-part-length").contains(code));
    }
    static Map<String,Object> rebuild(Work w,Policy policy,String actor){
        if(!canRebuild(w,policy))throw ApiError.invalid("bpmn-agent-rebuild-not-admitted");
        var history=previous(w.result());
        history.add(Map.of("previousAttempt",w.attempts(),"failureCode",w.failureCode(),"actor",actor,"time",Instant.now().toString(),
            "inputSha256",w.inputSha256(),"decision","agent.execute".equals(w.operation())?REBUILD:REVIEW,"diagnostic",diagnostic(w.result())));
        var evidence=new LinkedHashMap<String,Object>();
        evidence.put("agentRetryHistory",List.copyOf(history));
        if(!"agent.execute".equals(w.operation()))evidence.put("rejection",diagnostic(w.result()));
        return Map.of("_sdd",EffectJournal.preserve(w.result(),evidence));
    }
    private static int limit(Work w,Policy policy){
        // An infrastructure outage consumes no document correction slot. Each further
        // inference still requires the operator's explicit confirmation and a budget check.
        int cap=rebuilt(w.result())?policy.attempts()*2:policy.attempts();
        for(Object entry:previous(w.result()))if(entry instanceof Map<?,?> row&&RESTORE.equals(row.get("decision"))
            &&row.get("contentLimit") instanceof Number n)cap=Math.max(cap,n.intValue());
        return cap+technical(w);
    }
    private static int technical(Work w){
        var distinct=new HashSet<Integer>();
        for(var item:previous(w.result()))if(item instanceof Map<?,?> m&&m.get("previousAttempt") instanceof Number number
            &&number.intValue()>0&&number.intValue()<=w.attempts()&&interruption(Objects.toString(m.get("failureCode"),"")))
            distinct.add(number.intValue());
        if("UNKNOWN".equals(w.state())&&interruption(w.failureCode()))distinct.add(w.attempts());
        return distinct.size();
    }
    static boolean confirmedNetwork(String code){
        return code!=null&&code.matches("model-gateway-http-502-codex-adapter-http-502-codex-exit-network-[1-9][0-9]{0,8}");
    }
    static boolean retryNetwork(Work work,String code){
        if(!confirmedNetwork(code)||!"CLAIMED".equals(work.state())||!"AGENT".equals(work.kind())||
            !Set.of("agent.execute","agent.rework","agent.review","agent.integrate","collective.review","collective.integrate").contains(work.operation()))return false;
        int count=0;
        for(var item:previous(work.result()))if(item instanceof Map<?,?> row){
            if(confirmedNetwork(Objects.toString(row.get("failureCode"),"")))count++;
        }
        return count<2;
    }
    static boolean interruption(String code){
        if("bpmn-retry-context-capacity".equals(code))return true;
        if(code==null||BpmnAgentOutputBudget.oversized(code)||code.contains("invalid-codex")||code.contains("answer-"))return false;
        if(code.contains("codex-exit-")||code.endsWith("codex-result-unconfirmed")||code.endsWith("unexpected-codex-event"))return true;
        if(code.startsWith("model-gateway-http-")&&code.matches(".*http-(401|403|429)($|-.*)"))return true;
        return Set.of("INTERRUPTED","STORAGE","TIMEOUT","ACTIVE").contains(RecoveryPolicy.category(code))
            ||code.matches(".*(unavailable|connect-failed|transport-error|response-ended|quarantined|http-50[234])($|-.*)");
    }
    static View view(Work work,Policy policy){
        String status=switch(work.state()){
            case "COMPLETE" -> "COMPLETED";
            case "PENDING" -> work.attempts()>0?"CORRECTION_PENDING":"PENDING";
            case "UNKNOWN" -> blockedStatus(work,policy);
            default -> work.state();
        };
        int outages=technical(work);
        var counts=new Counts(outages,Math.max(0,work.attempts()-outages),limit(work,policy)-outages,
            "UNKNOWN".equals(work.state())&&Objects.toString(work.failureCode(),"").startsWith("bpmn-")?
                Objects.toString(diagnostic(work.result()).get("preflight"),""):"");
        return new View(status,limit(work,policy),allowed(work,policy),0,0,canRebuild(work,policy),0,0,false,null,counts,canRestore(work),AssemblyFormat.hint(work.failureCode()));
    }
    private static String blockedStatus(Work work,Policy policy){
        String code=Objects.toString(work.failureCode(),"");
        if(work.attempts()>=limit(work,policy))return "RETRY_EXHAUSTED";
        if(Set.of("bpmn-agent-patch-source","bpmn-agent-protected-human-content","bpmn-collective-stored-opinion").contains(code))
            return "HUMAN_REQUIRED";
        if(code.startsWith("bpmn-assembly-")||BpmnAgentOutputBudget.oversized(code)||!BpmnAgentPatch.correction(code).isEmpty()||code.startsWith("bpmn-collective-reply-")||
            Set.of("bpmn-agent-plan-invalid","bpmn-collective-resolution-unproven","bpmn-agent-artifact-invalid","bpmn-agent-assembled-artifact-limit").contains(code))
            return "RESPONSE_REJECTED";
        return "UNKNOWN";
    }
    static boolean allowed(Work work){return allowed(work,Policy.read(Map.of()));}
    static boolean allowed(Work work,Policy policy){
        return "UNKNOWN".equals(work.state())&&"AGENT".equals(work.kind())&&
            Set.of("agent.execute","agent.rework","agent.review","agent.integrate","collective.review","collective.integrate").contains(work.operation())&&
            work.attempts()>=1&&work.attempts()<limit(work,policy)&&
            !Set.of("bpmn-agent-patch-source","bpmn-collective-stored-opinion").contains(Objects.toString(work.failureCode(),""));
    }
    private static List<Object> previous(Map<String,Object> result){
        Object meta=result.get("_sdd");
        if(meta instanceof Map<?,?> m&&m.get("agentRetryHistory") instanceof List<?> rows)return new ArrayList<>(rows);
        return new ArrayList<>();
    }
    private static List<Object> currentWindow(Map<String,Object> result){
        var rows=previous(result);
        for(int i=rows.size()-1;i>=0;i--)
            if(rows.get(i) instanceof Map<?,?> row&&(REBUILD.equals(row.get("decision"))||REVIEW.equals(row.get("decision"))))return rows.subList(REVIEW.equals(row.get("decision"))?i:i+1,rows.size());
        return rows;
    }
    static boolean singleTargetRetry(Map<String,Object> result){
        return currentWindow(result).stream().anyMatch(entry->entry instanceof Map<?,?> row&&
            "bpmn-assembly-part-keys".equals(row.get("failureCode")));
    }
    static boolean splitRetry(Map<String,Object> result){
        // Reset correction hints at rebuild, but retain the observed transport limit for this task.
        return previous(result).stream().anyMatch(entry->entry instanceof Map<?,?> row&&
            BpmnAgentOutputBudget.oversized(Objects.toString(row.get("failureCode"),"")));
    }
    static final String FACT_HINT="Проверь формат операции и поля facts по схеме текущего типа. Не переноси служебные сообщения в документ.";
    static String forStage(String hint,String stage,boolean graph,boolean patch){
        if(!hint.contains(FACT_HINT))return hint;
        String guide=FACT_HINT+" В новом объекте заполни все обязательные поля facts. Не передавай statement.";
        if(patch)guide+=" Если меняешь только файл, оставь nodes пустым. "+
            (graph?"В G/1 для существующего ID используй ~ и только изменённые ключи без обёртки facts. Для нового ID используй +.":
                "В MODEL/1 в set.facts существующего ID передавай только изменяемые поля, если исходные поля известны.");
        if(Set.of("automated-tests","contract-tests","test-plan").contains(stage)){
            guide+=" Для "+switch(stage){case "contract-tests"->"CONTRACT_TEST";case "test-plan"->"SCENARIO";default->"AUTOTEST";}+" поля given, when, then — непустые строки без переносов, до 480 знаков каждая, вместе до 1000. file и links находятся вне facts.";
            if(patch&&graph)guide+=" Пример изменения ожидаемого результата: nodes=[[\"~\",\"TEST_ID\",{\"then\":\"Ожидаемый результат\"}]]. Подставь реальный ID и результат.";
        }
        if(patch)guide+=" Если retryBase.typed=false, прочитай исходный пункт и передай полный набор полей его типа. Для типизированного пункта не повторяй неизменённые значения. Для изменения связей передай итоговый массив links отдельно от facts. Пропусти links, если связи не меняются.";
        if("code".equals(stage)&&hint.contains(AssemblyFormat.hint(FactIssue.error("assert").code())))
            guide+=" Для каждого @Test вызови именно класс из file. Пример формы: var actual = service.calculate(input); assertEquals(expected, actual.result()); Для MVC используй @WebMvcTest(Controller.class) и mvc.perform(request).andExpect(status().isOk()). Подставь фактический класс, вызов и ожидания. Не заменяй отрицательные проверки успешными. Не сравнивай константы.";
        if("code".equals(stage))guide+=" "+DeveloperTests.GUIDE+" Сверь savedObjects. Продолжай с недостающих данных, не повторяй сохранённые файлы.";
        if("requirements".equals(stage))guide+=" Для конечных правил проверь полноту комбинаций и примеры.";
        return hint.replace(FACT_HINT,guide);
    }
    static final String PART_HINT="Верни ровно один JSON. Для незаполненного statement используй \"statement\":{\"$part\":true}. Подсказка не нужна. Сохрани уникальные id, типы и массивы links. Для файлов используй такие же объекты в files. Не добавляй список parts.";
    static String correction(Map<String,Object> result){
        Set<String> hints=new LinkedHashSet<>();
        int oversized=0;
        for(Object entry:currentWindow(result))if(entry instanceof Map<?,?> row){
            String code=Objects.toString(row.get("failureCode"),"");
            if(BpmnAgentOutputBudget.oversized(code)){oversized++;continue;}
            if(code.equals("bpmn-assembly-object-anchor")){
                hints.add("Перечитай исходный файл. Для textEdits укажи уникальный before с соседними строками без пересечений. Не передавай существующий файл через chunks.");
                continue;
            }
            if(FactIssue.matches(code)){
                if(!FactIssue.hint(code).isEmpty())hints.add(AssemblyFormat.hint(code));
                hints.add(FACT_HINT);
                continue;
            }
            if(!AssemblyFormat.hint(code).isEmpty()){
                hints.add(AssemblyFormat.hint(code));
                hints.add("Сверь savedObjects. Повтори только недостающие записи, не отправляй заново уже сохранённые файлы.");
                continue;
            }
            if(code.startsWith("bpmn-assembly-"))hints.add(PART_HINT);
            if("bpmn-agent-plan-invalid".equals(code))hints.add("Проверь уникальность id задач, заголовок, statement, допустимые role и artifactType каждой работы.");
            if(code.equals("bpmn-agent-patch-node-delta"))hints.add(FACT_HINT);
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
        var rows=previous(work.result());
        if(!rows.isEmpty()&&rows.getLast() instanceof Map<?,?> last&&RESTORE.equals(last.get("decision")))return false;
        if(work.attempts()-technical(work)>policy.automatic()||work.attempts()>=limit(work,policy)||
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
            "decision",confirmedNetwork(failure)?"RETRY_CONFIRMED_NETWORK":failure.startsWith("bpmn-collective-")?"CORRECT_COLLECTIVE_RESPONSE":"CORRECT_REJECTED_PATCH","diagnostic",shape));
        return Map.of("_sdd",EffectJournal.preserve(prior,Map.of("agentRetryHistory",List.copyOf(history),"rejection",shape)));
    }
    public static Map<String,Object> record(Work work,String actor,String reason){
        return record(work,actor,reason,Policy.read(Map.of()));
    }
    static Map<String,Object> record(Work work,String actor,String reason,Policy policy){
        if(!allowed(work,policy)||reason==null||reason.isBlank()||reason.length()>1000)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        Input.rejectKeyMaterial(reason);
        List<Object> history=previous(work.result());
        if(history.size()>=limit(work,policy)-1)throw ApiError.invalid("bpmn-agent-retry-not-admitted");
        history.add(Map.of("previousAttempt",work.attempts(),"failureCode",Objects.toString(work.failureCode(),"unknown"),
            "diagnostic",diagnostic(work.result()),"actor",actor,"reason",reason,"time",Instant.now().toString(),"inputSha256",work.inputSha256(),"decision",!BpmnAgentPatch.correction(work.failureCode()).isEmpty()?"CORRECT_REJECTED_PATCH":
            !BpmnCollectiveReview.correction(work.failureCode()).isEmpty()?"RETRY_COLLECTIVE_RESPONSE":"DISCARD_UNKNOWN_RESULT_AND_RETRY_INFERENCE"));
        return Map.of("_sdd",EffectJournal.preserve(work.result(),Map.of("agentRetryHistory",List.copyOf(history),"rejection",diagnostic(work.result()))));
    }
    public static Map<String,Object> preserve(Map<String,Object> prior,Map<String,Object> evidence){
        List<Object> history=previous(prior);
        if(history.isEmpty())return evidence;
        var merged=new LinkedHashMap<>(evidence);merged.put("agentRetryHistory",List.copyOf(history));return merged;
    }
}
