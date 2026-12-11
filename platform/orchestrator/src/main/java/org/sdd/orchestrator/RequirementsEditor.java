package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Human requirements editing, with immutable revisions, real validation and optimistic commit. */
@Service
public class RequirementsEditor {
    private final RunStore runs;
    private final ApprovalEngine approvals;
    private final AgentRuntime runtime;
    private final ArtifactValidation validation;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public RequirementsEditor(RunStore runs,ApprovalEngine approvals,AgentRuntime runtime,
            ArtifactValidation validation,ObjectMapper mapper,PlatformTransactionManager manager) {
        this.runs=runs;this.approvals=approvals;this.runtime=runtime;this.validation=validation;this.mapper=mapper;
        this.tx=new TransactionTemplate(manager);tx.setTimeout(60);
    }

    /** Only requirement/criterion text and new nodes may change. Existing IDs and kinds are stable. */
    static ObjectNode candidate(ObjectNode old,ObjectNode request,ObjectMapper mapper) {
        Input.only(request,"expectedVersion","snapshotSha256","attempt","sha256","title","summary","nodes","reason","action","feedback");
        String title=Input.text(request,"title",200),summary=Input.text(request,"summary",3000);
        Input.rejectKeyMaterial(title);Input.rejectKeyMaterial(summary);
        if(!"requirements".equals(old.path("stepId").asText())||!old.path("nodes").isArray())
            throw ApiError.invalid("requirements-invalid");
        Map<String,String> prior=new LinkedHashMap<>();
        for(JsonNode node:old.path("nodes"))prior.put(node.path("id").asText(),node.path("kind").asText());
        JsonNode proposed=request.path("nodes");
        if(!proposed.isArray()||proposed.isEmpty()||proposed.size()>30)throw ApiError.invalid("requirements-node-count");
        Map<String,String> ids=new LinkedHashMap<>();
        var nodes=mapper.createArrayNode();
        for(JsonNode value:proposed) {
            if(!(value instanceof ObjectNode node))throw ApiError.invalid("requirements-node-invalid");
            Input.only(node,"id","kind","title","statement","links");
            String id=Input.text(node,"id",64),kind=Input.text(node,"kind",16);
            if(!id.matches("^[A-Z][A-Z0-9_]{2,63}$")||!List.of("REQUIREMENT","CRITERION").contains(kind)
                ||ids.putIfAbsent(id,kind)!=null||prior.containsKey(id)&&!prior.get(id).equals(kind))
                throw ApiError.invalid("requirements-node-id-or-kind");
            String name=Input.text(node,"title",200),statement=Input.text(node,"statement",1500);
            Input.rejectKeyMaterial(name);Input.rejectKeyMaterial(statement);
            if(!node.path("links").isArray()||node.path("links").size()>20)throw ApiError.invalid("requirements-links");
            Set<String> seen=new LinkedHashSet<>();
            for(JsonNode link:node.path("links"))
                if(!link.isTextual()||!link.asText().matches("^[A-Z][A-Z0-9_]{2,63}$")||!seen.add(link.asText()))
                    throw ApiError.invalid("requirements-links");
            ObjectNode copy=mapper.createObjectNode().put("id",id).put("kind",kind).put("title",name).put("statement",statement);
            var links=copy.putArray("links");seen.forEach(links::add);nodes.add(copy);
        }
        if(!ids.keySet().containsAll(prior.keySet()))throw ApiError.invalid("requirements-existing-id-required");
        for(JsonNode node:nodes)for(JsonNode link:node.path("links"))
            if(!ids.containsKey(link.asText()))throw ApiError.invalid("requirements-links");
        ObjectNode out=old.deepCopy();out.put("title",title);out.put("summary",summary);out.set("nodes",nodes);
        if(old.equals(out))throw ApiError.invalid("requirements-no-change");
        return out;
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String,Object> review(Access.Identity actor,UUID id,ObjectNode body) {
        Input.only(body,"expectedVersion","snapshotSha256","attempt","sha256","action","feedback");
        Workflow.Run run=runs.lock(actor.scope(),id);
        approvals.requireRequirementsEditor(actor,run);
        if(run.graphVersion()!=4||!"REVIEW".equals(run.approvalPhase())||
            run.version()!=Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE))
            throw new ApiError(HttpStatus.CONFLICT,"requirements-review-conflict");
        String snapshot=Input.text(body,"snapshotSha256",64),sha=Input.text(body,"sha256",64);
        int attempt=Input.integer(body,"attempt",-1,1,Workflow.MAX_ATTEMPTS);
        String action=Input.text(body,"action",16);
        String feedback=body.has("feedback")?Input.text(body,"feedback",1500):null;
        if(feedback!=null)Input.rejectKeyMaterial(feedback);
        runtime.verifyContext(run);runtime.verifyArtifacts(run);
        Workflow.Run next;
        try {
            next=switch(action) {
                case "SUBMIT"->Workflow.submitRequirementsReview(run,actor.id(),snapshot,attempt,sha,feedback);
                case "REWORK"->Workflow.reworkFrom(run,actor.id(),snapshot,"requirements",attempt,sha,feedback);
                default->throw ApiError.invalid("requirements-action-invalid");
            };
        }catch(IllegalStateException conflict){throw new ApiError(HttpStatus.CONFLICT,"requirements-review-conflict");}
        if(!runs.replace(actor.scope(),run,next))throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
        approvals.synchronize(actor.scope(),id);
        return OrchestratorController.summary(next);
    }

    public Map<String,Object> edit(Access.Identity actor,UUID id,ObjectNode body) {
        Workflow.Run before=runs.get(actor.scope(),id);
        approvals.requireRequirementsEditor(actor,before);
        Workflow.Draft original=before.current().getFirst();
        if(before.version()!=Input.integer(body,"expectedVersion",-1,0,Integer.MAX_VALUE)
            ||!before.snapshotSha256().equals(Input.text(body,"snapshotSha256",64))
            ||original.attempt()!=Input.integer(body,"attempt",-1,1,Workflow.MAX_ATTEMPTS)
            ||!original.sha256().equals(Input.text(body,"sha256",64)))
            throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
        String reason=Input.text(body,"reason",1500);Input.rejectKeyMaterial(reason);
        String action=body.has("action")?Input.text(body,"action",16):"SAVE";
        if(!List.of("SAVE","REWORK").contains(action))throw ApiError.invalid("requirements-action-invalid");
        String feedback="REWORK".equals(action)?Input.text(body,"feedback",1500):null;
        if(feedback!=null)Input.rejectKeyMaterial(feedback);
        if("REWORK".equals(action)&&before.graphVersion()!=4)throw ApiError.invalid("requirements-action-invalid");
        String content;
        try {content=mapper.writeValueAsString(candidate(validation.parse(original.content()),body,mapper));}
        catch(java.io.IOException error){throw ApiError.invalid("requirements-invalid");}
        if(content.length()>6000)throw ApiError.invalid("requirements-edit-too-large");
        runtime.verifyContext(before);
        // Long external check outside the run transaction. A concurrent change fails CAS below.
        Workflow.Validation checked=validation.validateRequirementsEdit(before,content);
        if(!"PASS".equals(checked.status()))return Map.of("saved",false,"validation",checked);
        return tx.execute(status->{
            Workflow.Run current=runs.lock(actor.scope(),id);
            if(current.version()!=before.version()||!current.snapshotSha256().equals(before.snapshotSha256()))
                throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
            approvals.requireRequirementsEditor(actor,current);
            runtime.verifyContext(current);
            Workflow.Draft edited=new Workflow.Draft("requirements","analyst",Workflow.Stage.DESIGN,
                current.attempts()+1,content,Workflow.hash(content),original.modelRevision(),original.modelSha256(),
                original.contractSha256(),checked,null,actor.id(),original.attempt());
            Workflow.Run next;
            try {next=Workflow.editRequirements(current,actor.id(),original,edited,reason);}
            catch(IllegalStateException conflict){throw new ApiError(HttpStatus.CONFLICT,"requirements-edit-conflict");}
            if(!runs.replace(actor.scope(),current,next))throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
            if("REWORK".equals(action)) {
                Workflow.Run queued;
                try {queued=Workflow.reworkFrom(next,actor.id(),next.snapshotSha256(),"requirements",edited.attempt(),edited.sha256(),feedback);}
                catch(IllegalStateException conflict){throw new ApiError(HttpStatus.CONFLICT,"requirements-rework-conflict");}
                if(!runs.replace(actor.scope(),next,queued))throw new ApiError(HttpStatus.CONFLICT,"version-conflict");
                next=queued;
            }
            approvals.synchronize(actor.scope(),id);
            return Map.of("saved",true,"validation",checked,"summary",OrchestratorController.summary(next));
        });
    }
}
