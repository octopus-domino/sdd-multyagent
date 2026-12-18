package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** DMN FIRST, SDD profile 1. Unary tests are string equality or a wildcard.
 * No expression interpreter, URL resolution, user commands or permission changes.
 * Simulation and dispatch invoke the same decision function. */
public final class EngineeringDecisions {
    private EngineeringDecisions(){}
    public record Row(String id,String stage,String risk,String change,String phase,String generation,
                      String review,String reuse,String check,String method){}
    public record Facts(String stage,String risk,String change,String phase){}
    public record Choice(int version,String digest,Facts facts,Row rule,List<String> controls,List<String> steps){
        boolean expert(){return "EXPERT".equals(rule.generation());}
        boolean fresh(){return "FRESH".equals(rule.reuse());}
        boolean enabled(){return !rule.id().equals("default")||!rule.method().equals("NONE");}
        String instruction(){
            if(!enabled())return "";
            String check=switch(rule.check()){
                case "TRACE"->"Сопоставь каждое изменение с исходным требованием и проверкой. Не выдумывай связи.";
                case "FAILURE"->"Проверь отказы, отрицательный пример, восстановление и наблюдаемость.";
                case "COMPATIBILITY"->"Проверь совместимость с принятой редакцией, потребителями и данными.";
                default->"";
            };
            String method=switch(rule.method()){
                case "SLICE"->"Выдели самостоятельно проверяемый результат пользователя. Сопоставь цель, реализацию и приёмку. Общие зависимости зафиксируй один раз.";
                case "CONTEXT"->"Зафиксируй только влияющие на решение ограничения проекта, границы ответственности и проверяемые исключения. Ссылайся на принятые правила.";
                case "BUILD"->"Для изменённого поведения проверь положительный и отрицательный примеры. Используй UNIT/1 в пределах контракта этапа. До получения квитанции выполнение не подтверждено.";
                case "TRIAGE"->"Проверь воспроизводимость на проверяемом коммите. Сгруппируй одинаковые исправления, сохрани исходные ID. Различай дефект, вопрос и улучшение.";
                default->"";
            };
            return (method+" "+check).strip();
        }
        Map<String,Object> attach(Map<String,Object> inference){
            var info=new LinkedHashMap<>(inference);
            info.put("decision",this);
            return Map.copyOf(info);
        }
    }
    private static final Row DEFAULT=new Row("default","*","*","*","*","AUTO","AUTO","SAFE","BASE","NONE");
    private static final Set<String> STAGES=BpmnProductOperations.artifactTypes();
    private static final Set<String> RISKS=Set.of("STANDARD","MEDIUM","HIGH");
    private static final Set<String> CHANGES=Set.of("JAVA","TEST","UI","API","OPS","DOCUMENT","MIXED");
    private static final Set<String> PHASES=Set.of("CREATE","REWORK","REVIEW");
    static final Map<String,String> METHODS=Map.of("SLICE","implementation-plan","CONTEXT","architecture","BUILD","code","TRIAGE","developer-review");
    private static void require(boolean valid){if(!valid)throw ApiError.invalid("bpmn-decision-invalid");}
    private static boolean accepts(String test,String value){return test.equals("*")||test.equals(value);}
    private static boolean match(Row r,Facts f){
        return accepts(r.stage(),f.stage())&&accepts(r.risk(),f.risk())&&accepts(r.change(),f.change())&&accepts(r.phase(),f.phase());
    }
    private static String value(JsonNode n,String key,Set<String> domain,boolean wildcard){
        String v=Input.text(n,key,48);
        require(wildcard&&"*".equals(v)||domain.contains(v));return v;
    }
    private static Facts facts(JsonNode n,boolean wildcard){
        return new Facts(value(n,"stage",STAGES,wildcard),value(n,"risk",RISKS,wildcard),
            value(n,"change",CHANGES,wildcard),value(n,"phase",PHASES,wildcard));
    }
    public static List<Row> parse(JsonNode table){
        if(table.isMissingNode())return List.of();
        require(table.isArray()&&table.size()<=128);
        var ids=new HashSet<String>();
        var rows=new ArrayList<Row>();
        for(var item:table){
            require(item.isObject());
            Input.only((ObjectNode)item,"id","stage","risk","change","phase","generation","review","reuse","check","method");
            String id=Input.text(item,"id",48);
            require(id.matches("[A-Za-z][A-Za-z0-9_-]{0,47}")&&!id.equals("default")&&ids.add(id));
            Facts f=facts(item,true);
            String method=Input.text(item,"method",24);
            require(method.equals("NONE")||f.stage().equals(METHODS.get(method))&&"CREATE".equals(f.phase()));
            String review=value(item,"review",Set.of("AUTO","EXPERT","architect","qa","lead","developer"),false);
            if(!Set.of("AUTO","EXPERT").contains(review)){
                require("REVIEW".equals(f.phase())&&allowed(f.stage(),review));
            }
            String generation=value(item,"generation",Set.of("AUTO","EXPERT"),false);
            String reuse=value(item,"reuse",Set.of("SAFE","FRESH"),false);
            String check=value(item,"check",Set.of("BASE","TRACE","FAILURE","COMPATIBILITY"),false);
            require(!"REVIEW".equals(f.phase())||generation.equals("AUTO"));
            require(!Set.of("CREATE","REWORK").contains(f.phase())||review.equals("AUTO")&&reuse.equals("SAFE"));
            // A completely shadowed rule is a configuration error, including coverage by a union of earlier rows.
            boolean reachable=false;
            outer:for(String stage:STAGES)for(String risk:RISKS)for(String change:CHANGES)for(String phase:PHASES){
                if(!accepts(f.stage(),stage)||!accepts(f.risk(),risk)||!accepts(f.change(),change)||!accepts(f.phase(),phase))continue;
                Facts sample=new Facts(stage,risk,change,phase);
                if(rows.stream().noneMatch(r->match(r,sample))){reachable=true;break outer;}
            }
            if(!reachable)throw ApiError.invalid("bpmn-decision-shadowed");
            rows.add(new Row(id,f.stage(),f.risk(),f.change(),f.phase(),generation,review,reuse,check,method));
        }
        return List.copyOf(rows);
    }
    static boolean allowed(String stage,String role){
        return switch(stage){
            case "code"->Set.of("architect","qa").contains(role);
            case "api"->"lead".equals(role);
            case "architecture","automated-tests"->"developer".equals(role);
            case "deployment"->"architect".equals(role);
            default->false;
        };
    }
    static String change(JsonNode doc,JsonNode previous){
        var paths=new TreeSet<String>();
        doc.path("files").fieldNames().forEachRemaining(paths::add);
        previous.path("files").fieldNames().forEachRemaining(paths::add);
        var kinds=new HashSet<String>();
        for(String path:paths){
            if(doc.path("files").path(path).equals(previous.path("files").path(path)))continue;
            String name=path.toLowerCase(Locale.ROOT);
            kinds.add(name.startsWith("src/test/")?"TEST":name.endsWith(".java")?"JAVA":
                name.endsWith(".js")||name.endsWith(".html")||name.endsWith(".css")?"UI":
                name.endsWith("openapi.json")?"API":name.endsWith(".sh")||name.endsWith(".sql")||name.endsWith("dockerfile")?"OPS":"DOCUMENT");
        }
        if(!doc.path("apiChange").equals(previous.path("apiChange"))&&Set.of("NEW","MODIFIED").contains(doc.path("apiChange").asText()))kinds.add("API");
        return kinds.isEmpty()?"DOCUMENT":kinds.size()==1?kinds.iterator().next():"MIXED";
    }
    static String inputs(JsonNode data){
        if(data.has("previousArtifact"))return change(data.path("previousArtifact"),com.fasterxml.jackson.databind.node.MissingNode.getInstance());
        var kinds=new TreeSet<String>();
        for(var d:data.path("acceptedDependencies"))kinds.add(change(d,com.fasterxml.jackson.databind.node.MissingNode.getInstance()));
        kinds.remove("DOCUMENT");
        return kinds.isEmpty()?"DOCUMENT":kinds.size()==1?kinds.first():"MIXED";
    }
    static Choice decide(TeamPractice.Revision revision,Facts facts){
        return decide(revision.version(),revision.document().decisions(),facts);
    }
    static Choice decide(int version,List<Row> rows,Facts facts){
        return decide(version,rows,facts,"NONE");
    }
    static Choice decide(int version,List<Row> rows,Facts facts,String method){
        Row rule=rows.stream().filter(r->match(r,facts)).findFirst().orElse(DEFAULT);
        if(!"NONE".equals(method)){
            require("CREATE".equals(facts.phase())&&facts.stage().equals(METHODS.get(method)));
            rule=new Row(rule.id(),rule.stage(),rule.risk(),rule.change(),rule.phase(),rule.generation(),rule.review(),rule.reuse(),rule.check(),method);
        }
        var controls=new ArrayList<>(List.of("SCHEMA","GRAPH"));
        switch(facts.stage()){
            case "architecture-model"->controls.add("ARCH_MODEL");
            case "api"->controls.add("OPENAPI");
            case "code","automated-tests"->controls.addAll(List.of("JAVA_IF_PRESENT","TEST_LINKS"));
            case "deployment"->controls.add("SHELL_IF_PRESENT");
            case "quality-review","release-review","developer-review","pr-review","architecture-review"->controls.add("EVIDENCE");
        }
        if(!rule.check().equals("BASE"))controls.add(rule.check());
        var steps=new ArrayList<String>();
        steps.add("INPUT");
        if(!rule.method().equals("NONE"))steps.add("BMAD_"+rule.method());
        if(facts.phase().equals("REVIEW")){
            if("SAFE".equals(rule.reuse()))steps.add("REUSE_IF_BOUND");
            steps.add("REVIEW");
        }else{
            if(rule.generation().equals("AUTO"))steps.add(facts.phase().equals("CREATE")?"DERIVE_IF_PROVEN":"NORMALIZE_IF_SAFE");
            steps.add(facts.phase().equals("CREATE")?"AUTHOR_IF_NEEDED":"PATCH_IF_NEEDED");
        }
        steps.add("VERIFY");
        return new Choice(version,Workflow.hash("SDD-FIRST-1|"+rows),facts,rule,List.copyOf(controls),List.copyOf(steps));
    }
    public static List<Choice> simulate(JsonNode body){
        require(body.isObject());
        Input.only((ObjectNode)body,"decisions","version","cases");
        int version=Input.integer(body,"version",-1,0,Integer.MAX_VALUE);
        var rows=parse(body.path("decisions"));
        var cases=body.path("cases");
        require(cases.isArray()&&!cases.isEmpty()&&cases.size()<=128);
        var result=new ArrayList<Choice>();
        for(var n:cases){
            require(n.isObject());Input.only((ObjectNode)n,"stage","risk","change","phase","method");
            result.add(decide(version,rows,facts(n,false),n.has("method")?Input.text(n,"method",24):"NONE"));
        }
        return List.copyOf(result);
    }
}
