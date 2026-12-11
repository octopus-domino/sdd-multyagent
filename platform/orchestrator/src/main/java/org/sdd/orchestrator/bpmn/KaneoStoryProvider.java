package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Real, read-only adapter. Verifies both task and project ownership. No writes or model calls. */
@Component
@ConditionalOnProperty(name="sdd.bpmn.runtime.enabled",havingValue="true")
public final class KaneoStoryProvider {
    public record Story(String id,String projectId,String title,String description,String sha256){}
    private final LocalJsonClient client;
    private final String token;
    public KaneoStoryProvider(LocalJsonClient client,@Value("${sdd.bpmn.authoring.kaneo-token:}") String token){
        this.client=client;this.token=token;
        if(!token.matches("[!-~]{16,1024}"))throw new IllegalStateException("Kaneo credential required");
    }
    public Story read(String team,String storyId){
        Input.identifier(team);Input.identifier(storyId);
        JsonNode task=client.kaneoRead("task",storyId,token);
        if(!storyId.equals(task.path("id").asText())||!team.equals(task.path("workspaceId").asText()))
            throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-story-outside-team");
        String projectId=Input.identifier(task.path("projectId").asText());
        JsonNode project=client.kaneoRead("project",projectId,token);
        if(!projectId.equals(project.path("id").asText())||!team.equals(project.path("workspaceId").asText())||!project.path("archivedAt").isNull())
            throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-story-outside-team");
        String title=Input.text(task,"title",300),description=task.path("description").isNull()?"":task.path("description").asText("");
        if(description.length()>6000||task.path("descriptionDeferred").asBoolean(false))throw ApiError.invalid("bpmn-story-too-large");
        Input.rejectKeyMaterial(title);Input.rejectKeyMaterial(description);
        return new Story(storyId,projectId,title,description,Workflow.hash(team+"\n"+projectId+"\n"+storyId+"\n"+title+"\n"+description));
    }
    public Map<String,Object> execute(String team,String pinnedStory,Map<String,Object> input){
        if(!input.keySet().equals(java.util.Set.of("storyId"))||!pinnedStory.equals(input.get("storyId")))
            throw ApiError.invalid("bpmn-story-binding");
        Story s=read(team,pinnedStory);
        return Map.of("story",s.title()+"\n\n"+s.description(),"revision",s.sha256());
    }
}
