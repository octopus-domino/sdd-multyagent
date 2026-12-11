package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.sdd.common.ApiError;
import org.springframework.stereotype.Component;

/** Разделяет логические документы и API; связывает их с реальными версиями исходных пакетов. */
@Component
public final class ApprovalArtifacts {
    private final ObjectMapper mapper;
    private final ArtifactValidation validation;
    public ApprovalArtifacts(ObjectMapper mapper,ArtifactValidation validation) {this.mapper=mapper;this.validation=validation;}
    /** Внутреннее представление; не поступает из браузера. */
    private record Part(String key,String type,String step,int attempt,String digest,JsonNode nodes) {}
    /** Типы текущих шагов; API — самостоятельный артефакт внутри архитектурного пакета. */
    private static String type(String step) {
        return switch(step) {
            case "automated-tests"->"AUTOTESTS";
            default->step.replace('-','_').toUpperCase(java.util.Locale.ROOT);
        };
    }
    /** Получает только принятые формально проверенные результаты. */
    public List<ApprovalGraph.Revision> revisions(Workflow.Run run,ApprovalState.Policy policy,boolean security) {
        try {
            List<Part> parts=new ArrayList<>();
            if(run.graphVersion()<4)parts.add(new Part("story","STORY","story",0,Workflow.hash(mapper.writeValueAsString(List.of(
                run.storyId(),run.service(),run.story(),run.query(),run.externalApprovalRequired()))),mapper.createArrayNode()));
            Map<String,List<String>> stepKeys=new LinkedHashMap<>();
            Map<String,String> nodeKeys=new LinkedHashMap<>();
            for(Workflow.Draft draft:run.current()) {
                if(draft.validation()==null||!"PASS".equals(draft.validation().status())||
                        !Workflow.hash(draft.content()).equals(draft.sha256()))throw new IllegalArgumentException("draft-invalid");
                ObjectNode doc=validation.parse(draft.content());
                String step=draft.stepId();
                List<String> keys=new ArrayList<>();
                keys.add(step);
                if(run.graphVersion()==1&&"architecture".equals(step)) {
                    var design=mapper.createArrayNode();
                    var interfaces=mapper.createArrayNode();
                    var model=mapper.createArrayNode();
                    for(JsonNode node:doc.path("nodes")) {
                        if("INTERFACE".equals(node.path("kind").asText()))interfaces.add(node);
                        else if("ARCH_MODEL".equals(node.path("kind").asText()))model.add(node);else design.add(node);
                    }
                    ObjectNode onlyDesign=doc.deepCopy();onlyDesign.set("nodes",design);onlyDesign.set("files",mapper.createObjectNode());
                    parts.add(new Part(step,"ARCHITECTURE",step,draft.attempt(),Workflow.hash(mapper.writeValueAsString(onlyDesign)),design));
                    if(model.isEmpty()||!doc.path("files").has("architecture-model.json"))throw new IllegalArgumentException("architecture-model-required");
                    ObjectNode modelDoc=mapper.createObjectNode();modelDoc.set("nodes",model);
                    modelDoc.set("file",doc.path("files").path("architecture-model.json"));keys.add("architecture-model");
                    parts.add(new Part("architecture-model","ARCHITECTURE_MODEL",step,draft.attempt(),Workflow.hash(mapper.writeValueAsString(modelDoc)),model));
                    if(!interfaces.isEmpty()||doc.path("files").has("openapi.json")) {
                        ObjectNode api=mapper.createObjectNode();api.set("nodes",interfaces);api.set("file",doc.path("files").path("openapi.json"));
                        api.set("apiChange",doc.path("apiChange"));keys.add("api");
                        parts.add(new Part("api","API",step,draft.attempt(),Workflow.hash(mapper.writeValueAsString(api)),interfaces));
                    }
                } else parts.add(new Part(step,type(step),step,draft.attempt(),draft.sha256(),doc.path("nodes")));
                stepKeys.put(step,List.copyOf(keys));
            }
            for(Part part:parts)for(JsonNode node:part.nodes()) {
                if(nodeKeys.putIfAbsent(node.path("id").asText(),part.key())!=null)throw new IllegalArgumentException("duplicate-node");
            }
            List<ApprovalGraph.Unit> units=new ArrayList<>();
            for(Part part:parts) {
                if(!policy.config().rules().containsKey(part.type()))throw new IllegalArgumentException("unknown-artifact-type");
                LinkedHashSet<String> deps=new LinkedHashSet<>();
                if(run.graphVersion()<4&&"requirements".equals(part.step()))deps.add("story");
                if("architecture-model".equals(part.key()))deps.add("architecture");
                if("api".equals(part.key())){deps.add("architecture");deps.add("architecture-model");}
                // Явные ссылки обязательны. Дополнительно учитываем фактически переданные входы роли.
                for(JsonNode node:part.nodes())for(JsonNode link:node.path("links")) {
                    String target=nodeKeys.get(link.asText());
                    if(target==null)throw new IllegalArgumentException("missing-dependency");
                    if(!target.equals(part.key()))deps.add(target);
                }
                Workflow.steps(run).stream().filter(s->s.id().equals(part.step())).findFirst().ifPresent(s->{
                    for(String input:s.inputs()) {
                        if("architecture-review".equals(input)&&!run.requiresArchitectureReview())continue;
                        List<String> keys=stepKeys.get(input);
                        if(keys==null)throw new IllegalArgumentException("missing-step-dependency");
                        deps.addAll(keys);
                    }
                });
                deps.remove(part.key());
                ApprovalGraph.Unit unit=new ApprovalGraph.Unit(part.key(),part.type(),part.step(),part.attempt(),part.digest(),"0".repeat(64),List.copyOf(deps));
                String route=ApprovalPolicy.routeKey(ApprovalPolicy.route(part.type(),policy.config().rules().get(part.type()),
                    architectureImpact(run,unit),run.externalApprovalRequired(),security));
                units.add(new ApprovalGraph.Unit(part.key(),part.type(),part.step(),part.attempt(),part.digest(),route,List.copyOf(deps)));
            }
            if(run.graphVersion()>=3) {
                Map<String,String> contexts=new LinkedHashMap<>();
                for(var unit:units)if(!"story".equals(unit.key())) {
                    if(run.contextPackageId()==null)throw new IllegalArgumentException("context-missing");
                    String context=run.contextPackageId().toString();
                    Workflow.Draft draft=run.current().stream().filter(d->d.stepId().equals(unit.stepId())).findFirst().orElseThrow();
                    if(draft.editedBy()!=null)context+="|human:"+draft.editedBy()+":"+draft.attempt();
                    contexts.put(unit.key(),context);
                }
                String root=policy.id()+"|"+policy.sha256()+"|"+run.workflowSha256();
                if(run.graphVersion()==4)root+="|story:"+Workflow.hash(mapper.writeValueAsString(List.of(
                    run.storyId(),run.service(),run.story(),run.query(),run.externalApprovalRequired(),run.creator())));
                return ApprovalGraph.revisions(units,root,contexts);
            }
            return ApprovalGraph.revisions(units,policy.id()+"|"+policy.sha256()+"|"+run.workflowSha256()+"|"+run.contextPackageId());
        }catch(Exception e){throw ApiError.unavailable("approval-artifact-graph-invalid");}
    }
    public java.util.Set<String> independent(Workflow.Run run,String target) {
        return DependencyPlanner.independent(run,target,mapper);
    }
    /** При проектировании архитектурная применимость ещё не снята решением G-DESIGN. */
    public boolean architectureImpact(Workflow.Run run,ApprovalGraph.Unit unit) {
        return "story".equals(unit.stepId())||Workflow.steps(run).stream().anyMatch(s->s.id().equals(unit.stepId())&&s.stage()==Workflow.Stage.DESIGN)
                ||run.requiresArchitectureReview();
    }
    /** Роль автора определяется доверенным графом, а не содержимым JSON. */
    public String producer(ApprovalGraph.Unit unit) {
        return "story".equals(unit.stepId())?"story":Workflow.STEPS.stream().filter(s->s.id().equals(unit.stepId()))
                .findFirst().orElseThrow().role();
    }
}
