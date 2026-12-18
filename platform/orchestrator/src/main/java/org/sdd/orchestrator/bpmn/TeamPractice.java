package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;

/** Immutable team revisions and explicit launch pins. No change to tool access or mandatory approval rules. */
public final class TeamPractice {
    public record Skill(String name,String role,String stage,String instruction,boolean enabled){}
    public record Document(String rules,Map<String,String> roles,Map<String,String> instructions,
                           List<String> disabled,List<Skill> skills,List<EngineeringDecisions.Row> decisions,String hitPolicy,Map<String,String> riskModels,Map<String,String> riskFloors,
                           Map<String,BenchmarkRouting.Trial> benchmarks){
        public Document(String rules,Map<String,String> roles,Map<String,String> instructions,List<String> disabled,
                        List<Skill> skills,List<EngineeringDecisions.Row> decisions,String hitPolicy,Map<String,String> riskModels,Map<String,String> riskFloors){
            this(rules,roles,instructions,disabled,skills,decisions,hitPolicy,riskModels,riskFloors,Map.of());
        }
        public Document(String rules,Map<String,String> roles,Map<String,String> instructions,List<String> disabled,List<Skill> skills,List<EngineeringDecisions.Row> decisions){
            this(rules,roles,instructions,disabled,skills,decisions,"FIRST",Map.of(),Map.of());
        }
        public Document(String rules,Map<String,String> roles,Map<String,String> instructions,List<String> disabled,List<Skill> skills){
            this(rules,roles,instructions,disabled,skills,List.of());
        }
        BpmnProductService.ModelPin model(EngineeringDecisions.Facts input,Map<String,BpmnProductService.ModelPin> pins){
            return model(input,pins,false);
        }
        BpmnProductService.ModelPin model(EngineeringDecisions.Facts input,Map<String,BpmnProductService.ModelPin> pins,boolean mcp){
            String key=input.stage()+"/"+input.risk();
            var trial=benchmarks.get(key);
            if(trial!=null){
                var winner=pins==null?null:trial.choose(pins,mcp);
                if(winner==null)throw ApiError.invalid("bpmn-benchmark-no-match");
                return pins.get(winner.source());
            }
            String source=riskModels.get(key);
            return source==null||pins==null?null:pins.get(source);
        }
        void verifyProfiles(ProjectRegistry.Settings settings,Map<String,String> memory){
            if(benchmarks.isEmpty())return;
            boolean mcp=memory.containsKey("mcpReads");
            if(settings==null||benchmarks.values().stream().anyMatch(t->t.choose(settings.models(),mcp)==null))
                throw ApiError.invalid("bpmn-benchmark-no-match");
        }
        public Document {
            benchmarks=benchmarks==null?Map.of():Map.copyOf(benchmarks);
            riskFloors=riskFloors==null?Map.of():Map.copyOf(riskFloors);
            riskModels=riskModels==null?Map.of():Map.copyOf(riskModels);
            hitPolicy=EngineeringDecisions.policy(hitPolicy==null?"FIRST":hitPolicy);
            if(!Collections.disjoint(benchmarks.keySet(),riskModels.keySet()))throw invalid();
            roles=Map.copyOf(roles);instructions=Map.copyOf(instructions);
            decisions=decisions==null?List.of():List.copyOf(decisions);disabled=List.copyOf(disabled);skills=List.copyOf(skills);
        }
    }
    public record Revision(int version,String actor,String createdAt,Document document){
        // Keep the title, version and decision boundaries in trusted instructions.
        String standard(String key,String contract){
            if(!document.roles().containsKey(key))return contract;
            int boundary=contract.indexOf("## Границы решений и эскалация");
            String[] sections=contract.split("\n\n",3);
            if(boundary<0||sections.length!=3)return contract;
            return sections[0]+"\n\n"+sections[1]+"\n\n"+contract.substring(boundary);
        }
        // Changes are data. Never concatenate operator text into system instructions.
        void add(ObjectMapper mapper,ObjectNode data,String role,String stage,List<String> keys){
            if(version==0)return;
            var guidance=mapper.createObjectNode();
            if(!document.rules().isBlank())guidance.put("rules",document.rules());
            if(document.roles().containsKey(role))guidance.put("passport",document.roles().get(role));
            if(keys.contains("frontend")&&document.roles().containsKey("frontend"))
                guidance.put("frontend",document.roles().get("frontend"));
            for(String key:keys)if(document.instructions().containsKey(key))
                guidance.withObject("/skills").put(key,document.instructions().get(key));
            for(var skill:document.skills()){
                if(!skill.enabled()||!skill.stage().isEmpty()&&!stage.equals(skill.stage()))continue;
                if(!skill.role().equals(role)&&!(skill.role().equals("frontend")&&keys.contains("frontend")))continue;
                guidance.withArray("additional").addObject().put("name",skill.name()).put("instruction",skill.instruction());
            }
            DeliveryPlan.validatePacket(guidance,role,stage);
            if(!guidance.isEmpty())data.set("teamPractice",guidance);
        }
        // Project the pinned team revision into the read-only run snapshot. No duplicate mutable copies.
        List<ObjectLedger.Entry> passports(PracticeCatalog.Project project){
            return project.roles().keySet().stream().sorted()
                .filter(key->!key.equals("frontend")||project.extras().contains(key)&&!document.disabled().contains(key))
                .map(key->{
                    var passport=org.sdd.orchestrator.RoleRegistry.passports().get(key);
                    String text=standard(key,passport.contract());
                    if(document.roles().containsKey(key))text+="\n\nТребования команды к роли\n"+document.roles().get(key);
                    return new ObjectLedger.Entry("passports",version,"ROLE:"+key,"PASSPORT",text,Workflow.hash(text),List.of());
                }).toList();
        }
        List<ObjectLedger.Entry> skills(PracticeCatalog.Project project){
            var result=new ArrayList<ObjectLedger.Entry>();
            project.skills().forEach((id,skill)->{
                if(document.disabled().contains(id))return;
                String body=document.instructions().getOrDefault(id,skill.instruction());
                result.add(new ObjectLedger.Entry("skills",version,"SKILL:"+id,"SKILL",body,Workflow.hash(body),List.of("ROLE:"+skill.role())));
            });
            int index=0;
            for(var skill:document.skills())if(skill.enabled()&&project.roles().containsKey(skill.role())&&!document.disabled().contains(skill.role())){
                String body=skill.name()+" ["+skill.stage()+"] "+skill.instruction();
                result.add(new ObjectLedger.Entry("skills",version,"TEAM_SKILL:"+index++,"SKILL",body,Workflow.hash(body),List.of("ROLE:"+skill.role())));
            }
            return result;
        }
        String fingerprint(String base){return version==0?base:Workflow.hash(base+"|team-practice:"+version);}
    }
    static final Revision BASE=new Revision(0,"","",new Document("",Map.of(),Map.of(),List.of(),List.of()));
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String scope,team;
    TeamPractice(JdbcTemplate db,ObjectMapper json,String scope,String team){
        this.db=db;this.json=json;this.scope=scope;this.team=team;
    }
    private static ApiError invalid(){return ApiError.invalid("bpmn-practice-invalid");}
    private static String text(JsonNode n,int max,boolean empty){
        if(!n.isTextual()||n.textValue().length()>max||!empty&&n.textValue().isBlank())throw invalid();
        return n.textValue().strip();
    }
    private static Map<String,String> texts(JsonNode obj,Set<String> allowed,int limit){
        if(!obj.isObject())throw invalid();
        var out=new TreeMap<String,String>();
        obj.fields().forEachRemaining(e->{
            if(!allowed.contains(e.getKey()))throw invalid();
            out.put(e.getKey(),text(e.getValue(),limit,false));
        });
        return out;
    }
    static Document parse(JsonNode node){
        if(!(node instanceof ObjectNode o)||Input.utf8Bytes(o.toString())>150000)throw invalid();
        Input.only(o,"rules","roles","instructions","disabled","skills","decisions","hitPolicy","riskModels","riskFloors","benchmarks");
        Map<String,String> models=new TreeMap<>();
        if(o.has("riskModels")){
            if(!o.path("riskModels").isObject())throw invalid();
            o.path("riskModels").fields().forEachRemaining(e->{
                String[] parts=e.getKey().split("/",-1);
                if(parts.length!=2||!BpmnProductOperations.artifactTypes().contains(parts[0])||
                    !Set.of("STANDARD","MEDIUM","HIGH").contains(parts[1])||
                    !e.getValue().isTextual()||!BpmnCollectiveReview.AGENTS.contains(e.getValue().asText()))throw invalid();
                models.put(e.getKey(),e.getValue().asText());
            });
        }
        String policy=EngineeringDecisions.policy(o.has("hitPolicy")?Input.text(o,"hitPolicy",16):"FIRST");
        Input.rejectKeyMaterial(o.toString());
        var roles=texts(o.path("roles"),PracticeCatalog.ROLES.keySet(),6000);
        var instructions=texts(o.path("instructions"),PracticeCatalog.SKILLS.keySet(),2000);
        var disabled=new TreeSet<String>();
        if(!o.path("disabled").isArray()||!o.path("skills").isArray()||o.path("skills").size()>64)throw invalid();
        for(var id:o.path("disabled")){
            var skill=PracticeCatalog.SKILLS.get(id.asText());
            if(skill==null||!skill.optional()||!disabled.add(id.asText()))throw invalid();
        }
        var skills=new ArrayList<Skill>();
        var seen=new HashSet<String>();
        for(var item:o.path("skills")){
            if(!(item instanceof ObjectNode entry)||!item.path("enabled").isBoolean())throw invalid();
            Input.only(entry,"name","role","stage","instruction","enabled");
            String name=text(item.path("name"),100,false),stage=text(item.path("stage"),80,true);
            String role=text(item.path("role"),50,false);
            if(!PracticeCatalog.ROLES.containsKey(role)||!stage.isEmpty()&&!BpmnProductOperations.artifactTypes().contains(stage)
                ||!seen.add(role+"|"+stage+"|"+name.toLowerCase(Locale.ROOT)))throw invalid();
            skills.add(new Skill(name,role,stage,text(item.path("instruction"),2000,false),item.path("enabled").asBoolean()));
        }
        return new Document(text(o.path("rules"),2000,true),roles,instructions,List.copyOf(disabled),skills,EngineeringDecisions.parse(o.path("decisions"),policy),policy,models,EngineeringDecisions.floors(o.path("riskFloors")),BenchmarkRouting.parse(o.path("benchmarks")));
    }
    int latest(){
        return db.queryForObject("SELECT COALESCE(max(version),0) FROM orchestration.bpmn_team_practice WHERE scope=? AND team_id=?",Integer.class,scope,team);
    }
    int pinned(UUID run){
        var rows=db.query("SELECT version FROM orchestration.bpmn_practice_binding WHERE scope=? AND team_id=? AND instance_id=? ORDER BY sequence DESC LIMIT 1",
            (rs,n)->rs.getInt(1),scope,team,run);
        return rows.isEmpty()?0:rows.getFirst();
    }
    record Binding(int version,Map<String,Integer> drafts){
        Binding{
            drafts=Map.copyOf(drafts);
            if(version<0||drafts.values().stream().anyMatch(v->v<0||v>=version))throw invalid();
        }
        int effective(String task){return task==null?version:drafts.getOrDefault(task,version);}
        Binding advance(int target,Collection<String> active){
            if(target<=version)throw invalid();
            Map<String,Integer> keep=new TreeMap<>();
            for(String task:active)keep.put(task,effective(task));
            return new Binding(target,keep);
        }
    }
    Binding binding(UUID run){
        var rows=db.query("""
            SELECT version,coalesce(to_jsonb(b)->'draft_versions','{}'::jsonb)::text
            FROM orchestration.bpmn_practice_binding b WHERE scope=? AND team_id=? AND instance_id=?
            ORDER BY sequence DESC LIMIT 1
            """,(rs,n)->{
                var pins=BpmnReviewFeedback.parse(json,rs.getString(2));
                if(!pins.isObject())throw invalid();
                Map<String,Integer> data=new TreeMap<>();
                pins.fields().forEachRemaining(e->{
                    if(!e.getValue().isInt())throw invalid();
                    data.put(e.getKey(),e.getValue().intValue());
                });
                return new Binding(rs.getInt(1),data);
            },scope,team,run);
        return rows.isEmpty()?new Binding(0,Map.of()):rows.getFirst();
    }
    private record DraftState(String task,String hash){}
    // Only digests leave PostgreSQL. Retain the source text (including whitespace) of both slots.
    private List<DraftState> snapshot(UUID run){return snapshot(run,true);}
    // Clearing a budget pause appends an attempt-log event in PostgreSQL.
    // The pinned inputs, claim counter and both draft slots must remain byte-stable.
    Map<String,String> memoryCheckpoint(UUID run){
        var result=new TreeMap<String,String>();
        for(var row:snapshot(run,false))result.put(row.task(),row.hash());
        return Map.copyOf(result);
    }
    private List<DraftState> snapshot(UUID run,boolean includeEvents){
        return db.query("""
            SELECT task_id,encode(sha256(convert_to(jsonb_build_array(input_sha256,state,attempt_count,
                   assembly,assembly_body,parked_assembly,recovery_checkpoint,CASE WHEN ? THEN attempt_log END)::text,'UTF8')),'hex')
            FROM orchestration.bpmn_work_order
            WHERE scope=? AND team_id=? AND instance_id=? AND state NOT IN ('COMPLETE','CANCELLED')
              AND (assembly IS NOT NULL OR assembly_body IS NOT NULL OR parked_assembly IS NOT NULL
                   OR recovery_checkpoint IS NOT NULL)
            ORDER BY task_id FOR UPDATE
            """,(rs,n)->new DraftState(rs.getString(1),rs.getString(2)),includeEvents,scope,team,run);
    }
    void advance(UUID run,int expected,int target,String actor,boolean preserve){
        var current=binding(run);
        if(current.version()!=expected||target<=expected)throw new ApiError(HttpStatus.CONFLICT,"bpmn-practice-stale");
        var active=snapshot(run);
        if(active.isEmpty()){bind(run,target,actor);return;}
        if(!preserve)throw new ApiError(HttpStatus.CONFLICT,"bpmn-assembly-active");
        var next=current.advance(target,active.stream().map(DraftState::task).toList());
        for(int v:new HashSet<>(next.drafts().values()))get(v);
        int inserted=db.update("""
            INSERT INTO orchestration.bpmn_practice_binding(scope,team_id,instance_id,version,actor,draft_versions)
            VALUES(?,?,?,?,?,?::jsonb)
            """,scope,team,run,target,actor,json.valueToTree(next.drafts()).toString());
        if(inserted!=1||!next.equals(binding(run))||!active.equals(snapshot(run)))
            throw new ApiError(HttpStatus.CONFLICT,"bpmn-draft-binding-changed");
    }
    Revision get(int version){
        if(version==0)return BASE;
        var rows=db.query("SELECT actor,created_at,document FROM orchestration.bpmn_team_practice WHERE scope=? AND team_id=? AND version=?",
            (rs,n)->new Revision(version,rs.getString(1),rs.getString(2),parse(BpmnReviewFeedback.parse(json,rs.getString(3)))),scope,team,version);
        if(rows.isEmpty())throw invalid();
        return rows.getFirst();
    }
    Revision save(int expected,String actor,JsonNode input){
        var d=parse(input);
        DeliveryPlan.validate(d);
        if(expected!=latest()||db.update("INSERT INTO orchestration.bpmn_team_practice(scope,team_id,version,actor,document) VALUES(?,?,?,?,?::jsonb) ON CONFLICT DO NOTHING",
            scope,team,expected+1,actor,json.valueToTree(d).toString())!=1)throw new ApiError(HttpStatus.CONFLICT,"bpmn-practice-stale");
        return get(expected+1);
    }
    void bind(UUID run,int version,String actor){
        if(version==0)return;
        db.update("INSERT INTO orchestration.bpmn_practice_binding(scope,team_id,instance_id,version,actor) VALUES(?,?,?,?,?)",scope,team,run,version,actor);
    }
}
