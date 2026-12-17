package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.RoleRegistry;

/** Curated, independent role and skill registries. A project may select, never supply, executable instructions. */
public final class PracticeCatalog {
    private PracticeCatalog(){}
    public record Role(String version,String mission,List<String> outputs){
        public Role{outputs=List.copyOf(outputs);}
    }
    public record Skill(String version,String role,String instruction,boolean optional){}
    public record Project(String purpose,String technology,List<String> extras,Map<String,Role> roles,Map<String,Skill> skills){
        public Project{extras=List.copyOf(extras);roles=Map.copyOf(roles);skills=Map.copyOf(skills);}
        public Map<String,String> contracts(){
            var out=new TreeMap<String,String>();
            roles.forEach((key,role)->{
                if(!key.equals("frontend"))out.put(key,RoleRegistry.passports().get(key).contract());
            });
            return out;
        }
        public List<String> select(String role,String type,String operation){
            var selected=new ArrayList<String>();
            if(!Set.of("review","consultation").contains(operation)){
                var skill=skills.get(type);
                if(skill==null||!skill.role().equals(role))throw ApiError.invalid("bpmn-skill-role");
                selected.add(type);
            }
            if(!"produce".equals(operation))selected.add(operation);
            for(String key:extras){
                var extra=skills.get(key);
                if(!extra.role().equals("*")&&!extra.role().equals(role))continue;
                if(key.startsWith("project-")&&!key.equals("project-"+role+"-"+type))continue;
                if((key.equals("frontend")||key.equals("accessibility"))&&!UI_STAGES.contains(type))continue;
                selected.add(key);
            }
            return List.copyOf(selected);
        }
        String instructions(List<String> selected){
            var out=new StringBuilder();
            for(String key:selected){
                if(key.startsWith("project-"))continue;
                if(key.equals("frontend")){
                    out.append("\n").append(RoleRegistry.passports().get(key).contract());
                    continue;
                }
                Skill skill=effectiveSkill(key,skills.get(key));
                out.append("\n").append(key).append(" v").append(skill.version()).append(" — ").append(skill.instruction());
            }
            return out.toString();
        }
    }
    private static final Set<String> UI_STAGES=Set.of("requirements","implementation-plan","architecture",
        "architecture-model","api","test-plan","automated-tests","code","quality-review","developer-review",
        "architecture-review","pr-review","release-review");
    static String uiContext(String type,boolean enabled,JsonNode data){
        if(!UI_STAGES.contains(type))return "";
        boolean explicit=false;
        for(String key:List.of("artifact","previousArtifact","acceptedDependencies")){
            var node=data.path(key);
            if(node.findValuesAsText("id").stream().anyMatch(id->id.equals("REQ_UI")||id.equals("AC_UI"))){
                explicit=true;break;
            }
        }
        if(!enabled&&!explicit)return "";
        String common="\nСохрани требования к UI и принятую этапность. Не выноси повторно решённый вопрос без нового противоречия и ссылки на него. "
            +"Стенд принимает HTML, CSS, JS в src/main/resources/static/ и проверяет UI в Chromium. Макет и API не доказывают готовность UI.";
        return common+switch(type){
            case "implementation-plan" -> " Учти работу фронтенд-разработчика, зависимости от API и проверку в браузере. Для реализации интерфейса используй developer и code.";
            case "requirements" -> " Бери объём из истории и решений человека. Опиши ввод, результат и ошибки. Профиль сам по себе не задаёт объём.";
            case "architecture","architecture-model","api" -> " Проверь границу клиента и сервера, состояния экрана и обработку ошибок API.";
            case "test-plan","automated-tests","quality-review" -> " Свяжи критерии с проверками в браузере. Отмечай непроверенные сценарии отдельно от дефектов.";
            default -> " Для приёмки UI нужны результаты проверки в браузере. Не заявляй о проверке без свидетельств.";
        };
    }
    private static <T> Map<String,T> read(String resource,Class<T> type){
        var mapper=new ObjectMapper();
        try(var in=PracticeCatalog.class.getResourceAsStream("/practice/"+resource+".json")){
            return Map.copyOf(mapper.readValue(in,mapper.getTypeFactory().constructMapType(TreeMap.class,String.class,type)));
        }catch(Exception e){throw new IllegalStateException("Invalid "+resource,e);}
    }
    static final Map<String,Skill> SKILLS=read("skills",Skill.class);
    static final Map<String,Role> ROLES=describe();
    private static Map<String,Role> describe(){
        var result=new TreeMap<String,Role>();
        RoleRegistry.passports().forEach((key,passport)->{
            String executor=key.equals("frontend")?"developer":key;
            var outputs=SKILLS.entrySet().stream().filter(e->!e.getValue().optional()&&executor.equals(e.getValue().role()))
                .map(Map.Entry::getKey).sorted().toList();
            if(outputs.isEmpty())throw new IllegalStateException("No outputs for "+key);
            result.put(key,new Role(passport.version(),passport.mission(),outputs));
        });
        return Map.copyOf(result);
    }
    // Only the exact retired built-in instruction is superseded. Preserve signed snapshots and team guidance.
    private static final Map<String,String> RETIRED_V1=Map.of(
        "api","b55e24aa3ed323a2a5d621bc4de74fc3b4cedc9e8e710bc0d8fed4238072ad33",
        "test-plan","0f8023ef4c0e3bdeb830091ce7d318527c9d931322ceb70910dd333bab3f5517",
        "contract-tests","d34955d49c774801cb40401aa8b29a0b85d5c72cd3dd613e3cf0f72dc799db7c",
        "code","724347618343ec4669cb77cfc08470b40f29da421e8708593924db3b27aa8f65",
        "automated-tests","551159c0937f172bf0775657888f742cdf751b4fa277c992a26dd015287706b4",
        "frontend","16bd7abb64e93065f35236c2580a9d50f4ac7091566f7fd0f8d41708c686b557");
    static Skill effectiveSkill(String key,Skill saved){
        if(RETIRED_V1.containsKey(key)&&"1.0".equals(saved.version())&&SKILLS.get(key).role().equals(saved.role())
            &&RETIRED_V1.get(key).equals(org.sdd.orchestrator.Workflow.hash(saved.instruction())))return SKILLS.get(key);
        if("implementation-plan".equals(key)&&"lead".equals(saved.role())&&"1.0".equals(saved.version())
            &&"e6b7393f8a0dcf16708b2ad8ccadbfd82e7b1baddef9ac479fa1bb00c739a102".equals(org.sdd.orchestrator.Workflow.hash(saved.instruction())))
            return SKILLS.get(key);
        if("code".equals(key)&&"1.1".equals(saved.version())&&"developer".equals(saved.role())
            &&"a38ca715a69ba0c218c73c0e40436c7f8134d12f849963c6648e0b1e140c03f2".equals(org.sdd.orchestrator.Workflow.hash(saved.instruction())))return SKILLS.get(key);
        if("automated-tests".equals(key)&&"1.1".equals(saved.version())&&"sdet".equals(saved.role())
            &&"5673b390ff200ccf14225b12230b7527023f6f53aa8a14a00fe6bc2cc4cb0458".equals(org.sdd.orchestrator.Workflow.hash(saved.instruction())))return SKILLS.get(key);
        return saved;
    }
    static Project current(Project saved){
        var roles=new TreeMap<>(ROLES);
        if(!saved.extras().contains("frontend"))roles.remove("frontend");
        var skills=new TreeMap<>(saved.skills());
        skills.replaceAll(PracticeCatalog::effectiveSkill);
        return new Project(saved.purpose(),saved.technology(),saved.extras(),roles,skills);
    }
    static Project bind(String purpose,String technology,List<String> extras){
        if(new HashSet<>(extras).size()!=extras.size()||extras.stream().anyMatch(k->!SKILLS.containsKey(k)||!SKILLS.get(k).optional()))
            throw ApiError.invalid("bpmn-project-skills");
        var selected=new TreeMap<String,Skill>();
        SKILLS.forEach((key,s)->{if(!s.optional()||extras.contains(key))selected.put(key,s);});
        var roles=new TreeMap<>(ROLES);
        if(!extras.contains("frontend"))roles.remove("frontend");
        return new Project(purpose,technology,extras,roles,selected);
    }
    // Project checks are scoped data, never inserted into trusted system instructions.
    static Project extend(Project base,JsonNode checks){
        if(checks.isMissingNode())return base;
        if(!checks.isArray()||checks.size()>16)throw ApiError.invalid("bpmn-project-skills");
        var skills=new TreeMap<>(base.skills());
        var extras=new ArrayList<>(base.extras());
        for(var item:checks){
            String role=item.path("role").asText(),stage=item.path("stage").asText();
            String text=item.path("instruction").asText().strip();
            String id="project-"+role+"-"+stage;
            if(item.size()!=3||!item.path("instruction").isTextual()||text.isBlank()||text.length()>500||
                !base.contracts().containsKey(role)||!BpmnProductOperations.artifactTypes().contains(stage)||
                skills.containsKey(id))throw ApiError.invalid("bpmn-project-skills");
            skills.put(id,new Skill("1.0",role,text,true));
            extras.add(id);
        }
        return new Project(base.purpose(),base.technology(),extras,base.roles(),skills);
    }
    static Project calculator(){
        return bind("Калькулятор. Уточнить операции, отрицательные и дробные значения, точность, округление, деление на ноль и реализовать веб-интерфейс по утверждённым критериям. API — NEW.",
            "Java 21, Maven, Spring Boot, REST, OpenAPI 3.0.3, JUnit 5. Для десятичной арифметики рассмотреть BigDecimal.",List.of("boundaries","frontend","accessibility"));
    }
}
