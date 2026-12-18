package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.OrchestratorSettings;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/bpmn")
@ConditionalOnProperty(name="sdd.bpmn.authoring.enabled",havingValue="true")
public final class ProcessAuthoringController {
    private final Access access;private final OrchestratorSettings settings;private final KaneoTeamDirectory teams;
    private final ProcessDraftStore store;private final TemplateCatalog templates;private final ObjectMapper mapper;
    public ProcessAuthoringController(Access access,OrchestratorSettings settings,KaneoTeamDirectory teams,
        ProcessDraftStore store,TemplateCatalog templates,ObjectMapper mapper){
        this.access=access;this.settings=settings;this.teams=teams;this.store=store;this.templates=templates;this.mapper=mapper;
    }
    private Access.Identity actor(HttpServletRequest request){
        var a=access.authenticate(request);a.require("read");
        if(!settings.scope().equals(a.scope()))throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");return a;
    }
    private Access.Identity team(HttpServletRequest request,String id,boolean write){var a=actor(request);teams.require(a,id,write);return a;}
    @GetMapping("/me") public Map<String,Object> me(HttpServletRequest request){
        var a=actor(request);return Map.of("id",a.id(),"scope",a.scope(),"permissions",a.permissions());
    }
    @GetMapping("/teams") public List<KaneoTeamDirectory.Team> teams(HttpServletRequest request){return teams.list(actor(request));}
    @GetMapping("/templates") public List<TemplateCatalog.Template> templates(HttpServletRequest request){actor(request);return templates.list();}
    @GetMapping("/teams/{teamId}/drafts") public List<ProcessDraftStore.Draft> list(@PathVariable String teamId,HttpServletRequest request){return store.list(team(request,teamId,false),teamId);}
    @GetMapping("/teams/{teamId}/packages/{id}/approvals") public List<ProcessDraftStore.ApprovalView> approvals(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        return store.approvals(team(request,teamId,false),teamId,id);
    }
    @GetMapping("/teams/{teamId}/drafts/{id}") public ProcessDraftStore.Draft get(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){return store.get(team(request,teamId,false),teamId,id);}
    @PostMapping("/teams/{teamId}/clone") public ProcessDraftStore.Draft clone(@PathVariable String teamId,HttpServletRequest request){
        var a=team(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"id","templateId","templateRevision","methodRevision");
        UUID id=uuid(Input.text(b,"id",36));int revision=Input.integer(b,"templateRevision",-1,1,1000);
        if(b.has("methodRevision")){
            if(!BmadPackage.REV.equals(Input.text(b,"methodRevision",40))||!BmadPackage.ROOT.equals(Input.id(b,"templateId")))
                throw ApiError.invalid("bpmn-method-package");
            return store.clonePackage(a,teamId,id,BmadPackage.ROOT,revision,true);
        }
        return store.clonePackage(a,teamId,id,Input.id(b,"templateId"),revision);
    }
    @PostMapping("/teams/{teamId}/drafts/{id}") public ProcessDraftStore.Draft save(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var a=team(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"name","xml","expectedVersion");
        String name=Input.text(b,"name",150),xml=Input.text(b,"xml",240000);Input.rejectKeyMaterial(name);Input.rejectKeyMaterial(xml);
        int expected=Input.integer(b,"expectedVersion",-2,-1,1000);if(expected< -1)throw ApiError.invalid("bpmn-draft-version");
        return store.save(a,teamId,id,expected,name,xml);
    }
    @GetMapping("/teams/{teamId}/drafts/{id}/history") public List<ProcessDraftStore.Revision> history(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){return store.history(team(request,teamId,false),teamId,id);}
    @GetMapping("/teams/{teamId}/drafts/{id}/revisions/{version}") public ProcessDraftStore.Draft revision(@PathVariable String teamId,@PathVariable UUID id,@PathVariable int version,HttpServletRequest request){return store.revision(team(request,teamId,false),teamId,id,version);}
    @PostMapping("/teams/{teamId}/drafts/{id}/archive") public Map<String,Object> archive(@PathVariable String teamId,@PathVariable UUID id,HttpServletRequest request){
        var a=team(request,teamId,true);var b=Input.read(request,mapper);Input.only(b,"expectedVersions");var rows=b.path("expectedVersions");if(!rows.isObject()||rows.isEmpty()||rows.size()>200)throw ApiError.invalid("bpmn-draft-version");
        Map<UUID,Integer> expected=new HashMap<>();rows.fields().forEachRemaining(e->{if(!e.getValue().isIntegralNumber()||!e.getValue().canConvertToInt()||e.getValue().intValue()<0||e.getValue().intValue()>1000)throw ApiError.invalid("bpmn-draft-version");expected.put(uuid(e.getKey()),e.getValue().intValue());});
        store.archive(a,teamId,id,expected);return Map.of("archived",true);
    }
    private static UUID uuid(String id){try{return UUID.fromString(id);}catch(IllegalArgumentException ex){throw ApiError.invalid("bpmn-draft-id");}}
}
