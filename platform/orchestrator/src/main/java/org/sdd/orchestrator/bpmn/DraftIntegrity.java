package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Rebuilt from pinned dependencies, never from model-supplied permissions. */
final class DraftIntegrity {
    private final String stage;
    private final boolean formal;
    private final Set<String> kinds,scenarios;
    private final Map<String,Set<String>> references=new TreeMap<>();
    private final BpmnArtifactProtection.Locks locks;
    DraftIntegrity(String stage,JsonNode deps,BpmnArtifactProtection.Locks locks,boolean formal){
        this.stage=stage;this.formal=formal;this.locks=locks;
        kinds=Set.of(ModelFacts.kinds(stage).split(" "));
        scenarios=DeveloperTests.scenarios(deps);
        for(var doc:deps)for(var node:doc.path("nodes")){
            String id=node.path("id").asText();
            if(id.matches("[A-Z][A-Z0-9_]{2,63}"))
                references.computeIfAbsent(node.path("kind").asText(),k->new TreeSet<>()).add(id);
        }
    }
    private List<String> required(String kind){
        return switch(kind){
            case "ADR","TASK","IMPLEMENTATION"->List.of("REQUIREMENT");
            case "ARCH_MODEL"->List.of("ADR");
            case "INTERFACE"->List.of("ADR","ARCH_MODEL","REQUIREMENT");
            case "SCENARIO"->List.of("CRITERION");
            case "AUTOTEST","CONTRACT_TEST"->List.of("SCENARIO");
            case "DEPLOYMENT"->List.of("IMPLEMENTATION");
            case "RUNBOOK"->List.of("DEPLOYMENT");
            default->List.of();
        };
    }
    void validate(JsonNode node){
        String id=node.path("id").asText(),kind=node.path("kind").asText();
        if(locks.nodes().containsKey(id)){
            if(!locks.nodes().get(id).equals(node))throw ApiError.invalid("bpmn-agent-protected-human-content");
            return;
        }
        // Legacy untyped drafts do not promise a MODEL/1 kind. Preserve their existing gate.
        if(formal)FactIssue.require(kinds.contains(kind),"kind");
        FactIssue.require(node.path("title").isTextual()&&!node.path("title").asText().isBlank()&&node.path("title").asText().length()<=200,"title");
        var links=new HashSet<String>();
        FactIssue.require(node.path("links").isArray()&&node.path("links").size()<=20,"refs");
        for(var ref:node.path("links"))FactIssue.require(ref.isTextual()&&ref.asText().matches("[A-Z][A-Z0-9_]{2,63}")
            &&!id.equals(ref.asText())&&links.add(ref.asText()),"refs");
        for(String target:required(kind))if(references.containsKey(target))
            FactIssue.require(!Collections.disjoint(links,references.get(target)),"refs");
        var raw=node.path("statement");
        FactIssue.require(raw.isTextual()&&!raw.asText().isBlank(),"shape");
        if("IMPLEMENTATION".equals(kind)&&raw.asText().startsWith(DeveloperTests.PREFIX)){
            DeveloperTests.checkedUnit(node,scenarios);
        }else if(formal){
            var facts=ModelFacts.parse(kind,raw.asText());
            FactIssue.require(facts!=null,"shape");
            if(kind.equals("INTERFACE"))FactIssue.require(facts.path("operation").equals(node.path("operationId")),"operation");
        }
        if(kind.equals("TASK")){
            String type=node.path("artifactType").asText();
            FactIssue.require(PracticeCatalog.SKILLS.containsKey(type)&&BpmnProductOperations.artifactType(type)
                &&!Set.of("implementation-plan","requirements").contains(type)&&PlanTasks.owner(type).equals(node.path("role").asText()),"task");
        }
    }
    private static String testPath(JsonNode node){
        String text=node.path("statement").asText();
        if(!"IMPLEMENTATION".equals(node.path("kind").asText())||!text.startsWith(DeveloperTests.PREFIX))return null;
        var facts=ModelFacts.parse("IMPLEMENTATION",text);
        return facts==null?null:facts.path("unitTest").asText();
    }
    void accept(ObjectNode state,JsonNode node){
        validate(node);
        String id=node.path("id").asText(),path=testPath(node);
        if(path!=null)for(var other:state.path("nodes"))
            if(!id.equals(other.path("id").asText()))FactIssue.require(!path.equalsIgnoreCase(testPath(other)),"collision");
        var rejected=state.path("invalidNodes").path(id);
        if(!rejected.isMissingNode()){
            var old=rejected.path("edit");
            if(kinds.contains(old.path("kind").asText()))FactIssue.require(old.path("kind").equals(node.path("kind")),"repair");
            if(testPath(old)!=null)FactIssue.require(path!=null,"unit");
        }
    }
    // Called after the old hash, binding, transport and model checks. Move, never discard.
    int inspect(ObjectNode state){
        if(!(state.get("nodes") instanceof ObjectNode nodes))return 0;
        var paths=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        int count=0;
        for(var id:nodes.properties().stream().map(Map.Entry::getKey).toList()){
            var node=nodes.get(id);
            if(!id.equals(node.path("id").asText())||!id.matches("[A-Z][A-Z0-9_]{2,63}")||state.path("invalidNodes").has(id))
                throw ApiError.invalid("bpmn-assembly-active");
            try{
                validate(node);
                String path=testPath(node);
                if(path!=null)FactIssue.require(paths.add(path),"collision");
            }catch(ApiError e){
                if(!FactIssue.matches(e.code())||locks.nodes().containsKey(id))throw e;
                state.withObject("/invalidNodes").putObject(id).put("reason",e.code()).set("edit",nodes.remove(id));
                state.withObject("/pendingRepair").put("NODE:"+id,e.code());
                if(state.get("graphOps") instanceof ObjectNode ops)ops.remove(id);
                count++;
            }
        }
        if(count>0)state.remove(List.of("next","completionPending","authorTicket"));
        return count;
    }
    // A compact correction never lets a model resubmit or change the JUnit source.
    void expand(ObjectNode state,ObjectNode batch){
        var edits=batch.remove("repairScenarios");
        if(edits==null)return;
        FactIssue.require("code".equals(stage)&&edits.isObject()&&!edits.isEmpty()&&!batch.has("nodes"),"repair");
        var nodes=batch.putArray("nodes");
        for(var entry:edits.properties()){
            var bad=state.path("invalidNodes").path(entry.getKey());
            FactIssue.require(bad.path("reason").asText().equals(FactIssue.error("scenario").code())&&entry.getValue().isTextual(),"repair");
            var old=(ObjectNode)bad.get("edit").deepCopy();
            var facts=ModelFacts.parse("IMPLEMENTATION",old.path("statement").asText());
            FactIssue.require(facts!=null&&scenarios.contains(entry.getValue().asText()),"scenario");
            facts.set("scenario",entry.getValue());
            old.remove("statement");old.set("facts",facts);nodes.add(old);
        }
    }
    private Set<String> allowed(String key){
        return "SCENARIO".equals(key)?scenarios:references.getOrDefault(key,Set.of());
    }
    void describe(ObjectNode packet,ObjectNode state){
        var fixes=packet.objectNode();
        var ids=fixes.putObject("allowed");
        var problems=fixes.putArray("issues");
        for(String group:List.of("invalidNodes","retryRejected","pendingRepair")){
            for(var entry:state.path(group).properties()){
                if(problems.size()>=8)break;
                String id=entry.getKey();
                if(group.equals("pendingRepair")){
                    if(!id.startsWith("NODE:")||state.path("invalidNodes").has(id.substring(5)))continue;
                    id=id.substring(5);
                }
                var item=entry.getValue();
                String code=item.isTextual()?item.asText():item.path("reason").asText();
                if(!FactIssue.matches(code))continue;
                var row=problems.addObject().put("id",id).put("reason",AssemblyFormat.hint(code));
                var old=item.path("edit");
                var kind=old.path("kind").asText();
                if(!old.isMissingNode())row.put("read","draft/REJECTED:"+id);
                row.put("kind",ModelFacts.kinds(stage));
                var groups=new LinkedHashSet<>(required(kind));
                if(kind.isEmpty())for(String possible:kinds)groups.addAll(required(possible));
                if(groups.isEmpty()&&kinds.contains("REVIEW"))groups.addAll(references.keySet());
                if("code".equals(stage)){
                    groups.add("SCENARIO");
                    if(group.equals("invalidNodes")&&code.equals(FactIssue.error("scenario").code())){
                        row.put("fix","repairScenarios");
                        row.put("previous",ModelFacts.parse("IMPLEMENTATION",old.path("statement").asText()).path("scenario").asText());
                    }
                }
                for(String key:groups)if(!ids.has(key)&&!allowed(key).isEmpty()){
                    if(ids.toString().length()>1600)break;
                    var list=ids.putObject(key);
                    var sample=list.putArray("ids");
                    allowed(key).stream().sorted().limit(10).forEach(sample::add);
                    if(allowed(key).size()>10)list.put("full","draft/ALLOWED:"+key);
                }
            }
        }
        if(problems.isEmpty())return;
        fixes.put("instruction","Исправь только указанные ID. Прочитай прежнюю запись через MCP, если указано read. Для fix=repairScenarios верни {repairScenarios:{ID:верный_ID_сценария},done:true} без nodes, если меняется только сценарий. Иначе передай исправленный узел с тем же ID. Не повторяй готовые файлы.");
        packet.set("draftRepair",fixes);
        if(packet.get("objectTask") instanceof ObjectNode task&&!packet.has("continuePiece")&&state.path("open").isEmpty()){
            task.put("goal","Сначала исправь draftRepair.issues, затем продолжи недостающие части.");
            var targets=task.putArray("ids");
            for(var problem:problems)targets.add(problem.path("id").asText());
        }
    }
    void entries(List<ObjectLedger.Entry> result,int page,JsonNode state){
        if(!state.has("invalidNodes")&&!state.has("pendingRepair")&&!state.has("retryRejected"))return;
        for(String key:references.keySet())if(allowed(key).size()>10){
            String body=String.join("\n",new TreeSet<>(allowed(key)));
            result.add(new ObjectLedger.Entry("draft",page,"ALLOWED:"+key,"INPUT",body,Workflow.hash(body),List.of()));
        }
    }
}
