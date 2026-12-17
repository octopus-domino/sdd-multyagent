package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.Pattern;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Deterministic analysis of the signed inputs. Never grants authority to skip a BPMN activity. */
final class DeliveryPlan {
    private DeliveryPlan(){}
    record Plan(String mode,String risk,Set<String> reasons,String lens,String matrixSha256,
                Map<String,String> obligations,int practiceVersion){
        String instruction(){
            return "\n"+lens+("HIGH".equals(risk)?" Проверь также совместимость, отказы и восстановление.":"")+
                (obligations.isEmpty()?"":" Принятые ожидания сценариев неизменны. Связь с тестом не доказывает его выполнение.");
        }
    }
    static String lens(String stage){
        return switch(stage){
            case "requirements"->"Укажи наблюдаемый результат и проверяемые границы каждого требования.";
            case "implementation-plan"->"Разделяй работу по пользовательскому результату. Свяжи каждую задачу с требованиями и проверкой.";
            case "architecture","architecture-model"->"Сверь границы компонентов, владельцев данных и последствия отказа.";
            case "api"->"Сверь совместимость, типы, обязательность, статусы ошибок и примеры.";
            case "test-plan"->"Свяжи критерии с самостоятельными примерами, включая отрицательные и граничные.";
            case "contract-tests"->"Сверь вход, статус и тело ответа с операцией и сценарием.";
            case "code"->"Проверь реализацию и регрессии на границах. Соблюдай формат UNIT/1, если он предусмотрен заданием.";
            case "automated-tests"->"Дополняй пробелы, не дублируй UNIT/1 и готовые проверки. SCN_WEB_ и SCN_E2E_ требуют независимого покрытия.";
            case "quality-review"->"Сопоставь каждый сценарий с запуском, отдельно укажи пропуски.";
            case "developer-review"->"Проверь изменённые ветки кода, ошибки и регрессии.";
            case "architecture-review"->"Сверь зависимости, API и ограничения из архитектурных решений.";
            case "pr-review"->"Сверь SHA, блокеры и расхождения заключений.";
            case "deployment"->"Сверь состав поставки, параметры окружения и откат.";
            case "runbook"->"Проверь наблюдаемые симптомы и шаги восстановления.";
            case "release-review"->"Сверь решение PR, проверенный коммит и готовность к откату.";
            default->"Проверь обязательства и незакрытые риски этапа.";
        };
    }
    static Plan build(String stage,JsonNode input,String mode,int version){
        return build(stage,input,mode,version,List.of());
    }
    static Plan build(String stage,JsonNode input,String mode,int version,List<String> compiled){
        var reasons=new TreeSet<String>();
        var obligations=new TreeMap<String,String>();
        var matrix=new TreeMap<String,String>();
        var docs=new ArrayList<JsonNode>();
        input.path("acceptedDependencies").forEach(docs::add);
        docs.add(input.path("artifact"));docs.add(input.path("previousArtifact"));
        for(var doc:docs){
            if("MODIFIED".equals(doc.path("apiChange").asText()))reasons.add("API_CHANGE");
            doc.path("files").fieldNames().forEachRemaining(path->{
                String p=path.toLowerCase(Locale.ROOT);
                if(p.endsWith(".sql")||p.contains("/migration/"))reasons.add("DATA_CHANGE");
                if(p.contains("security")||p.contains("auth")||p.contains("crypto"))reasons.add("SECURITY");
                if(p.endsWith(".sh")||p.endsWith("dockerfile"))reasons.add("DEPLOYMENT");
            });
            for(var n:doc.path("nodes")){
                String id=n.path("id").asText();
                if("SCENARIO".equals(n.path("kind").asText())){
                    matrix.put(id,Workflow.hash(TeamObjectMemory.canonical(n)));
                    obligations.put(id,DeveloperTests.independent(id)?"INDEPENDENT":"REQUIRED");
                }
            }
        }
        for(var group:List.of("providedUnitTests","compiledTests"))for(var row:input.path(group)){
            if(row.isArray())for(var id:row)obligations.replace(id.asText(),"REQUIRED","UNIT");
            if(row.isTextual())obligations.replace(row.asText(),"REQUIRED","COMPILED");
        }
        for(String id:compiled)obligations.replace(id,"REQUIRED","COMPILED");
        if(!input.at("/executionEvidence/stageHandoffs").isEmpty())reasons.add("HANDOFF");
        boolean high=!reasons.isEmpty();
        if(input.has("reviewRemarks"))reasons.add("REMARKS");
        if(reasons.isEmpty())reasons.add("BASELINE");
        return new Plan(mode,high?"HIGH":reasons.contains("REMARKS")?"MEDIUM":"STANDARD",reasons,lens(stage),
            matrix.isEmpty()?"":Workflow.hash(matrix.toString()),obligations,version);
    }

    static Map<String,Object> derived(Map<String,Object> receipt,Plan plan,List<String> compiled){
        var info=new LinkedHashMap<>(receipt);
        var obligations=new TreeMap<>(plan.obligations());
        for(String id:compiled)obligations.replace(id,"REQUIRED","COMPILED");
        var mode="UNIT_REUSE".equals(receipt.get("mode"))?"REUSE":"DERIVE";
        info.put("context",Map.of("delivery",new Plan(mode,plan.risk(),plan.reasons(),plan.lens(),
            plan.matrixSha256(),obligations,plan.practiceVersion())));
        return Map.copyOf(info);
    }

    record Cause(List<String> ids,String severity){}
    static List<Cause> groups(List<BpmnCollectiveReview.Issue> issues){
        record Key(String target,String topic,String fix){}
        var groups=new LinkedHashMap<Key,List<BpmnCollectiveReview.Issue>>();
        for(var issue:issues){
            String fix=issue.recommendation().strip();
            if(fix.isEmpty()||"human".equals(issue.sourceTaskId()))continue;
            groups.computeIfAbsent(new Key(issue.target(),issue.topic(),fix),k->new ArrayList<>()).add(issue);
        }
        var order=List.of("QUESTION","MINOR","MAJOR","RETURN","BLOCKER");
        return groups.values().stream().filter(g->g.size()>1).map(g->new Cause(g.stream().map(BpmnCollectiveReview.Issue::id).toList(),
            g.stream().map(BpmnCollectiveReview.Issue::severity).max(Comparator.comparingInt(order::indexOf)).orElseThrow())).toList();
    }

    // Only explicit machine-readable constraints can block. Legacy prose is never guessed.
    private static final Pattern DIRECTIVE=Pattern.compile("(?m)^@(require|forbid) ([A-Z][A-Z0-9_]{0,47})\\s*$");
    static void preflight(Collection<String> texts){
        var rules=new HashMap<String,String>();
        for(String text:texts){
            var matcher=DIRECTIVE.matcher(text);
            while(matcher.find()){
                String action=matcher.group(1),key=matcher.group(2);
                String old=rules.putIfAbsent(key,action);
                if(old!=null&&!old.equals(action)||"forbid".equals(action)&&Set.of("HUMAN_APPROVAL","VALIDATION","TRACEABILITY").contains(key))
                    throw ApiError.invalid("bpmn-practice-conflict");
            }
        }
    }
    private static void validateScope(List<String> texts,String role,String stage){
        if("code".equals(stage)&&"developer".equals(role))texts.add("@require UNIT_TESTS");
        if("automated-tests".equals(stage)&&"sdet".equals(role))texts.add("@require INDEPENDENT_CHECKS");
        preflight(texts);
    }
    static void validate(TeamPractice.Document d){
        for(String role:PracticeCatalog.ROLES.keySet())for(String stage:BpmnProductOperations.artifactTypes()){
            var texts=new ArrayList<>(List.of(d.rules(),d.roles().getOrDefault(role,""),d.instructions().getOrDefault(stage,"")));
            for(var skill:d.skills())if(skill.enabled()&&role.equals(skill.role())&&(skill.stage().isEmpty()||stage.equals(skill.stage())))texts.add(skill.instruction());
            validateScope(texts,role,stage);
        }
    }
    static void validatePacket(ObjectNode guidance,String role,String stage){
        var texts=new ArrayList<String>();
        guidance.forEach(n->{if(n.isTextual())texts.add(n.asText());});
        guidance.path("skills").forEach(n->texts.add(n.asText()));
        guidance.path("additional").forEach(n->texts.add(n.path("instruction").asText()));
        validateScope(texts,role,stage);
    }
}
