package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProductEvidence.Accepted;

/**
 * Deterministic OpenSpec change projection from the already accepted engineering artifacts.
 * No model invocation, second workflow, implicit approval or CLI/network dependency.
 */
public final class BpmnOpenSpec {
    public static final List<String> DESIGN=List.of("requirements","implementation-plan","architecture","architecture-model","api","test-plan","contract-tests");
    private static final Set<String> TASK_TYPES=Set.of("architecture","architecture-model","api","test-plan","contract-tests","code","automated-tests","quality-review","developer-review","architecture-review","pr-review","deployment","runbook","release-review");
    private final ObjectMapper mapper;
    private final String service;
    public BpmnOpenSpec(ObjectMapper mapper){this(mapper,"calculator");}
    public BpmnOpenSpec(ObjectMapper mapper,String service){
        if(!service.matches("[a-z][a-z0-9-]{0,62}"))throw invalid();
        this.mapper=mapper;this.service=service;
    }
    public static String changeId(UUID run){return "calc-"+run;}
    public static String root(UUID run){return "openspec/changes/"+changeId(run)+"/";}
    private static ApiError invalid(){return ApiError.invalid("bpmn-openspec-invalid");}
    private JsonNode parse(String content,String type){
        try{
            JsonNode n=mapper.readTree(content);
            if(!"1.0".equals(n.path("schemaVersion").asText())||!type.equals(n.path("stepId").asText())
                ||!n.path("title").isTextual()||!n.path("summary").isTextual()||!n.path("nodes").isArray()||!n.path("files").isObject())throw invalid();
            Input.rejectKeyMaterial(content);return n;
        }catch(java.io.IOException e){throw invalid();}
    }
    /** Escape Markdown structural characters and collapse embedded line breaks, not semantic text. */
    private static String text(String value){
        return value.replace("\r"," ").replace("\n"," ").replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
            .replace("\\","\\\\").replace("#","\\#").replace("*","\\*").replace("_","\\_").replace("`","\\`").replace("[","\\[").replace("]","\\]").strip();
    }
    private static String id(JsonNode n){
        String value=n.path("id").asText();
        if(!value.matches("[A-Z][A-Z0-9_]{2,63}"))throw invalid();return value;
    }
    private static boolean linked(JsonNode node,String id){
        if(!node.path("links").isArray())throw invalid();
        for(JsonNode link:node.path("links"))if(id.equals(link.asText()))return true;
        return false;
    }
    public String specification(String raw){
        JsonNode doc=parse(raw,"requirements");
        StringBuilder out=new StringBuilder("## Purpose\n\n"+(service.equals("calculator")?"Учебный веб-калькулятор":"Сервис "+service)+": согласованное поведение приложения и проверяемые критерии приёмки.\n\n## ADDED Requirements\n\n");
        Set<String> ids=new HashSet<>(),requirements=new HashSet<>(),covered=new HashSet<>();
        for(JsonNode n:doc.path("nodes")){
            if(!ids.add(id(n))||n.path("title").asText().isBlank()||n.path("statement").asText().isBlank())throw invalid();
            if("REQUIREMENT".equals(n.path("kind").asText()))requirements.add(id(n));
            else if(!"CRITERION".equals(n.path("kind").asText()))throw invalid();
        }
        if(requirements.isEmpty())throw invalid();
        for(JsonNode n:doc.path("nodes"))if("REQUIREMENT".equals(n.path("kind").asText())){
            String rid=id(n);
            out.append("### Requirement: ").append(rid).append("\n\n")
                .append("Система SHALL выполнять следующее требование: ").append(text(n.path("statement").asText())).append("\n\n");
            if(!n.path("links").isEmpty())out.append("Связи: ").append(references(n,ids)).append("\n\n");
            int count=0;
            for(JsonNode criterion:doc.path("nodes"))if("CRITERION".equals(criterion.path("kind").asText())&&linked(criterion,rid)){
                if(criterion.path("links").size()>1)out.append("Связи: ").append(references(criterion,ids)).append("\n\n");
                count++;covered.add(id(criterion));
                // Keep the entire approved criterion verbatim in meaning: never infer a new outcome.
                out.append("#### Scenario: ").append(id(criterion)).append("\n\n")
                    .append("- **WHEN** выполняется проверка требования ").append(rid).append(" по согласованному критерию\n")
                    .append("- **THEN** ").append(text(criterion.path("statement").asText())).append("\n\n");
            }
            if(count==0)throw invalid();
        }
        for(JsonNode n:doc.path("nodes"))if("CRITERION".equals(n.path("kind").asText())){
            if(!covered.contains(id(n)))throw invalid();
            for(JsonNode link:n.path("links"))if(!ids.contains(link.asText()))throw invalid();
        }
        return out.toString();
    }
    private static String references(JsonNode node,Set<String> ids){
        List<String> links=new ArrayList<>();
        for(var link:node.path("links")){
            if(!ids.contains(link.asText())||id(node).equals(link.asText()))throw invalid();
            links.add("`"+link.asText()+"`");
        }
        return String.join(", ",links);
    }
    private static String document(JsonNode n){
        StringBuilder out=new StringBuilder("## ").append(text(n.path("title").asText())).append("\n\n")
            .append(text(n.path("summary").asText())).append("\n\n");
        for(JsonNode node:n.path("nodes")){
            out.append("### ").append(id(node)).append(" — ").append(text(node.path("title").asText())).append("\n\n")
                .append(text(node.path("statement").asText())).append("\n\n");
            if(node.path("links").isArray()){
                List<String> links=new ArrayList<>();node.path("links").forEach(l->links.add(text(l.asText())));
                if(!links.isEmpty())out.append("Связи: ").append(String.join(", ",links)).append("\n\n");
            }
        }
        return out.toString();
    }
    public Map<String,String> render(UUID run,String story,Map<String,Accepted> accepted){
        Input.identifier(story);
        var docs=new LinkedHashMap<String,JsonNode>();
        var paths=new TreeMap<String,String>();
        String root=root(run);
        var manifest=mapper.createObjectNode().put("schemaVersion","1.0").put("runId",run.toString())
            .put("storyId",story).put("state","ACCEPTED_DESIGN_SNAPSHOT").put("projectionVersion","1");
        var pins=manifest.putObject("artifacts");
        for(String type:DESIGN){
            Accepted a=accepted.get(type);
            if(a==null||!type.equals(a.type())||!Workflow.hash(a.content()).equals(a.sha256()))throw invalid();
            docs.put(type,parse(a.content(),type));
            String relative="evidence/"+type+".json";
            paths.put(root+relative,a.content());
            pins.putObject(type).put("sha256",a.sha256()).put("sourceTaskId",a.sourceTaskId()).put("file",relative);
        }
        project(paths,root,docs,accepted.get("requirements").content(),false);
        try{paths.put(root+"evidence/snapshot.json",mapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest)+"\n");}
        catch(java.io.IOException e){throw invalid();}
        if(paths.size()>24||paths.values().stream().mapToInt(Input::utf8Bytes).sum()>524288)throw invalid();
        for(String value:paths.values()){Input.rejectKeyMaterial(value);if(Input.utf8Bytes(value)>98304)throw invalid();}
        return Collections.unmodifiableMap(paths);
    }

    /** Progressive view uses the same Markdown as checkout, without pretending unfinished steps passed. */
    Map<String,String> stages(UUID run,Map<String,String> completed){
        var paths=new TreeMap<String,String>();
        var docs=new TreeMap<String,JsonNode>();
        String root=root(run);
        if(!completed.containsKey("requirements"))throw invalid();
        completed.forEach((type,raw)->{
            if(!BpmnProductOperations.artifactType(type))throw invalid();
            JsonNode value=parse(raw,type);
            docs.put(type,value);
            paths.put(root+"evidence/"+type+".json",raw);
            if(!DESIGN.contains(type))paths.put(root+"evidence/"+type+".md",document(value));
        });
        project(paths,root,docs,completed.get("requirements"),true);
        return Collections.unmodifiableMap(paths);
    }
    private void project(Map<String,String> paths,String root,Map<String,JsonNode> docs,String raw,boolean live){
        var req=docs.get("requirements");
        paths.put("openspec/config.yaml","schema: spec-driven\ncontext: |\n  Synthetic "+(service.equals("calculator")?"CALC":service)+" pilot. Flowable and human approvals are authoritative.\n  OpenSpec change is a readback projection, not an independent approval engine.\n");
        String capability=service.equals("calculator")?"операции, ошибки и интерфейс учебного калькулятора":"согласованные возможности сервиса";
        String subject=service.equals("calculator")?"калькулятора":"сервиса";
        paths.put(root+"proposal.md","# "+text(req.path("title").asText())+"\n\n## Why\n\n"+text(req.path("summary").asText())
            +"\n\n## What Changes\n\n- Реализовать согласованное поведение из specs/"+service+"/spec.md.\n- Сохранить критерии и трассировку исходных артефактов.\n\n## Capabilities\n\n### New Capabilities\n\n- `"+service+"`: "+capability+".\n\n### Modified Capabilities\n\nНет.\n\n## Impact\n\nКод "+subject+", API, автоматизированные проверки и подготовка поставки.\n");
        paths.put(root+"specs/"+service+"/spec.md",specification(raw));
        StringBuilder design=new StringBuilder("# Design\n\nСнимок согласованных архитектурных и тестовых решений. Точные исходные документы: evidence/.\n\n");
        for(String type:List.of("architecture","architecture-model","api","test-plan","contract-tests")){
            if(!docs.containsKey(type))continue;
            design.append(document(docs.get(type)));
            if(!docs.get(type).path("files").isEmpty())design.append("Файлы и точные редакции: [").append(type).append(".json](evidence/").append(type).append(".json).\n\n");
        }
        if(docs.keySet().stream().anyMatch(t->DESIGN.contains(t)&&!Set.of("requirements","implementation-plan").contains(t)))paths.put(root+"design.md",design.toString());
        if(!docs.containsKey("implementation-plan"))return;
        StringBuilder tasks=new StringBuilder(live?"# Tasks\n\nОтмечены согласованные и завершённые этапы.\n\n## 1. Работы по декомпозиции\n\n":"# Tasks\n\nСнимок на начало разработки. Галочки обозначают только уже принятые артефакты на этом рубеже; текущий прогресс ведётся BPMN/Kaneo.\n\n## 1. Работы по декомпозиции\n\n");
        Set<String> taskTypes=new HashSet<>();int i=0;
        for(JsonNode task:docs.get("implementation-plan").path("nodes")){
            if(!"TASK".equals(task.path("kind").asText()))continue;
            String type=task.path("artifactType").asText("");
            if(!TASK_TYPES.contains(type)||!taskTypes.add(type))throw invalid();
            tasks.append("- [").append(docs.containsKey(type)?"x":" ").append("] 1.").append(++i).append(" ")
                .append(id(task)).append(" — ").append(text(task.path("title").asText())).append(" (").append(type).append(")\n");
        }
        if(!taskTypes.equals(TASK_TYPES))throw invalid();
        if(!live)tasks.append("\n## 2. Независимые доказательства\n\n- [ ] 2.1 Тестирование точного коммита в Sandbox\n- [ ] 2.2 Решение по PR\n- [ ] 2.3 Подготовка выпуска подтверждена процессом\n");
        paths.put(root+"tasks.md",tasks.toString());
    }
}
