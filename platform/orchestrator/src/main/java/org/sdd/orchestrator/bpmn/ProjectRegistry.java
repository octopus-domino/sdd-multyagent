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
    private static ApiError invalid(){return ApiError.invalid("project-invalid");}
    Settings defaults(UUID publication){
        var c=product.defaults();
        return new Settings("Calculator",c.service(),c.query(),publication,c.kaneo(),c.github(),product.pins(),Map.of());
    }
    Settings newDefaults(UUID publication){
        var s=defaults(publication);
        return new Settings(s.name(),s.service(),s.query(),publication,s.kaneo(),s.github(),s.models(),s.focus(),PracticeCatalog.calculator());
    }
    private static Map<String,String> strings(JsonNode node,int max){
        if(!node.isObject()||node.size()>20)throw invalid();
        Map<String,String> result=new TreeMap<>();
        node.fields().forEachRemaining(e->{
            if(!e.getValue().isTextual()||e.getValue().textValue().length()>max)throw invalid();
            result.put(Input.identifier(e.getKey()),e.getValue().textValue().strip());
        });
        return result;
    }
    static void validateTarget(String repo,String service,String project,BpmnProductService.Config base){
        if(!service.matches("[a-z][a-z0-9-]{0,62}")||!repo.matches("[a-zA-Z0-9][a-zA-Z0-9-]*/[a-zA-Z0-9][a-zA-Z0-9._-]*")
            ||repo.contains("..")||repo.equalsIgnoreCase("octopus-domino/sdd-multyagent"))throw invalid();
        // Never allow a new project to send material to the public CALC repository.
        if(base.github().repository().equalsIgnoreCase(repo)&&
            (!base.projectId().equals(project)||!base.service().equals(service)))throw invalid();
    }
    Settings prepare(String team,UUID publication,JsonNode body){
        Input.only((com.fasterxml.jackson.databind.node.ObjectNode)body,"name","service","query","projectId","openStatus","reworkStatus","doneStatus",
            "assignees","repository","branch","reviewers","profiles","focus","purpose","technology","extras","checks","memory");
        Input.rejectKeyMaterial(body.toString());
        String name=Input.text(body,"name",120).strip(),service=Input.text(body,"service",63);
        String query=Input.text(body,"query",500).strip(),project=Input.id(body,"projectId");
        String repo=Input.text(body,"repository",201),branch=Input.text(body,"branch",81);
        validateTarget(repo,service,project,product.defaults());
        if(!branch.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,80}")||branch.contains(".."))throw invalid();
        var extras=new ArrayList<String>();
        if(body.has("extras")){
            if(!body.path("extras").isArray())throw invalid();
            for(var key:body.path("extras")){if(!key.isTextual())throw invalid();extras.add(key.asText());}
        }
        var practice=PracticeCatalog.extend(PracticeCatalog.bind(body.has("purpose")?Input.text(body,"purpose",1200):name,
            body.has("technology")?Input.text(body,"technology",600):"По допуску текущего стенда",extras),body.path("checks"));
        var people=strings(body.path("assignees"),128);
        var profiles=strings(body.path("profiles"),128);
        var focus=strings(body.path("focus"),600);
        var pins=product.pins();
        if(!people.keySet().equals(product.defaults().kaneo().assignees().keySet())||
           !profiles.keySet().equals(pins.keySet())||!pins.keySet().containsAll(focus.keySet()))throw invalid();
        var selected=new TreeMap<String,ModelPin>();
        profiles.forEach((role,profile)->selected.put(role,pins.values().stream()
            .filter(p->p.profile().equals(profile)).findFirst().orElseThrow(ProjectRegistry::invalid)));
        try{
            var board=new KaneoTaskExecutor.Config(team,project,Input.id(body,"openStatus"),Input.id(body,"reworkStatus"),
                Input.id(body,"doneStatus"),people);
            var reviewers=new TreeSet<>(Arrays.asList(Input.text(body,"reviewers",410).strip().split("[,\\s]+")));
            var git=product.resolveRepository(repo,branch,reviewers);
            Map<String,String> memory=body.has("memory")?strings(body.path("memory"),4096):Map.of();
            if(!memory.isEmpty())RunPassport.validate(memory);
            var settings=new Settings(name,service,query,publication,board,git,selected,focus,practice,memory);
            product.forProject(settings).verifyTarget();
            return settings;
        }catch(IllegalArgumentException ex){throw invalid();}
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
