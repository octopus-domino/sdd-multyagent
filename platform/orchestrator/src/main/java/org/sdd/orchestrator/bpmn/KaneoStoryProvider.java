package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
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
    public record Project(String id,String name){}
    public record StoryRow(String id,String title,String status){}
    public record StoryPage(List<StoryRow> rows,int page,int totalPages){}
    public List<Project> projects(String team){
        var response=client.kaneoProjects(team,token);
        if(!response.isArray()||response.size()>200)throw ApiError.unavailable("kaneo-directory-invalid");
        List<Project> out=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(JsonNode row:response){
            String id=Input.identifier(row.path("id").asText()),name=Input.text(row,"name",300);
            if(!team.equals(row.path("workspaceId").asText())||!seen.add(id))throw ApiError.unavailable("kaneo-directory-invalid");
            if(row.path("archivedAt").isNull())out.add(new Project(id,name));
        }
        return List.copyOf(out);
    }
    private void verifyProject(String team,String projectId){
        var project=client.kaneoRead("project",projectId,token);
        if(!projectId.equals(project.path("id").asText())||!team.equals(project.path("workspaceId").asText())||!project.path("archivedAt").isNull())
            throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-story-outside-team");
    }
    public StoryPage stories(String team,String projectId,int page){
        verifyProject(team,projectId);
        JsonNode response=client.kaneoBoard(projectId,page,token),data=response.path("data"),pagination=response.path("pagination");
        if(!projectId.equals(data.path("id").asText())||!team.equals(data.path("workspaceId").asText())
            ||!data.path("columns").isArray()||!data.path("plannedTasks").isArray()
            ||pagination.path("page").asInt(-1)!=page||!pagination.path("totalPages").isIntegralNumber())
            throw ApiError.unavailable("kaneo-board-invalid");
        List<StoryRow> rows=new ArrayList<>();Set<String> seen=new HashSet<>();
        List<JsonNode> buckets=new ArrayList<>();buckets.add(data.path("plannedTasks"));
        for(JsonNode column:data.path("columns")){if(!column.path("tasks").isArray())throw ApiError.unavailable("kaneo-board-invalid");if(!column.path("isFinal").asBoolean(false))buckets.add(column.path("tasks"));}
        for(JsonNode bucket:buckets)for(JsonNode row:bucket){
            String id=Input.identifier(row.path("id").asText());
            if(!projectId.equals(row.path("projectId").asText())||!seen.add(id))throw ApiError.unavailable("kaneo-board-invalid");
            rows.add(new StoryRow(id,Input.text(row,"title",300),Input.text(row,"status",100)));
        }
        int total=pagination.path("totalPages").asInt(-1);
        if(total<0||total>10000||rows.size()>100)throw ApiError.unavailable("kaneo-board-invalid");
        return new StoryPage(List.copyOf(rows),page,total);
    }
    public Story read(String team,String storyId){
        Input.identifier(team);Input.identifier(storyId);
        JsonNode task=client.kaneoRead("task",storyId,token);
        if(!storyId.equals(task.path("id").asText())||!team.equals(task.path("workspaceId").asText()))
            throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-story-outside-team");
        String projectId=Input.identifier(task.path("projectId").asText());
        verifyProject(team,projectId);
        String title=Input.text(task,"title",300),description=task.path("description").isNull()?"":task.path("description").asText("");
        if(description.length()>6000||task.path("descriptionDeferred").asBoolean(false))throw ApiError.invalid("bpmn-story-too-large");
        Input.rejectKeyMaterial(title);Input.rejectKeyMaterial(description);
        return new Story(storyId,projectId,title,description,Workflow.hash(team+"\n"+projectId+"\n"+storyId+"\n"+title+"\n"+description));
    }
    public Map<String,Object> execute(String team,String pinnedStory,Map<String,Object> input){
        return execute(team,pinnedStory,input,null);
    }
    Map<String,Object> execute(String team,String pinnedStory,Map<String,Object> input,String project){
        if(!input.keySet().equals(java.util.Set.of("storyId"))||!pinnedStory.equals(input.get("storyId")))
            throw ApiError.invalid("bpmn-story-binding");
        Story s=read(team,pinnedStory);
        if(project!=null&&!project.equals(s.projectId()))throw ApiError.invalid("bpmn-kaneo-task-outside-project");
        return Map.of("story",s.title()+"\n\n"+s.description(),"revision",s.sha256());
    }
}
