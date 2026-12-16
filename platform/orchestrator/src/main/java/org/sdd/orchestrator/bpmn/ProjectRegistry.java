package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProductService.ModelPin;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** All storage calls run inside the runtime's team-scoped transaction. No credential fields. */
public final class ProjectRegistry {
    public record Settings(String name,String service,String query,UUID publicationId,
                           KaneoTaskExecutor.Config kaneo,BpmnGitHubExecutor.Config github,
                           Map<String,ModelPin> models,Map<String,String> focus,PracticeCatalog.Project practice,Map<String,String> memory) {
        public Settings(String name,String service,String query,UUID publicationId,KaneoTaskExecutor.Config kaneo,
                        BpmnGitHubExecutor.Config github,Map<String,ModelPin> models,Map<String,String> focus,PracticeCatalog.Project practice){
            this(name,service,query,publicationId,kaneo,github,models,focus,practice,Map.of());
        }
        public Settings(String name,String service,String query,UUID publicationId,KaneoTaskExecutor.Config kaneo,
                        BpmnGitHubExecutor.Config github,Map<String,ModelPin> models,Map<String,String> focus){
            this(name,service,query,publicationId,kaneo,github,models,focus,null);
        }
        Settings effective(){
            var active=practice!=null?PracticeCatalog.current(practice):
                "calculator".equals(service)?PracticeCatalog.calculator():PracticeCatalog.bind(name,"По паспорту проекта",List.of());
            return new Settings(name,service,query,publicationId,kaneo,github,models,focus,active,memory);
        }
        public Settings {
            models=Map.copyOf(models);
            memory=memory==null?Map.of():Map.copyOf(memory);
            focus=Map.copyOf(focus);
        }
    }
    public record Revision(UUID id,int version,String author,String createdAt,Settings settings){}
    public record Snapshot(UUID projectId,int version,Settings settings,String platformCommit,String profile,
                           String compiledSha256,String sandboxImageId,String policySha256,int maxOutputTokens,
                           Map<String,String> reviewers,Map<String,RunPassport.Contract> contracts){}
    public record Receipt(String sha256,Snapshot snapshot){}
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final BpmnProductService product;
    ProjectRegistry(JdbcTemplate db,ObjectMapper json,BpmnProductService product){
        this.db=db;this.json=json;this.product=product;
    }
    static ApiError stale(){return new ApiError(HttpStatus.CONFLICT,"project-version-conflict");}
    // Field and reason are contract identifiers. Never echo a submitted value or an exception.
    private static ApiError issue(String field,String reason){
        return ApiError.invalid("passport-"+field+"-"+reason);
    }
    private static String text(JsonNode body,String field,int limit){
        JsonNode value=body.path(field);
        if(!value.isTextual()||value.asText().isBlank())throw issue(field,"required");
        if(value.asText().length()>limit)throw issue(field,"length");
        return value.asText();
    }
    private static String identifier(JsonNode body,String field){
        String value=text(body,field,128);
        try{return Input.identifier(value);}catch(ApiError ex){throw issue(field,"identifier");}
    }
    Settings defaults(UUID publication){
        var c=product.defaults();
        return new Settings("Calculator",c.service(),c.query(),publication,c.kaneo(),c.github(),product.pins(),Map.of());
    }
    Settings newDefaults(UUID publication){
        var s=defaults(publication);
        return new Settings(s.name(),s.service(),s.query(),publication,s.kaneo(),s.github(),s.models(),s.focus(),PracticeCatalog.calculator());
    }
    private static Map<String,String> strings(JsonNode body,String field,int max,Set<String> allowed){
        var node=body.path(field);
        if(!node.isObject()||node.size()>20)throw issue(field,"structure");
        Map<String,String> result=new TreeMap<>();
        node.fields().forEachRemaining(e->{
            String key=e.getKey();
            if(!allowed.contains(key))throw issue(field,"unknown");
            if(!e.getValue().isTextual())throw issue(field,"type-"+key);
            if(e.getValue().textValue().length()>max)throw issue(field,"length-"+key);
            result.put(Input.identifier(key),e.getValue().textValue().strip());
        });
        return result;
    }
    static void validateTarget(String repo,String service,String project,BpmnProductService.Config base){
        if(!service.matches("[a-z][a-z0-9-]{0,62}"))throw issue("service","format");
        if(!repo.matches("[a-zA-Z0-9][a-zA-Z0-9-]{0,99}/[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}")||repo.contains(".."))
            throw issue("repository","format");
        if(repo.equalsIgnoreCase("octopus-domino/sdd-multyagent"))throw issue("repository","platform");
        if(base.github().repository().equalsIgnoreCase(repo)){
            if(!base.projectId().equals(project))throw issue("projectId","bound");
            if(!base.service().equals(service))throw issue("service","bound");
        }
    }
    private static Map<String,String> memory(JsonNode body){
        if(!body.has("memory"))return Map.of();
        var values=strings(body,"memory",4096,SharedStoryContext.Policy.KEYS);
        if(values.isEmpty())return values;
        try{
            if("LEGACY".equals(SharedStoryContext.Policy.read(values).mode()))throw issue("contextMode","inactive");
        }catch(IllegalArgumentException ex){
            String key=ex.getMessage();
            if(key!=null&&SharedStoryContext.Policy.KEYS.contains(key))throw issue(key,"policy");
            throw issue("memory","structure");
        }
        return values;
    }
    Settings prepare(String team,UUID publication,JsonNode body){
        Input.only((com.fasterxml.jackson.databind.node.ObjectNode)body,"name","service","query","projectId","openStatus","reworkStatus","doneStatus",
            "assignees","repository","branch","reviewers","profiles","focus","purpose","technology","extras","checks","memory");
        Input.rejectKeyMaterial(body.toString());
        String name=text(body,"name",120).strip(),service=text(body,"service",63);
        String query=text(body,"query",500).strip(),project=identifier(body,"projectId");
        String repo=text(body,"repository",201),branch=text(body,"branch",81);
        validateTarget(repo,service,project,product.defaults());
        if(!branch.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,80}")||branch.contains(".."))throw issue("branch","format");
        var extras=new ArrayList<String>();
        if(body.has("extras")){
            if(!body.path("extras").isArray())throw issue("extras","structure");
            for(var key:body.path("extras")){if(!key.isTextual())throw issue("extras","structure");extras.add(key.asText());}
        }
        var practice=PracticeCatalog.extend(PracticeCatalog.bind(body.has("purpose")?text(body,"purpose",1200):name,
            body.has("technology")?text(body,"technology",600):"По допуску текущего стенда",extras),body.path("checks"));
        var roles=product.defaults().kaneo().assignees().keySet();
        var people=strings(body,"assignees",128,roles);
        for(String role:roles){
            if(!people.containsKey(role))throw issue("assignees","missing-"+role);
            try{Input.identifier(people.get(role));}catch(ApiError ex){throw issue("assignees","identifier-"+role);}
        }
        var pins=product.pins();
        var profiles=strings(body,"profiles",128,pins.keySet());
        var focus=strings(body,"focus",600,pins.keySet());
        var selected=new TreeMap<String,ModelPin>();
        for(String role:pins.keySet()){
            if(!profiles.containsKey(role))throw issue("profiles","missing-"+role);
            selected.put(role,pins.values().stream().filter(pin->pin.profile().equals(profiles.get(role)))
                .findFirst().orElseThrow(()->issue("profiles","unavailable-"+role)));
        }
        String open=identifier(body,"openStatus"),rework=identifier(body,"reworkStatus"),done=identifier(body,"doneStatus");
        if(done.equals(open))throw issue("doneStatus","open");
        if(done.equals(rework))throw issue("doneStatus","rework");
        var board=new KaneoTaskExecutor.Config(team,project,open,rework,done,people);
        var reviewers=new TreeSet<>(Arrays.asList(text(body,"reviewers",410).strip().split("[,\\s]+")));
        if(reviewers.isEmpty()||reviewers.size()>10||reviewers.stream().anyMatch(x->!x.matches("[A-Za-z0-9-]{1,39}")))
            throw issue("reviewers","format");
        var memory=memory(body);
        BpmnGitHubExecutor.Config git;
        try{git=product.resolveRepository(repo,branch,reviewers);}
        catch(IllegalArgumentException ex){throw ApiError.invalid("passport-github-config");}
        var settings=new Settings(name,service,query,publication,board,git,selected,focus,practice,memory);
        try{product.forProject(settings).verifyTarget();}
        catch(IllegalArgumentException ex){throw ApiError.invalid("passport-runtime-config");}
        return settings;
    }
    private String encode(Object obj){
        try{return json.writeValueAsString(obj);}catch(Exception ex){throw new IllegalStateException("Project serialization",ex);}
    }
    private <T> T decode(String body,Class<T> type){
        try{return json.readValue(body,type);}catch(Exception ex){throw new IllegalStateException("Invalid stored project",ex);}
    }
    private Revision revision(java.sql.ResultSet rs,int n)throws java.sql.SQLException{
        return new Revision(rs.getObject("id",UUID.class),rs.getInt("version"),rs.getString("author"),
            rs.getString("created_at"),decode(rs.getString("document"),Settings.class));
    }
    List<Revision> list(UUID id){
        String sql=id==null
            ?"SELECT DISTINCT ON (id) * FROM orchestration.bpmn_project_revision WHERE scope=? AND team_id=? ORDER BY id,version DESC"
            :"SELECT * FROM orchestration.bpmn_project_revision WHERE scope=? AND team_id=? AND id=? ORDER BY version DESC";
        return id==null?db.query(sql,this::revision,product.scope(),product.team()):
            db.query(sql,this::revision,product.scope(),product.team(),id);
    }
    Revision current(UUID id,int version){
        var rows=db.query("SELECT * FROM orchestration.bpmn_project_revision WHERE scope=? AND team_id=? AND id=? ORDER BY version DESC LIMIT 1",
            this::revision,product.scope(),product.team(),id);
        if(rows.isEmpty()||rows.getFirst().version()!=version)throw stale();
        return rows.getFirst();
    }
    Revision save(UUID id,int expected,String author,Settings settings){
        if(expected>0)current(id,expected);
        if(db.update("""
            INSERT INTO orchestration.bpmn_project_revision(scope,team_id,id,version,publication_id,document,author)
            VALUES(?,?,?,?,?,?::jsonb,?) ON CONFLICT DO NOTHING
            """,product.scope(),product.team(),id,expected+1,settings.publicationId(),encode(settings),author)!=1)throw stale();
        return current(id,expected+1);
    }
    void capture(UUID run,Revision revision,BpmnProcessRuntime.Publication pub,String commit){
        var root=product.defaults();
        var snapshot=new Snapshot(revision.id(),revision.version(),revision.settings().effective(),commit,product.profile(),
            pub.compiledSha256(),root.sandboxImageId(),root.admissionPolicySha256(),product.maxTokens(),root.humans(),product.contracts(revision.settings()));
        String text=encode(snapshot);
        db.update("""
            INSERT INTO orchestration.bpmn_project_snapshot(scope,team_id,instance_id,project_id,version,document,sha256)
            VALUES(?,?,?,?,?,?,?)
            """,product.scope(),product.team(),run,revision.id(),revision.id()==null?null:revision.version(),text,Workflow.hash(text));
        if(revision.id()!=null)new ProductGraphStore(db,json,product.scope(),product.team(),revision.id()).capture(run);
    }
    Receipt receipt(String scope,String team,UUID run){
        var rows=db.query("SELECT document,sha256 FROM orchestration.bpmn_project_snapshot WHERE scope=? AND team_id=? AND instance_id=?",
            (rs,n)->{
                String doc=rs.getString(1),hash=rs.getString(2);
                if(!Workflow.hash(doc).equals(hash))throw new IllegalStateException("Project snapshot checksum mismatch");
                return new Receipt(hash,decode(doc,Snapshot.class));
            },scope,team,run);
        return rows.isEmpty()?null:rows.getFirst();
    }
}
