package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** Model Response Processing at the inference boundary. Never normalize archived evidence. */
final class ModelResponseProcessor {
    private ModelResponseProcessor() {}

    /** Only a completed response rejected here can enter automatic correction. */
    static final class Rejected extends RuntimeException {
        final ApiError error;
        final Map<String,Object> diagnostic;
        Rejected(ApiError error,String raw,ObjectNode answer,List<Issue> expected) {
            this(error,raw,answer,expected,null);
        }
        Rejected(ApiError error,String raw,ObjectNode answer,List<Issue> expected,String signedTarget) {
            super(error.code(),error);
            this.error=error;
            // Keep only structural information. No model text, file names or arbitrary keys.
            var shape=new TreeMap<String,Object>();
            shape.put("responseSha256",Workflow.hash(raw));
            shape.put("characters",raw.length());
            if(signedTarget!=null)shape.put("repairTarget",signedTarget);
            if(answer!=null) {
                for(String key:List.of("fields","nodes","files","findings","resolutions","checks"))
                    if(answer.has(key))shape.put(key,answer.get(key).size());
                var missing=new LinkedHashSet<String>();
                expected.forEach(i->missing.add(i.id()));
                for(String key:List.of("resolutions","checks"))
                    answer.path(key).forEach(row->missing.remove(row.path("id").asText()));
                if(!missing.isEmpty())shape.put("missingIds",missing.stream().limit(16).toList());
            }
            diagnostic=Map.copyOf(shape);
        }
    }

    private static <T> T process(ObjectMapper mapper,String raw,Map<String,String> binding,List<Issue> expected,
                                  java.util.function.Function<String,T> validate) {
        Input.rejectKeyMaterial(raw);
        boolean patch=binding.containsKey("baseSha256");
        ObjectNode answer=null;
        try {
            if(raw.length()>(patch?BpmnProductRuntimeSupport.ARTIFACT_LIMIT:16000))throw ApiError.invalid(patch?"bpmn-agent-patch-format":"bpmn-collective-reply-format");
            answer=(ObjectNode)(patch?BpmnAgentPatch.parseAnswer(mapper,raw):BpmnReviewFeedback.parse(mapper,raw));
            for(var entry:binding.entrySet()) {
                String key=entry.getKey(),value=entry.getValue();
                if(answer.has(key)&&!value.equals(answer.get(key).textValue()))
                    throw ApiError.invalid(!patch?"bpmn-collective-reply-binding":
                        "baseSha256".equals(key)?"bpmn-agent-patch-hash":"bpmn-agent-patch-format");
                answer.put(key,value);
            }
            String normalized=answer.toString();
            if(normalized.length()>(patch?BpmnProductRuntimeSupport.ARTIFACT_LIMIT:16000))
                throw ApiError.invalid(patch?"bpmn-agent-patch-format":"bpmn-collective-reply-format");
            return validate.apply(normalized);
        } catch(ApiError error) {
            if(!patch&&"bpmn-review-remarks-invalid".equals(error.code()))error=ApiError.invalid("bpmn-collective-reply-format");
            String code=error.code();
            if(!FactIssue.matches(code)&&BpmnAgentPatch.correction(code).isEmpty()&&!code.startsWith("bpmn-collective-reply-")&&
                !Set.of("bpmn-collective-resolution-unproven","bpmn-agent-protected-human-content",
                    "bpmn-agent-assembled-artifact-limit").contains(code))throw error;
            throw new Rejected(error,raw,answer,expected);
        }
    }

    static CollaborationEngine.Review opinion(ObjectMapper mapper,String raw,List<Issue> checks,String material,String type,String role) {
        return process(mapper,raw,Map.of("schemaVersion",BpmnCollectiveReview.OPINION,"artifactType",type,
            "artifactSha256",Workflow.hash(material),"role",role),checks,
            bound->BpmnCollectiveReview.reviewReply(mapper,bound,checks,material,type,role));
    }

    static BpmnCollectiveReview.Integrated patch(ObjectMapper mapper,String raw,String previous,BpmnReviewFeedback.Scope scope,
            BpmnArtifactProtection.Locks locks,String type,List<Issue> issues) {
        return process(mapper,raw,Map.of("schemaVersion",BpmnAgentPatch.VERSION,"baseSha256",scope.baseSha256()),
            issues==null?List.of():issues,bound->issues==null?
                new BpmnCollectiveReview.Integrated(BpmnAgentPatch.apply(mapper,previous,bound,scope,locks,type),List.of()):
                BpmnCollectiveReview.apply(mapper,previous,bound,scope,locks,type,issues));
    }

    /** Only remove accidental outer whitespace when that alone repairs an oversized field. */
    static void repairLength(com.fasterxml.jackson.databind.JsonNode draft,BpmnArtifactProtection.Locks locks){
        for(var node:draft.path("nodes")){
            if(!(node instanceof ObjectNode row)||!row.path("statement").isTextual()||
                locks.nodes().containsKey(row.path("id").asText()))continue;
            String value=row.path("statement").textValue(),trimmed=value.strip();
            if(value.codePointCount(0,value.length())>1500&&!trimmed.isEmpty()&&trimmed.codePointCount(0,trimmed.length())<=1500)
                row.put("statement",trimmed);
        }
    }

    /** The split model stage admits exactly one canonical file. Never guess a conflicting binding. */
    static void bindModelFile(com.fasterxml.jackson.databind.JsonNode draft, BpmnArtifactProtection.Locks locks,
                              java.util.function.Predicate<String> writable, Set<String> changed) {
        String file="architecture-model.json";
        var files=draft.path("files");
        if(!"architecture-model".equals(draft.path("stepId").textValue()) || !files.isObject() ||
            files.size()!=1 || !files.path(file).isTextual() || files.path(file).asText().isBlank()) return;
        for(var node:draft.path("nodes")){
            if(!(node instanceof ObjectNode row) || !"ARCH_MODEL".equals(row.path("kind").textValue())) continue;
            String id=row.path("id").asText("");
            if(id.isBlank() || locks.nodes().containsKey(id) || !writable.test(id)) continue;
            if(!row.hasNonNull("file") || (row.path("file").isTextual() && row.path("file").asText().isBlank())){
                row.put("file",file);
                changed.add(id);
            }
        }
    }

    static String artifact(ObjectMapper mapper,String raw,String type,BpmnArtifactProtection.Locks locks) {
        Input.rejectKeyMaterial(raw);
        try {
            var artifact=BpmnReviewFeedback.parse(mapper,raw);
            if(!type.equals(artifact.path("stepId").textValue()))throw ApiError.invalid("bpmn-agent-artifact-invalid");
            repairLength(artifact,locks);
            bindModelFile(artifact,locks,id->true,new HashSet<>());
            ArchitectureDescriptions.repair(mapper,artifact,locks,id->true,new HashSet<>());
            BpmnArtifactProtection.verify(artifact,locks);
            return artifact.toString();
        } catch(ApiError|IllegalArgumentException invalid) {
            throw new Rejected(ApiError.invalid("bpmn-agent-artifact-invalid"),raw,null,List.of());
        }
    }
}
