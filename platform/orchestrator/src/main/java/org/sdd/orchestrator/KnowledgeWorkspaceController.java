package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.common.LocalJsonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Same-origin facade. Human permissions precede selection of a scoped service credential. */
@RestController
@RequestMapping("/v1/workspace/knowledge")
public final class KnowledgeWorkspaceController {
    private final Access access;
    private final OrchestratorSettings settings;
    private final LocalJsonClient client;
    private final ObjectMapper mapper;
    private final String editor;
    private final String approver;

    public KnowledgeWorkspaceController(Access access,OrchestratorSettings settings,LocalJsonClient client,
            ObjectMapper mapper,@Value("${SDD_KNOWLEDGE_WRITE_TOKEN:}") String editor,
            @Value("${SDD_KNOWLEDGE_APPROVE_TOKEN:}") String approver) {
        this.access=access;this.settings=settings;this.client=client;this.mapper=mapper;
        this.editor=editor;this.approver=approver;
    }
    private Access.Identity identity(HttpServletRequest request) {
        Access.Identity actor=access.authenticate(request);actor.require("read");
        if(!"demo".equals(actor.scope())||!settings.scope().equals(actor.scope()))
            throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        return actor;
    }
    private String credential(Access.Identity actor,boolean drafts) {
        if(actor.permissions().contains("knowledge:write"))return editor;
        if(actor.permissions().contains("knowledge:activate"))return approver;
        if(drafts)throw new ApiError(HttpStatus.FORBIDDEN,"forbidden");
        return settings.knowledgeToken();
    }
    private JsonNode forward(String path,JsonNode body,String token) {
        if(token==null||token.length()<32)throw ApiError.unavailable("knowledge-credential-missing");
        return client.knowledge(settings.knowledgeEndpoint(),path,body,token);
    }
    private int page(int offset) {
        if(offset<0||offset>100000)throw ApiError.invalid("invalid-page");
        return offset;
    }
    @GetMapping("/documents")
    public JsonNode catalog(@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        return forward("/v1/documents?offset="+page(offset),null,credential(identity(request),false));
    }
    @GetMapping("/documents/{id}")
    public JsonNode active(@PathVariable String id,HttpServletRequest request) {
        identity(request);
        return forward("/v1/documents/"+Input.identifier(id),null,settings.knowledgeToken());
    }
    @GetMapping("/documents/{id}/history")
    public JsonNode history(@PathVariable String id,@RequestParam(defaultValue="0") int offset,HttpServletRequest request) {
        return forward("/v1/documents/"+Input.identifier(id)+"/history?offset="+page(offset),null,credential(identity(request),true));
    }
    @GetMapping("/documents/{id}/revisions/{revision}")
    public JsonNode revision(@PathVariable String id,@PathVariable String revision,HttpServletRequest request) {
        return forward("/v1/documents/"+Input.identifier(id)+"/revisions/"+Input.identifier(revision),null,credential(identity(request),true));
    }
    @PostMapping("/search")
    public JsonNode search(HttpServletRequest request) {
        identity(request);ObjectNode body=Input.read(request,mapper);
        Input.only(body,"query","service","limit");
        body.put("mode","lexical");
        return forward("/v1/knowledge/search",body,settings.knowledgeToken());
    }
    @PostMapping("/documents/{id}/revisions")
    public JsonNode create(@PathVariable String id,HttpServletRequest request) {
        Access.Identity actor=identity(request);actor.require("knowledge:write");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"revision","title","service","content");
        String revision=Input.id(body,"revision");
        // Source and human author are recorded by the trusted facade, not user-provided.
        body.put("source","workspace:"+actor.id()+"/"+Input.identifier(id));
        body.put("sourceRevision",revision);
        return forward("/v1/documents/"+id+"/revisions",body,editor);
    }
    @PostMapping("/documents/{id}/activate")
    public JsonNode activate(@PathVariable String id,HttpServletRequest request) {
        Access.Identity actor=identity(request);actor.require("knowledge:activate");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"revision","expectedCurrentRevision","approvalRef");
        body.put("approvalRef","workspace:"+actor.id()+": "+Input.text(body,"approvalRef",240));
        return forward("/v1/documents/"+Input.identifier(id)+"/activate",body,approver);
    }
    @PostMapping("/documents/{id}/revoke")
    public JsonNode revoke(@PathVariable String id,HttpServletRequest request) {
        Access.Identity actor=identity(request);actor.require("knowledge:activate");
        ObjectNode body=Input.read(request,mapper);
        Input.only(body,"expectedCurrentRevision","reasonRef");
        body.put("reasonRef","workspace:"+actor.id()+": "+Input.text(body,"reasonRef",240));
        return forward("/v1/documents/"+Input.identifier(id)+"/revoke",body,approver);
    }
}
