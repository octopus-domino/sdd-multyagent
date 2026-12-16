package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.Workflow;
import org.springframework.jdbc.core.JdbcTemplate;

/** Team scope is established by RunStore. No mutable "approved" field from an editor is trusted. */
record ProductGraphStore(JdbcTemplate db,ObjectMapper json,String scope,String team,UUID project) {
    record Pending(UUID id,String author,String base,JsonNode patch){}
    record Frame(String head,int version,List<ProductGraph.Change> history,Collection<ProductGraph.Node> nodes,
                 Map<String,Set<String>> stale,List<Pending> pending,UUID project){}
    private JsonNode parse(String text){return BpmnReviewFeedback.parse(json,text);}
    private ProductGraph replay(int at){
        var graph=new ProductGraph();
        db.query("""
            SELECT e.created_at AS instant,e.actor,r.instance_id::text AS source,r.artifact_type AS stage,
                   r.id::text AS ref,r.sha256 AS body,e.dependency_pins::text AS pins
            FROM orchestration.bpmn_project_snapshot s
            JOIN orchestration.bpmn_artifact_event e USING(scope,team_id,instance_id)
            JOIN orchestration.bpmn_artifact_revision r ON
            (r.scope,r.team_id,r.instance_id,r.id)=(e.scope,e.team_id,e.instance_id,e.revision_id)
            WHERE s.scope=? AND s.team_id=? AND s.project_id=? AND e.kind='artifact.accept'
            UNION ALL
            SELECT a.created_at,a.actor,'external','',p.proposal::text,p.body,'{}'
            FROM orchestration.bpmn_graph_event a JOIN orchestration.bpmn_graph_event p
            USING(scope,team_id,project_id,proposal)
            WHERE a.scope=? AND a.team_id=? AND a.project_id=? AND a.kind='APPROVE' AND p.kind='PROPOSE'
            ORDER BY instant,ref
            """,rs->{
                int v=graph.history.size()+1;
                String source=rs.getString("source"),stage=rs.getString("stage"),ref=rs.getString("ref");
                boolean external=source.equals("external");
                JsonNode doc=external?parse(rs.getString("body")):null;
                if(at<0||v<=at){
                    if(external)graph.external(doc);
                    else{
                        var resolver=new RevisionObjects(db,json,scope,team,UUID.fromString(source));
                        String pin=RevisionObjects.pin(UUID.fromString(ref),rs.getString("body"));
                        graph.artifact(source,stage,parse(resolver.resolve(pin,new HashMap<>())),ref,parse(rs.getString("pins")));
                    }
                }
                graph.history.add(new ProductGraph.Change(external?doc.path("ref").asText():source+"/"+stage,
                    rs.getTimestamp("instant").toInstant().toString(),rs.getString("actor"),ref,v));
            },scope,team,project,scope,team,project);
        if(at>graph.history.size()||at< -1)throw ProductGraph.invalid();
        return graph;
    }
    private List<Pending> pending(){
        return db.query("""
            SELECT p.proposal,p.actor,p.base,p.body FROM orchestration.bpmn_graph_event p
            WHERE scope=? AND team_id=? AND project_id=? AND kind='PROPOSE' AND NOT EXISTS
            (SELECT FROM orchestration.bpmn_graph_event a WHERE
             (p.scope,p.team_id,p.project_id,p.proposal)=(a.scope,a.team_id,a.project_id,a.proposal) AND a.kind<>'PROPOSE')
            ORDER BY p.created_at
            """,(rs,i)->new Pending(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),parse(rs.getString(4))),scope,team,project);
    }
    private String head(ProductGraph g,int v){
        return Workflow.hash(project+"|"+g.history.subList(0,v).stream().map(ProductGraph.Change::ref).toList());
    }
    Frame view(int at){return view(at,true);}
    Frame view(int at,boolean inbox){
        var g=replay(at);
        int v=at<0?g.history.size():at;
        return new Frame(head(g,v),v,g.history,g.nodes.values(),g.stale,inbox&&at<0?pending():List.of(),project);
    }
    void submit(Access.Identity actor,int version,JsonNode request){
        String kind=ProductGraph.field(request,"action",12);
        actor.require(kind.equals("PROPOSE")?"projects:manage":"approve:architect");
        var open=pending();
        var g=replay(-1);
        String base=head(g,g.history.size());
        UUID id;
        String body="";
        if(kind.equals("PROPOSE")){
            if(open.size()>=24)throw ApiError.invalid("graph-inbox-full");
            var patch=request.path("patch");
            if(!base.equals(patch.path("base").asText())||!project.toString().equals(patch.path("project").asText()))throw RunStore.conflict();
            ProductModel.validate(g,patch);
            if(Input.utf8Bytes(TeamObjectMemory.canonical(json.valueToTree(shared(g))))>2_000_000)
                throw ApiError.invalid("graph-share-capacity");
            body=TeamObjectMemory.canonical(patch);
            if(Input.utf8Bytes(body)>512000||open.stream().anyMatch(x->TeamObjectMemory.canonical(x.patch()).equals(TeamObjectMemory.canonical(patch))))
                throw ProductGraph.invalid();
            id=UUID.randomUUID();
        }else{
            if(!Set.of("APPROVE","REJECT").contains(kind))throw ProductGraph.invalid();
            var proposal=open.stream().filter(x->x.id().toString().equals(request.path("id").asText())).findFirst().orElseThrow(RunStore::conflict);
            if(actor.id().equals(proposal.author()))throw ApiError.invalid("graph-self-review");
            if(kind.equals("APPROVE")){
                if(!base.equals(proposal.base())){
                    // The reviewer must explicitly acknowledge the current graph and see its impact.
                    if(!base.equals(request.path("reviewedHead").asText())||!independent(g,proposal))
                        throw RunStore.conflict();
                }
                ProductModel.validate(g,proposal.patch());
                if(Input.utf8Bytes(TeamObjectMemory.canonical(json.valueToTree(shared(g))))>2_000_000)
                    throw ApiError.invalid("graph-share-capacity");
            }
            id=proposal.id();
        }
        db.update("""
            INSERT INTO orchestration.bpmn_graph_event(scope,team_id,project_id,project_version,proposal,kind,actor,base,body)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,scope,team,project,version,id,kind,actor.id(),base,body);
    }
    /** A single typed change can survive unrelated commits. Compare both closures and their content. */
    private boolean independent(ProductGraph current,Pending proposal){
        var patch=proposal.patch();
        if(patch.path("notes").size()!=1||!patch.path("paths").isEmpty()||!patch.at("/notes/0/kind").isTextual())
            return false;
        int at=patch.at("/notes/0/baseVersion").asInt(-1);
        if(at<0||at>=current.history.size()||!head(current,at).equals(proposal.base()))return false;
        var prior=replay(at);
        return footprint(prior,patch).equals(footprint(current,patch));
    }
    static Map<String,ProductGraph.Node> footprint(ProductGraph graph,JsonNode patch){
        String key="note:"+patch.at("/notes/0/id").asText();
        var affected=ProductGraph.impact(graph.nodes.values(),List.of(key));
        patch.at("/notes/0/links").forEach(e->affected.add(e.path("target").asText()));
        var queue=new ArrayDeque<>(affected);
        var result=new TreeMap<String,ProductGraph.Node>();
        while(!queue.isEmpty()){
            var k=queue.remove();
            var node=graph.nodes.get(k);
            if(node==null)continue;
            if(graph.stale.containsKey(k))throw RunStore.conflict();
            result.put(k,node);
            for(var edge:node.links())if(affected.add(edge.target()))queue.add(edge.target());
        }
        return result;
    }
    /** Validate the operator selection once, then replay that exact approved snapshot per task. */
    List<ObjectLedger.Entry> bind(String pin,boolean requireCurrent){
        int at=Integer.parseInt(pin.split(":",2)[0]);
        var graph=replay(at);
        if(!pin.equals(at+":"+head(graph,at))||requireCurrent&&graph.history.size()!=at)throw RunStore.conflict();
        var rows=shared(graph);
        if(Input.utf8Bytes(TeamObjectMemory.canonical(json.valueToTree(rows)))>2_000_000)
            throw ApiError.invalid("graph-share-capacity");
        return rows;
    }
    void capture(UUID run){
        if(!Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT FROM orchestration.bpmn_graph_event
            WHERE scope=? AND team_id=? AND project_id=? AND kind='APPROVE')
            """,Boolean.class,scope,team,project)))return;
        var g=replay(-1);
        String body=TeamObjectMemory.canonical(json.valueToTree(shared(g)));
        if(Input.utf8Bytes(body)>2_000_000)throw ApiError.invalid("graph-share-capacity");
        db.update("INSERT INTO orchestration.bpmn_graph_pin(scope,team_id,instance_id,body,sha256) VALUES(?,?,?,?,?)",
            scope,team,run,body,Workflow.hash(body));
    }
    static List<ObjectLedger.Entry> shared(ProductGraph g){
        var entries=new ArrayList<ObjectLedger.Entry>();
        for(var n:g.nodes.values())if(n.share()&&!g.stale.containsKey(n.key())){
            var links=n.links().stream().map(ProductGraph.Edge::target).filter(k->g.nodes.containsKey(k)&&
                g.nodes.get(k).share()&&!g.stale.containsKey(k)).toList();
            String text=("Model".equals(n.source())?n.title().replace('\n',' ').replace('\r',' '):n.title())+"\n"+n.body();
            entries.add(new ObjectLedger.Entry("product",n.version(),n.key(),"Model".equals(n.source())?n.kind():"REFERENCE",text,Workflow.hash(text),links));
        }
        return entries;
    }
    static List<ObjectLedger.Entry> pinned(JdbcTemplate db,ObjectMapper json,String scope,String team,UUID run){
        var rows=db.query("SELECT body,sha256 FROM orchestration.bpmn_graph_pin WHERE scope=? AND team_id=? AND instance_id=?",
            (rs,i)->{
                String body=rs.getString(1);
                if(!Workflow.hash(body).equals(rs.getString(2)))throw ProductGraph.invalid();
                try{return List.of(json.readValue(body,ObjectLedger.Entry[].class));}
                catch(Exception e){throw ProductGraph.invalid();}
            },scope,team,run);
        return rows.isEmpty()?List.of():rows.getFirst();
    }
}
