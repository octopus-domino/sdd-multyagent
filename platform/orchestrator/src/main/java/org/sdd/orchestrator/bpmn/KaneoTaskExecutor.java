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
        verifyBoard(team);
    }
    void verifyBoard(String team){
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
        checkColumn(columns,"openStatus",config.openStatus(),false);
        checkColumn(columns,"reworkStatus",config.reworkStatus(),false);
        checkColumn(columns,"doneStatus",config.doneStatus(),true);
    }
    static void checkColumn(Map<String,Boolean> columns,String field,String slug,boolean terminal){
        if(!columns.containsKey(slug))throw ApiError.invalid("passport-"+field+"-absent");
        if(columns.get(slug)!=terminal)throw ApiError.invalid("passport-"+field+(terminal?"-final":"-active"));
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
    /** Lost create response: search for positive evidence only. Absence never permits a duplicate POST. */
    private String findCreated(String marker,String title){
        Set<String> matches=new HashSet<>();
        int pages=1;
        for(int page=1;page<=pages;page++){
            var response=client.kaneoBoard(config.projectId(),page,token);
            var project=response.path("data");var pagination=response.path("pagination");
            int total=pagination.path("totalPages").asInt(-1);
            if(!config.projectId().equals(project.path("id").asText())||!config.teamId().equals(project.path("workspaceId").asText())
                ||pagination.path("page").asInt(-1)!=page||total<page||total>100||(page>1&&total!=pages)
                ||!project.path("columns").isArray())throw unconfirmed();
            pages=total;
            var buckets=new ArrayList<JsonNode>();buckets.add(project.path("plannedTasks"));
            for(var column:project.path("columns"))buckets.add(column.path("tasks"));
            for(var rows:buckets){
                if(!rows.isArray())throw unconfirmed();
                for(var row:rows)if(title.equals(row.path("title").asText())){
                    String id=Input.id(row,"id");
                    if(task(id).path("description").asText().startsWith(marker))matches.add(id);
                }
            }
        }
        if(matches.size()!=1)throw unconfirmed();
        return matches.iterator().next();
    }
    private boolean linked(String story,String id){
        var rows=client.kaneoRelated("task-relation",id,token);
        if(!rows.isArray()||rows.size()>1000)throw unconfirmed();
        int count=0;
        for(var link:rows)if(id.equals(link.path("targetTaskId").asText())&&"subtask".equals(link.path("relationType").asText())){
            if(!story.equals(link.path("sourceTaskId").asText())||++count>1)throw unconfirmed();
        }
        return count==1;
    }
    private TaskRef createOne(UUID run,UUID operation,String story,String title,String description,String role,String type,
                              EffectJournal log,boolean resume){
        String user=assignee(role);
        if(title.isBlank()||title.length()>300||description.length()>8000||!BpmnProductOperations.artifactType(type))throw ApiError.invalid("bpmn-kaneo-task-contract");
        Input.rejectKeyMaterial(title);Input.rejectKeyMaterial(description);
        String exact=tag(run,operation,type)+"\nSDD-ROLE:"+role+"\nИстория Kaneo: "+story+"\n\n"+description;
        String id=log.last(operation,"CREATED");
        boolean attempted=log.seen(operation,"CREATE_SENT");
        if(attempted){
            if(!resume)throw unconfirmed();
            if(id.isEmpty()){
                id=findCreated(tag(run,operation,type)+"\n",title);
                log.append(operation,"CREATED",id);
            }
        }else{
            var body=mapper.createObjectNode().put("title",title).put("description",exact).put("priority","no-priority").put("status",config.openStatus()).put("userId",user);
            log.append(operation,"CREATE_SENT",type);
            id=Input.identifier(client.kaneoWrite("create",config.projectId(),body,token).path("id").asText());
            log.append(operation,"CREATED",id);
        }
        JsonNode confirmed=owned(run,id);
        if(id.equals(story)||!exact.equals(confirmed.path("description").asText())||!title.equals(confirmed.path("title").asText())||
                !user.equals(confirmed.path("userId").asText())||!config.openStatus().equals(confirmed.path("status").asText()))
            throw ApiError.unavailable("bpmn-kaneo-create-readback");
        if(!attempted||!linked(story,id)){
            if(log.seen(operation,"LINK_SENT")||log.seen(operation,"LINKED"))throw ApiError.unavailable("bpmn-kaneo-link-unknown");
            log.append(operation,"LINK_SENT",id);
            client.kaneoWrite("relation",story,mapper.createObjectNode().put("sourceTaskId",story).put("targetTaskId",id).put("relationType","subtask"),token);
            if(!linked(story,id))throw ApiError.unavailable("bpmn-kaneo-relation-readback");
        }
        if(!log.seen(operation,"LINKED"))log.append(operation,"LINKED",id);
        return new TaskRef(id,role,type,revision(confirmed));
    }
    TaskRef create(UUID run,UUID operation,String team,String story,String title,String description,String role,String type,EffectJournal log,boolean resume){
        if(resume&&!log.seen(operation,"START"))throw unconfirmed();
        if(!resume)log.append(operation,"START",type);
        verifyProject(team,story);return createOne(run,operation,story,title,description,role,type,log,resume);
    }
    public TaskRef create(UUID run,UUID operation,String team,String story,String title,String description,String role,String type){
        return create(run,operation,team,story,title,description,role,type,EffectJournal.NONE,false);
    }
    public TaskRef reconcileCreate(UUID run,UUID operation,String team,String story,String title,String description,String role,String type){
        verifyProject(team,story);return readCreated(run,operation,story,title,description,role,type);
    }
    /** A single approved decomposition may contain several tasks per role. One deliverable type per task in this pilot. */
    public Map<String,TaskRef> createMany(UUID run,UUID operation,String team,String story,JsonNode plan){
        return createMany(run,operation,team,story,plan,false,EffectJournal.NONE,false);
    }
    public Map<String,TaskRef> reconcileMany(UUID run,UUID operation,String team,String story,JsonNode plan){
        return createMany(run,operation,team,story,plan,true,EffectJournal.NONE,false);
    }
    Map<String,TaskRef> createMany(UUID run,UUID operation,String team,String story,JsonNode plan,boolean reconcile,EffectJournal log,boolean resume){
        if(resume&&!log.seen(operation,"START"))throw unconfirmed();
        if(!reconcile&&!resume)log.append(operation,"START","implementation-plan");
        verifyProject(team,story);
        var items=PlanTasks.read(plan);
        for(var item:items){
            assignee(item.role());Input.rejectKeyMaterial(item.title());Input.rejectKeyMaterial(item.statement());
        }
        // Old batches used type as the operation suffix. Retain the suffix for unique types so an
        // in-flight batch can still be reconciled, but always return a map keyed by the plan ID.
        var counts=items.stream().collect(java.util.stream.Collectors.groupingBy(PlanTasks.Item::type,java.util.stream.Collectors.counting()));
        Map<String,TaskRef> tasks=new TreeMap<>();
        for(var item:items){
            UUID sub=PlanTasks.operation(operation,counts.get(item.type())==1?item.type():item.id());
            tasks.put(item.id(),reconcile?readCreated(run,sub,story,item.title(),item.statement(),item.role(),item.type())
                :createOne(run,sub,story,item.title(),item.statement(),item.role(),item.type(),log,resume));
        }
        return Collections.unmodifiableMap(tasks);
    }

    void verifyStage(UUID run,PlanTasks.Stage stage){
        for(String id:stage.cards())verifyTask(run,id,stage.role(),stage.type());
    }

    String assignStage(UUID run,UUID operation,PlanTasks.Stage stage,String role,boolean reconcile){
        if(!role.equals(stage.role()))throw ApiError.invalid("bpmn-kaneo-task-binding");
        for(String id:stage.cards())verifyType(run,id,stage.type());
        var revisions=new ArrayList<String>();
        for(String id:stage.cards())
            revisions.add(reconcile?reconcileAssign(run,id,role):assign(run,id,role));
        return stage.revision(operation,revisions);
    }

    String updateStage(UUID run,UUID operation,PlanTasks.Stage stage,String content,String hash,boolean rework,boolean reconcile){
        verifyStage(run,stage);
        var revisions=new ArrayList<String>();
        for(String id:stage.cards()){
            UUID sub=stage.effect(operation,id);
            if(rework)revisions.add(reconcile?reconcileRework(run,sub,id,content,hash):rework(run,sub,id,content,hash));
            else revisions.add(reconcile?reconcilePublish(run,sub,id,content,hash):publish(run,sub,id,content,hash));
        }
        return stage.revision(operation,revisions);
    }
    public String assign(UUID run,String id,String role){
        var original=owned(run,id);String user=assignee(role);
        if(user.equals(original.path("userId").asText()))return revision(original);
        client.kaneoWrite("assignee",id,mapper.createObjectNode().put("userId",user),token);
        var confirmed=owned(run,id);
        if(!user.equals(confirmed.path("userId").asText()))throw ApiError.unavailable("bpmn-kaneo-assign-readback");
        return revision(confirmed);
    }
    /** Short comments keep the original wire format. Long ones use deterministic numbered parts. */
    static List<String> comments(UUID run,UUID operation,String heading,String content){
        Input.rejectKeyMaterial(content);
        if(content.length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)throw ApiError.invalid("bpmn-kaneo-comment-limit");
        String prefix=marker(run)+"\nSDD-OP:"+operation+"\n"+heading+"\nEncoding: SDD-escaped-v1\n";
        String escaped=content.replace("\\","\\\\").replace("@","\\u0040");
        if(prefix.length()+1+escaped.length()<=10000)return List.of(prefix+"\n"+escaped);
        List<String> chunks=new ArrayList<>();
        for(int start=0;start<escaped.length();){
            int end=Math.min(start+9000,escaped.length());
            if(Character.isHighSurrogate(escaped.charAt(end-1)))end--;
            chunks.add(escaped.substring(start,end));
            start=end;
        }
        List<String> result=new ArrayList<>();
        String hash=Workflow.hash(content);
        for(int i=0;i<chunks.size();i++){
            String part=prefix+"SDD-PART:"+(i+1)+"/"+chunks.size()+" SHA-256 "+hash+"\n\n"+chunks.get(i);
            if(part.length()>10000)throw ApiError.invalid("bpmn-kaneo-comment-limit");
            result.add(part);
        }
        return List.copyOf(result);
    }
    private void comment(UUID run,UUID operation,String id,String heading,String content){
        owned(run,id);
        var parts=comments(run,operation,heading,content);
        Map<String,String> created=new HashMap<>();
        var existing=client.kaneoRelated("comment",id,token);
        if(!existing.isArray()||existing.size()>1000)throw unconfirmed();
        String prefix=marker(run)+"\nSDD-OP:"+operation+"\n";
        for(var prior:existing){
            String text=prior.path("content").asText();
            if(!id.equals(prior.path("taskId").asText())||!text.startsWith(prefix))continue;
            if(!parts.contains(text)||created.put(text,Input.id(prior,"id"))!=null)throw unconfirmed();
        }
        for(String text:parts){
            if(created.containsKey(text))continue;
            JsonNode row=client.kaneoWrite("comment",id,mapper.createObjectNode().put("content",text),token);
            created.put(text,Input.identifier(row.path("id").asText()));
        }
        verifyComments(client.kaneoRelated("comment",id,token),id,parts,created);
    }
    static void verifyComments(JsonNode rows,String id,List<String> parts,Map<String,String> created){
        if(!rows.isArray()||rows.size()>1000)throw unconfirmed();
        for(String text:parts){
            int matched=0;
            for(var item:rows)if(id.equals(item.path("taskId").asText())&&text.equals(item.path("content").asText())){
                if(!created.isEmpty()&&!item.path("id").asText().equals(created.get(text)))throw unconfirmed();
                matched++;
            }
            if(matched!=1)throw unconfirmed();
        }
    }
    private String reconcileComment(UUID run,UUID operation,String id,String heading,String content,String status){
        JsonNode row=owned(run,id);
        if(!status.equals(row.path("status").asText()))throw unconfirmed();
        verifyComments(client.kaneoRelated("comment",id,token),id,comments(run,operation,heading,content),Map.of());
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
        var before=owned(run,id);
        if(config.doneStatus().equals(before.path("status").asText()))return revision(before);
        client.kaneoWrite("status",id,mapper.createObjectNode().put("status",config.doneStatus()),token);
        JsonNode row=owned(run,id);
        if(!config.doneStatus().equals(row.path("status").asText()))throw ApiError.unavailable("bpmn-kaneo-status-readback");
        return revision(row);
    }
    public String rework(UUID run,UUID operation,String id,String feedback,String exactRevision){
        if(feedback.isBlank()||feedback.length()>24000)throw ApiError.invalid("bpmn-rework-feedback");
        comment(run,operation,id,"Доработка редакции "+exactRevision,feedback);
        var before=owned(run,id);
        if(config.reworkStatus().equals(before.path("status").asText()))return revision(before);
        client.kaneoWrite("status",id,mapper.createObjectNode().put("status",config.reworkStatus()),token);
        JsonNode row=owned(run,id);
        if(!config.reworkStatus().equals(row.path("status").asText()))throw ApiError.unavailable("bpmn-kaneo-status-readback");
        return revision(row);
    }
}
