package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.http.HttpStatus;

/** Actual task mutations, restricted to integration-owned tasks of one explicitly admitted project. */
public final class KaneoTaskExecutor {
    public record Config(String teamId,String projectId,String openStatus,String reworkStatus,String doneStatus,Map<String,String> assignees){
        public Config{
            Input.identifier(teamId);Input.identifier(projectId);Input.identifier(openStatus);Input.identifier(reworkStatus);Input.identifier(doneStatus);
            if(openStatus.equals(doneStatus)||reworkStatus.equals(doneStatus))throw new IllegalArgumentException("Kaneo final status");
            assignees=Map.copyOf(assignees);assignees.forEach((role,user)->{Input.identifier(role);Input.identifier(user);});
        }
    }
    public record TaskRef(String id,String role,String artifactType,String revision){}
    private final LocalJsonClient client;private final ObjectMapper mapper;private final Config config;private final String token;
    public KaneoTaskExecutor(LocalJsonClient client,ObjectMapper mapper,Config config,String token){
        this.client=client;this.mapper=mapper;this.config=config;this.token=token;
        if(token==null||!token.matches("[!-~]{16,1024}"))throw new IllegalArgumentException("Kaneo write credential");
    }
    private JsonNode task(String id){
        Input.identifier(id);JsonNode row=client.kaneoRead("task",id,token);
        if(!id.equals(row.path("id").asText())||!config.projectId().equals(row.path("projectId").asText())||
                !config.teamId().equals(row.path("workspaceId").asText()))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-kaneo-task-outside-project");
        return row;
    }
    private static String marker(UUID run){return "SDD-RUN:"+run;}
    private String tag(UUID run,UUID operation,String artifactType){return marker(run)+"\nSDD-OP:"+operation+"\nSDD-ARTIFACT:"+artifactType;}
    private JsonNode owned(UUID run,String id){
        JsonNode row=task(id);String desc=row.path("description").asText("");
        if(!desc.startsWith(marker(run)+"\n"))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-kaneo-task-not-owned");
        return row;
    }
    /** Check actual configured column semantics before any mutation. */
    public void verifyProject(String team,String story){
        if(!config.teamId().equals(team))throw new ApiError(HttpStatus.FORBIDDEN,"bpmn-kaneo-task-outside-project");
        task(story);
        JsonNode p=client.kaneoRead("project",config.projectId(),token);
        if(!config.projectId().equals(p.path("id").asText())||!team.equals(p.path("workspaceId").asText())||!p.path("archivedAt").isNull())
            throw ApiError.invalid("bpmn-kaneo-project");
        JsonNode board=client.kaneoBoard(config.projectId(),1,token).path("data");
        if(!team.equals(board.path("workspaceId").asText())||!config.projectId().equals(board.path("id").asText())||!board.path("columns").isArray())
            throw ApiError.unavailable("kaneo-board-invalid");
        Map<String,Boolean> columns=new HashMap<>();
        for(var col:board.path("columns")){
            if(!col.path("isFinal").isBoolean())throw ApiError.unavailable("kaneo-board-invalid");
            columns.put(col.path("slug").asText(),col.path("isFinal").booleanValue());
        }
        if(!Boolean.FALSE.equals(columns.get(config.openStatus()))||!Boolean.FALSE.equals(columns.get(config.reworkStatus()))||
                !Boolean.TRUE.equals(columns.get(config.doneStatus())))throw ApiError.invalid("bpmn-kaneo-columns");
    }
    public void verifyType(UUID run,String id,String type){
        String description=owned(run,id).path("description").asText("");
        if(!BpmnProductOperations.artifactType(type)||!description.contains("\nSDD-ARTIFACT:"+type+"\n"))throw ApiError.invalid("bpmn-kaneo-task-binding");
    }
    public void verifyTask(UUID run,String id,String role,String type){
        JsonNode row=owned(run,id);
        String description=row.path("description").asText("");
        if(!description.contains("\nSDD-ARTIFACT:"+type+"\n")||!description.contains("\nSDD-ROLE:"+role+"\n")
            ||!assignee(role).equals(row.path("userId").asText()))throw ApiError.invalid("bpmn-kaneo-task-binding");
    }
    private String assignee(String role){
        String user=config.assignees().get(role);if(user==null)throw ApiError.invalid("bpmn-kaneo-role-unassigned");return user;
    }
    private String revision(JsonNode task){return Workflow.hash(task.path("id").asText()+"|"+task.path("status").asText()+"|"+task.path("userId").asText()+"|"+task.path("description").asText());}
    private static ApiError unconfirmed(){return ApiError.unavailable("bpmn-kaneo-reconciliation-unconfirmed");}
    /** Positive readback only: a missing link is not proof that the create did not happen. */
    private TaskRef readCreated(UUID run,UUID operation,String story,String title,String description,String role,String type){
        String exact=tag(run,operation,type)+"\nSDD-ROLE:"+role+"\nИстория Kaneo: "+story+"\n\n"+description;
        JsonNode links=client.kaneoRelated("task-relation",story,token);
        if(!links.isArray()||links.size()>1000)throw unconfirmed();
        Set<String> matches=new HashSet<>();
        JsonNode confirmed=null;
        for(var link:links){
            if(!story.equals(link.path("sourceTaskId").asText())||!"subtask".equals(link.path("relationType").asText()))continue;
            String id=Input.identifier(link.path("targetTaskId").asText());
            JsonNode row=task(id);
            if(!row.path("description").asText().startsWith(tag(run,operation,type)+"\n"))continue;
            if(!matches.add(id)||!exact.equals(row.path("description").asText())||!title.equals(row.path("title").asText())||
                !assignee(role).equals(row.path("userId").asText())||!config.openStatus().equals(row.path("status").asText()))throw unconfirmed();
            confirmed=row;
        }
        if(matches.size()!=1||confirmed==null)throw unconfirmed();
        return new TaskRef(matches.iterator().next(),role,type,revision(confirmed));
    }
    private TaskRef createOne(UUID run,UUID operation,String story,String title,String description,String role,String type){
        String user=assignee(role);
        if(title.isBlank()||title.length()>300||description.length()>8000||!BpmnProductOperations.artifactType(type))throw ApiError.invalid("bpmn-kaneo-task-contract");
        Input.rejectKeyMaterial(title);Input.rejectKeyMaterial(description);
        String exact=tag(run,operation,type)+"\nSDD-ROLE:"+role+"\nИстория Kaneo: "+story+"\n\n"+description;
        var body=mapper.createObjectNode().put("title",title).put("description",exact).put("priority","no-priority").put("status",config.openStatus()).put("userId",user);
        JsonNode created=client.kaneoWrite("create",config.projectId(),body,token);
        String id=Input.identifier(created.path("id").asText());
        JsonNode confirmed=owned(run,id);
        if(!exact.equals(confirmed.path("description").asText())||!title.equals(confirmed.path("title").asText())||
                !user.equals(confirmed.path("userId").asText())||!config.openStatus().equals(confirmed.path("status").asText()))
            throw ApiError.unavailable("bpmn-kaneo-create-readback");
        client.kaneoWrite("relation",story,mapper.createObjectNode().put("sourceTaskId",story).put("targetTaskId",id).put("relationType","subtask"),token);
        JsonNode links=client.kaneoRelated("task-relation",id,token);
        boolean linked=false;for(var link:links)if(story.equals(link.path("sourceTaskId").asText())&&id.equals(link.path("targetTaskId").asText())&&"subtask".equals(link.path("relationType").asText()))linked=true;
        if(!linked)throw ApiError.unavailable("bpmn-kaneo-relation-readback");
        return new TaskRef(id,role,type,revision(confirmed));
    }
    public TaskRef create(UUID run,UUID operation,String team,String story,String title,String description,String role,String type){
        verifyProject(team,story);return createOne(run,operation,story,title,description,role,type);
    }
    public TaskRef reconcileCreate(UUID run,UUID operation,String team,String story,String title,String description,String role,String type){
        verifyProject(team,story);return readCreated(run,operation,story,title,description,role,type);
    }
    /** A single approved decomposition may contain several tasks per role. One deliverable type per task in this pilot. */
    public Map<String,TaskRef> createMany(UUID run,UUID operation,String team,String story,JsonNode plan){
        return createMany(run,operation,team,story,plan,false);
    }
    public Map<String,TaskRef> reconcileMany(UUID run,UUID operation,String team,String story,JsonNode plan){
        return createMany(run,operation,team,story,plan,true);
    }
    private Map<String,TaskRef> createMany(UUID run,UUID operation,String team,String story,JsonNode plan,boolean reconcile){
        verifyProject(team,story);
        if(!"implementation-plan".equals(plan.path("stepId").asText())||!plan.path("nodes").isArray()||plan.path("nodes").isEmpty()||plan.path("nodes").size()>30)
            throw ApiError.invalid("bpmn-decomposition-invalid");
        record Item(String title,String statement,String role,String type){}
        Map<String,Item> items=new LinkedHashMap<>();
        // Complete validation before first side effect.
        for(var n:plan.path("nodes")){
            if(!"TASK".equals(n.path("kind").asText()))throw ApiError.invalid("bpmn-decomposition-invalid");
            String type=Input.text(n,"artifactType",64),role=Input.text(n,"role",32),title=Input.text(n,"title",200),statement=Input.text(n,"statement",1500);
            assignee(role);Input.rejectKeyMaterial(title);Input.rejectKeyMaterial(statement);
            if(!BpmnProductOperations.artifactType(type)||Set.of("requirements","implementation-plan").contains(type)||items.putIfAbsent(type,new Item(title,statement,role,type))!=null)
                throw ApiError.invalid("bpmn-decomposition-task-type");
        }
        Set<String> required=new HashSet<>(BpmnProductOperations.artifactTypes());
        required.removeAll(Set.of("requirements","implementation-plan"));
        if(!items.keySet().equals(required))throw ApiError.invalid("bpmn-decomposition-incomplete");
        Map<String,TaskRef> tasks=new LinkedHashMap<>();
        for(var item:items.values()){
            UUID sub=UUID.nameUUIDFromBytes((operation+"|"+item.type()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            tasks.put(item.type(),reconcile?readCreated(run,sub,story,item.title(),item.statement(),item.role(),item.type()):createOne(run,sub,story,item.title(),item.statement(),item.role(),item.type()));
        }
        return Map.copyOf(tasks);
    }
    public String assign(UUID run,String id,String role){
        owned(run,id);String user=assignee(role);
        client.kaneoWrite("assignee",id,mapper.createObjectNode().put("userId",user),token);
        var confirmed=owned(run,id);
        if(!user.equals(confirmed.path("userId").asText()))throw ApiError.unavailable("bpmn-kaneo-assign-readback");
        return revision(confirmed);
    }
    private String commentText(UUID run,UUID operation,String heading,String content){
        Input.rejectKeyMaterial(content);
        // Reversible escaping; avoids mentions without losing the exact original bytes.
        String text=marker(run)+"\nSDD-OP:"+operation+"\n"+heading+"\nEncoding: SDD-escaped-v1\n\n"+
            content.replace("\\","\\\\").replace("@","\\u0040");
        if(text.length()>10000)throw ApiError.invalid("bpmn-kaneo-comment-limit");
        return text;
    }
    private void comment(UUID run,UUID operation,String id,String heading,String content){
        owned(run,id);
        String text=commentText(run,operation,heading,content);
        JsonNode created=client.kaneoWrite("comment",id,mapper.createObjectNode().put("content",text),token);
        String comment=Input.identifier(created.path("id").asText());
        JsonNode rows=client.kaneoRelated("comment",id,token);
        boolean found=false;for(var row:rows)if(comment.equals(row.path("id").asText())&&id.equals(row.path("taskId").asText())&&text.equals(row.path("content").asText()))found=true;
        if(!found)throw ApiError.unavailable("bpmn-kaneo-comment-readback");
    }
    private String reconcileComment(UUID run,UUID operation,String id,String heading,String content,String status){
        JsonNode row=owned(run,id);
        String exact=commentText(run,operation,heading,content);
        JsonNode comments=client.kaneoRelated("comment",id,token);
        if(!comments.isArray()||comments.size()>1000||!status.equals(row.path("status").asText()))throw unconfirmed();
        int matched=0;for(var item:comments){
            if(id.equals(item.path("taskId").asText())&&exact.equals(item.path("content").asText()))matched++;
        }
        if(matched!=1)throw unconfirmed();
        return revision(row);
    }
    public String reconcilePublish(UUID run,UUID operation,String id,String artifact,String exactHash){
        if(!Workflow.hash(artifact).equals(exactHash))throw unconfirmed();
        return reconcileComment(run,operation,id,"Принятый результат · SHA-256 "+exactHash,artifact,config.doneStatus());
    }
    public String reconcileRework(UUID run,UUID operation,String id,String feedback,String exactRevision){
        return reconcileComment(run,operation,id,"Доработка редакции "+exactRevision,feedback,config.reworkStatus());
    }
    public String reconcileAssign(UUID run,String id,String role){
        JsonNode row=owned(run,id);if(!assignee(role).equals(row.path("userId").asText()))throw unconfirmed();return revision(row);
    }
    public String publish(UUID run,UUID operation,String id,String artifact,String exactHash){
        if(!Workflow.hash(artifact).equals(exactHash))throw ApiError.invalid("bpmn-artifact-hash");
        comment(run,operation,id,"Принятый результат · SHA-256 "+exactHash,artifact);
        client.kaneoWrite("status",id,mapper.createObjectNode().put("status",config.doneStatus()),token);
        JsonNode row=owned(run,id);
        if(!config.doneStatus().equals(row.path("status").asText()))throw ApiError.unavailable("bpmn-kaneo-status-readback");
        return revision(row);
    }
    public String rework(UUID run,UUID operation,String id,String feedback,String exactRevision){
        if(feedback.isBlank()||feedback.length()>8000)throw ApiError.invalid("bpmn-rework-feedback");
        comment(run,operation,id,"Доработка редакции "+exactRevision,feedback);
        client.kaneoWrite("status",id,mapper.createObjectNode().put("status",config.reworkStatus()),token);
        JsonNode row=owned(run,id);
        if(!config.reworkStatus().equals(row.path("status").asText()))throw ApiError.unavailable("bpmn-kaneo-status-readback");
        return revision(row);
    }
}
