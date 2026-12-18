package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.sdd.common.ApiError;

/** Preflight for execution/protocol.py browser_cases. The external receipt is still mandatory. */
final class BrowserSuite {
    static final String FILE="src/test/browser/ui.json";
    static final String TARGET="FILE:"+FILE;
    static final String GUIDE="""
        Для ui.json cases — плоский массив объектов. При append по пути ["cases"] передавай один объект.
        Каждый объект содержит только id и steps. В steps от 2 до 40 массивов строк до 240 символов.
        click/visible требуют селектор, fill/select/press/text/value также третью строку.
        Обязательно действие click/fill/select/press и последняя проверка text/value/visible.
        """;
    private static final Set<String> ACTION=Set.of("click","fill","select","press");
    private static final Set<String> ASSERT=Set.of("text","value","visible");
    private static final ObjectReader STRICT=new ObjectMapper().reader()
        .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private BrowserSuite(){}

    record Check(ArrayNode cases,Map<Integer,List<String>> defects,boolean nested,String error){
        boolean valid(){return error.isEmpty()&&defects.isEmpty();}
        String json(){return new ObjectNode(JsonNodeFactory.instance).set("cases",cases).toString();}
    }
    private static Check unsupported(String error){return new Check(null,Map.of(),false,error);}
    private static boolean flatten(JsonNode list,ArrayNode out,int depth){
        if(depth>16||list.isEmpty())return false;
        for(var item:list){
            if(item.isArray()){
                if(!flatten(item,out,depth+1))return false;
            }else if(item.isObject()&&out.size()<16)out.add(item);
            else return false;
        }
        return true;
    }
    private static boolean validId(JsonNode id){
        return id.isTextual()&&id.asText().matches("[A-Z][A-Z0-9_]{2,63}");
    }
    static Check inspect(String raw){
        JsonNode root;
        try{root=STRICT.readTree(raw);}
        catch(java.io.IOException e){return unsupported("Некорректный JSON или повтор ключа");}
        if(root==null||!root.isObject()||root.size()!=1||!root.path("cases").isArray())
            return unsupported("Нужен объект с единственным массивом cases");
        var cases=JsonNodeFactory.instance.arrayNode();
        var original=root.path("cases");
        if(!flatten(original,cases,0))return unsupported("Нужно от 1 до 16 объектов без пустых групп");
        var issues=new LinkedHashMap<Integer,List<String>>();
        var ids=new HashSet<String>();
        for(int i=0;i<cases.size();i++){
            var row=cases.get(i);
            var errors=new ArrayList<String>();
            String id=row.path("id").asText("");
            if(row.size()!=2||!row.has("id")||!row.has("steps"))errors.add("Только id и steps");
            if(!validId(row.path("id"))||!ids.add(id))
                errors.add("Нужен уникальный id [A-Z][A-Z0-9_]{2,63}");
            var steps=row.path("steps");
            if(!steps.isArray()||steps.size()<2||steps.size()>40)errors.add("steps должен содержать 2–40 шагов");
            else{
                boolean action=false;
                String op="";
                for(int j=0;j<steps.size();j++){
                    var step=steps.get(j);
                    op=step.path(0).asText("");
                    String at="steps["+j+"] · ";
                    if(!step.isArray()||!ACTION.contains(op)&&!ASSERT.contains(op))errors.add(at+"неизвестная команда");
                    else{
                        action|=ACTION.contains(op);
                        int arity=Set.of("click","visible").contains(op)?2:3;
                        if(step.size()!=arity)errors.add(at+op+" требует "+arity+" строки");
                        else if(step.path(1).asText().isBlank())errors.add(at+"пустой селектор");
                        else for(var s:step)if(!s.isTextual()||s.asText().codePointCount(0,s.asText().length())>240){
                            errors.add(at+"нужны строки до 240 символов");break;
                        }
                    }
                }
                if(!action)errors.add("Нет действия");
                if(!ASSERT.contains(op))errors.add("Заверши проверкой text, value или visible");
            }
            if(!errors.isEmpty())issues.put(i,List.copyOf(errors));
        }
        return new Check(cases,issues,!original.equals(cases),"");
    }

    static String prepare(ObjectMapper mapper,String content,Map<String,Object> metrics){
        var doc=(ObjectNode)BpmnReviewFeedback.parse(mapper,content);
        var file=doc.path("files").path(FILE);
        if(!file.isTextual())return content;
        var check=inspect(file.asText());
        metrics.put("uiSuite",Map.of("cases",check.cases()==null?0:check.cases().size(),
            "invalid",check.defects().keySet(),"error",check.error(),"flattened",check.valid()&&check.nested()));
        if(!check.valid()||!check.nested())return content;
        doc.withObject("/files").put(FILE,check.json());
        return doc.toString();
    }

    static List<TechnicalRepair.Edit> edits(String raw){
        var check=inspect(raw);
        if(!check.error().isEmpty())return List.of();
        if(check.valid()&&check.nested())return List.of(new TechnicalRepair.Edit(TARGET,"flatten","/cases","UI-SUITE",IntNode.valueOf(check.cases().size())));
        var result=new ArrayList<TechnicalRepair.Edit>();
        check.defects().forEach((i,errors)->{
            var input=JsonNodeFactory.instance.objectNode();
            input.set("scenario",check.cases().get(i));
            errors.forEach(input.withArray("errors")::add);
            result.add(new TechnicalRepair.Edit(TARGET,"scenario","/cases/"+i,"UI-SUITE",input));
        });
        return result;
    }

    static String apply(String raw,List<TechnicalRepair.Edit> edits,JsonNode fixes){
        var check=inspect(raw);
        if(edits.isEmpty()||!edits.equals(edits(raw))||fixes.size()!=edits.size())throw invalid();
        for(int i=0;i<edits.size();i++){
            var edit=edits.get(i);
            if("flatten".equals(edit.kind())){
                if(!fixes.path(i).isNull())throw invalid();
                continue;
            }
            int index=Integer.parseInt(edit.path().substring("/cases/".length()));
            var before=check.cases().get(index);
            var after=fixes.get(i);
            JsonNode id=before.path("id");
            boolean fixedId=validId(id);
            for(int j=0;j<index;j++)if(id.equals(check.cases().get(j).path("id")))fixedId=false;
            if(!after.isObject()||fixedId&&!id.equals(after.path("id")))throw invalid();
            check.cases().set(index,after);
        }
        String result=check.json();
        var verified=inspect(result);
        if(!verified.valid()||verified.nested())throw invalid();
        return result;
    }
    private static ApiError invalid(){return ApiError.invalid("bpmn-agent-patch-invalid");}
}
