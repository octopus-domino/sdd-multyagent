package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Kaneo workspace ID is the team key. Explicit per-identity grants intersect live Kaneo results. */
@Component
@ConditionalOnProperty(name="sdd.bpmn.authoring.enabled",havingValue="true")
public final class KaneoTeamDirectory {
    public record Team(String id,String name,boolean editable){}
    private final LocalJsonClient client;
    private final String token;
    private final Map<String,Set<String>> grants;
    public KaneoTeamDirectory(LocalJsonClient client,ObjectMapper mapper,
        @Value("${sdd.bpmn.authoring.kaneo-token:}") String token,
        @Value("${sdd.bpmn.authoring.team-grants:}") String raw) {
        this.client=client;this.token=token;
        if(!token.matches("[!-~]{16,1024}"))throw new IllegalStateException("Kaneo read credential required");
        try{
            JsonNode config=mapper.readTree(raw);if(!config.isObject()||config.size()>200)throw new IllegalArgumentException();
            Map<String,Set<String>> result=new HashMap<>();
            config.fields().forEachRemaining(e->{
                String actor=Input.identifier(e.getKey());JsonNode ids=e.getValue();
                if(!ids.isArray()||ids.size()>100)throw new IllegalArgumentException();
                Set<String> values=new HashSet<>();
                for(JsonNode id:ids){if(!id.isTextual())throw new IllegalArgumentException();values.add(Input.identifier(id.asText()));}
                result.put(actor,Set.copyOf(values));
            });grants=Map.copyOf(result);
        }catch(Exception invalid){throw new IllegalStateException("Invalid Kaneo team grants");}
    }
    public List<Team> list(Access.Identity actor){
        actor.require("read");
        var allowed=grants.getOrDefault(actor.id(),Set.of());if(allowed.isEmpty())return List.of();
        JsonNode rows=BpmnCapacity.directory(()->client.kaneoAreas(token));if(!rows.isArray()||rows.size()>200)throw ApiError.unavailable("kaneo-directory-invalid");
        List<Team> teams=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(JsonNode row:rows){
            String id=row.path("id").asText(""),name=row.path("name").asText("");
            if(!id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")||name.isBlank()||name.length()>300||!seen.add(id))
                throw ApiError.unavailable("kaneo-directory-invalid");
            if(allowed.contains(id))teams.add(new Team(id,name,actor.permissions().contains("process:edit")));
        }
        return List.copyOf(teams);
    }
    public void require(Access.Identity actor,String team,boolean write){
        Input.identifier(team);
        if(write)actor.require("process:edit");
        if(list(actor).stream().noneMatch(t->t.id().equals(team)))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-team-forbidden");
    }
}
