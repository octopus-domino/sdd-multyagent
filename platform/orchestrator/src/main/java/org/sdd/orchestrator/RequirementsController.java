package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/workspace/runs/{id}/requirements")
public class RequirementsController {
    private final Access access;
    private final OrchestratorSettings settings;
    private final RequirementsEditor editor;
    private final ObjectMapper mapper;
    public RequirementsController(Access access,OrchestratorSettings settings,RequirementsEditor editor,ObjectMapper mapper) {
        this.access=access;this.settings=settings;this.editor=editor;this.mapper=mapper;
    }
    @PostMapping("/review")
    public Map<String,Object> review(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=access.authenticate(request);actor.require("read");
        if(!settings.scope().equals(actor.scope()))throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        actor.require("approve:analyst");
        return editor.review(actor,id,Input.read(request,mapper));
    }
    @PostMapping("/edit")
    public Map<String,Object> edit(@PathVariable UUID id,HttpServletRequest request) {
        Access.Identity actor=access.authenticate(request);actor.require("read");
        if(!settings.scope().equals(actor.scope()))throw new ApiError(HttpStatus.FORBIDDEN,"scope-not-served");
        actor.require("approve:analyst");
        return editor.edit(actor,id,Input.read(request,mapper));
    }
}
