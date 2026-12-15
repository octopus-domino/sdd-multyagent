package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.ArtifactValidation;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** Schema 3.0 checks the full graph, but only runs content tools on the candidate.
 * Never project an unverified predecessor or change the candidate. */
record VerifiedDependencies(List<String> documents,Map<String,String> receipts) {
    static VerifiedDependencies read(ObjectMapper mapper,UUID run,String policy,String target,
                                     Map<String,BpmnProductEvidence.Accepted> deps,List<Work> history){
        var docs=new ArrayList<String>();
        var pins=new TreeMap<String,String>();
        var evidence=new BpmnProductEvidence(mapper);
        for(var a:deps.values()){
            Work w=evidence.validation(history,a.type(),a.content());
            var receipt=evidence.meta(w).path("receipt");
            var r=mapper.convertValue(receipt,BpmnArtifactVerifier.Evidence.class);
            if(!a.sourceTaskId().equals(history.get(evidence.currentIndex(history,a.type(),a.content())).taskId())
                ||!Workflow.hash(a.content()).equals(a.sha256())||r==null||!a.sha256().equals(r.artifactSha256())
                ||!run.toString().equals(r.runId())||!"PASS".equals(r.status())||!BpmnProductService.acceptsPredecessor(policy,r.policySha256())
                ||r.receiptId()==null||!r.receiptId().equals(w.result().get("receipt"))||r.checks()==null
                ||r.checks().stream().anyMatch(c->!"PASS".equals(c.status())&&!"NOT_APPLICABLE".equals(c.status())&&!"WARN".equals(c.status()))
                ||!ArtifactValidation.requiredChecks(a.type(),r.checks()))
                throw ApiError.invalid("bpmn-validation-dependency-unverified");
            docs.add(project(mapper,a.content(),target));
            pins.put(a.type(),r.receiptId());
        }
        return new VerifiedDependencies(List.copyOf(docs),Collections.unmodifiableMap(pins));
    }
    static String project(ObjectMapper mapper,String raw,String target){
        try{
            var doc=(ObjectNode)mapper.readTree(raw);
            doc.put("title","-").put("summary",Workflow.hash(raw));
            for(var node:doc.path("nodes"))((ObjectNode)node).put("title","-").put("statement","-");
            // Keep every path, operation ID and link. Graph rules parse the browser suite,
            // and OpenAPI validation compares operations to the actual model.
            var files=(ObjectNode)doc.path("files");
            for(var name:files.properties().stream().map(Map.Entry::getKey).toList()){
                if(name.equals("src/test/browser/ui.json")||("api".equals(target)&&name.equals("architecture-model.json")))continue;
                files.put(name,"-");
            }
            return mapper.writeValueAsString(doc);
        }catch(Exception invalid){throw ApiError.invalid("bpmn-validation-dependency-invalid");}
    }
}
