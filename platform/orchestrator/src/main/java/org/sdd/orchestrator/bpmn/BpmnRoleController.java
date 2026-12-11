package org.sdd.orchestrator.bpmn;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Same-origin, team-scoped readback of active product passports; no mutation or model calls. */
@RestController
@RequestMapping("/v1/bpmn/teams/{teamId}/roles")
@ConditionalOnProperty(name="sdd.bpmn.product.enabled",havingValue="true")
public final class BpmnRoleController {
    private final Access access;
    private final KaneoTeamDirectory teams;
    private final BpmnProductService product;
    public BpmnRoleController(Access access,KaneoTeamDirectory teams,BpmnProductService product){
        this.access=access;this.teams=teams;this.product=product;
    }
    @GetMapping
    public Map<String,Object> list(@PathVariable String teamId,HttpServletRequest request){
        var actor=access.authenticate(request);
        actor.require("read");
        actor.require("roles:read");
        if(!product.scope().equals(actor.scope())||!product.team().equals(teamId))
            throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-team-forbidden");
        teams.require(actor,teamId,false);
        return product.rolePassports();
    }
}
