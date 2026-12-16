package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Replay only human-approved knowledge and accepted revisions. Edges point to prerequisites. */
final class ProductGraph {
    record Edge(String type,String target){}
    record Node(String key,String id,String title,String kind,String source,String body,List<Edge> links,
                String file,boolean share,String sha,int version){}
    record Change(String source,String at,String actor,String ref,int version){}
    static final Set<String> TYPES=Set.of("depends","implements","verifies","documents","uses","decides","supersedes");
    final Map<String,Node> nodes=new TreeMap<>();
    final Map<String,Set<String>> stale=new TreeMap<>();
    final List<Change> history=new ArrayList<>();
    private final Map<String,Set<String>> groups=new HashMap<>();
    private final Map<String,Map<String,String>> aliases=new HashMap<>();
    private int bytes;
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();
    private static String key(String group,String id){return Workflow.hash(group+"|"+id);}
    private static String relation(String stage){
        return switch(stage){
            case "implementation","code","development"->"implements";
            case "test-plan","contract-tests","autotests","automated-tests","tests"->"verifies";
            case "architecture","architecture-model"->"decides";
            case "api"->"uses";
            default->"depends";
        };
    }
    private final Map<String,String> revisions=new HashMap<>();
    private final Map<String,Map<String,String>> dependencyPins=new HashMap<>();
    void artifact(String run,String stage,JsonNode doc,String revision,JsonNode pins){
        String group=run+"/"+stage;
        var ids=aliases.computeIfAbsent(run,k->new HashMap<>());
        var batch=new TreeMap<String,Node>();
        var local=new HashMap<String,String>();
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            local.put(id,key(group,id));
        }
        doc.path("files").fieldNames().forEachRemaining(f->local.put("FILE:"+f,key(group,"FILE:"+f)));
        local.forEach((id,k)->ids.merge(id,k,(a,b)->a.equals(b)?a:""));
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText(),file=n.path("file").asText("");
            var edges=new ArrayList<Edge>();
            for(var ref:n.path("links")){
                String target=ref.asText();
                String k=local.getOrDefault(target,ids.get(target));
                edges.add(new Edge(relation(stage),k==null||k.isBlank()?"?"+target:k));
            }
            if(local.containsKey("FILE:"+file))edges.add(new Edge("uses",local.get("FILE:"+file)));
            String text=n.toString();
            put(batch,local.get(id),id,n.path("title").asText(id),n.path("kind").asText(stage),group,text,edges,file,false);
        }
        local.forEach((id,k)->{
            if(id.startsWith("FILE:")){
                String f=id.substring(5);
                put(batch,k,id,f,"FILE",group,doc.path("files").path(f).asText(),List.of(),f,false);
            }
        });
        var removed=new HashSet<>(groups.getOrDefault(group,Set.of()));
        removed.removeAll(batch.keySet());
        groups.put(group,Set.copyOf(batch.keySet()));
        apply(batch,removed,Set.of());
        revisions.put(group,revision);
        var expected=new HashMap<String,String>();
        pins.fields().forEachRemaining(e->expected.put(run+"/"+e.getKey(),e.getValue().path("revisionId").asText()));
        dependencyPins.put(group,expected);
        dependencyPins.forEach((consumer,dependencies)->{
            if(dependencies.entrySet().stream().anyMatch(e->!e.getValue().equals(revisions.get(e.getKey()))))
                groups.get(consumer).forEach(k->mark(k,"revision"));
        });
        propagate();
    }
    private void put(Map<String,Node> batch,String key,String id,String title,String kind,String source,String body,
                     List<Edge> links,String file,boolean share){
        String sha=Workflow.hash(TeamObjectMemory.canonical(JSON
            .valueToTree(List.of(title,kind,body,links,file,share))));
        var old=nodes.get(key);
        if(batch.put(key,new Node(key,id,title,kind,source,body,List.copyOf(links),file,share,sha,
                old!=null&&old.sha().equals(sha)?old.version():history.size()+1))!=null)throw invalid();
    }
    private static void only(JsonNode n,String... fields){
        if(!(n instanceof com.fasterxml.jackson.databind.node.ObjectNode obj))throw invalid();
        Input.only(obj,fields);
    }
    static ApiError invalid(){return ApiError.invalid("graph-invalid");}
    static String field(JsonNode n,String key,int max){
        String s=n.path(key).asText("");
        if(!n.path(key).isTextual()||s.isBlank()||s.length()>max||s.indexOf(0)>=0)throw invalid();
        return s;
    }
    /** Notes cannot overwrite a BPMN object. A link to it is explicit and versioned. */
    void external(JsonNode doc){
        var batch=new TreeMap<String,Node>();
        var removed=new HashSet<String>();
        var paths=new TreeSet<String>();
        only(doc,"notes","paths","project","base","ref");
        if(!doc.path("notes").isArray()||!doc.path("paths").isArray()||doc.path("notes").size()>200||
            doc.path("paths").size()>1000||doc.path("notes").isEmpty()&&doc.path("paths").isEmpty())throw invalid();
        Input.rejectKeyMaterial(doc.toString());
        String ref=field(doc,"ref",120);
        if(!ref.matches("[A-Za-z0-9._/-]+"))throw invalid();
        for(var p:doc.path("paths")){
            if(!p.isTextual()||p.asText().isBlank()||p.asText().length()>500)throw invalid();
            paths.add(p.asText());
        }
        for(var n:doc.path("notes")){
            String id=field(n,"id",80);
            if(!id.matches("[A-Za-z0-9][A-Za-z0-9._-]*"))throw invalid();
            String k="note:"+id;
            if(n.path("delete").isBoolean()&&n.path("delete").booleanValue()){
                only(n,"id","delete");
                if(!nodes.containsKey(k)||!removed.add(k))throw invalid();
                continue;
            }
            if(n.has("kind"))only(n,"id","title","body","share","file","links","kind","expected","baseVersion");
            else only(n,"id","title","body","share","file","links");
            if(n.has("file")&&!n.path("file").isTextual())throw invalid();
            var edges=new ArrayList<Edge>();
            if(!n.path("links").isArray()||n.path("links").size()>100)throw invalid();
            for(var link:n.path("links")){
                only(link,"type","target");
                String type=field(link,"type",24),target=field(link,"target",100);
                if(!TYPES.contains(type)||target.equals(k))throw invalid();
                edges.add(new Edge(type,target));
            }
            String file=n.path("file").asText("");
            if(file.length()>500||!n.path("share").isBoolean())throw invalid();
            String kind=n.has("kind")?field(n,"kind",24):"NOTE";
            String body=field(n,"body",32000);
            if(n.has("kind"))body=ProductModel.normalize(kind,body);
            put(batch,k,id,field(n,"title",200),kind,n.has("kind")?"Model":"Markdown",body,edges,file,n.path("share").booleanValue());
        }
        for(var n:batch.values()){
            if(removed.contains(n.key()))throw invalid();
            for(var e:n.links())if(removed.contains(e.target())||!nodes.containsKey(e.target())&&!batch.containsKey(e.target()))throw invalid();
        }
        apply(batch,removed,paths);
    }
    static Set<String> impact(Collection<Node> rows,Collection<String> roots){
        var reverse=new HashMap<String,List<String>>();
        for(var n:rows)for(var e:n.links())reverse.computeIfAbsent(e.target(),k->new ArrayList<>()).add(n.key());
        var queue=new ArrayDeque<>(roots);
        var visited=new TreeSet<>(roots);
        while(!queue.isEmpty())for(String k:reverse.getOrDefault(queue.remove(),List.of()))if(visited.add(k))queue.add(k);
        return visited;
    }
    private void apply(Map<String,Node> batch,Set<String> removed,Set<String> paths){
        var changed=new HashSet<>(removed);
        batch.forEach((k,n)->{if(!nodes.containsKey(k)||!nodes.get(k).sha().equals(n.sha()))changed.add(k);});
        for(String k:changed)if(nodes.containsKey(k))bytes-=Input.utf8Bytes(nodes.get(k).body());
        removed.forEach(nodes::remove);
        nodes.putAll(batch);
        for(String k:changed)if(nodes.containsKey(k))bytes+=Input.utf8Bytes(nodes.get(k).body());
        if(bytes>16*1024*1024||nodes.size()>20000)throw ApiError.invalid("graph-capacity");
        stale.keySet().removeAll(removed);
        batch.keySet().forEach(stale::remove);
        for(String k:impact(nodes.values(),changed))if(nodes.containsKey(k)&&!batch.containsKey(k))mark(k,"dependency");
        var affected=new HashSet<String>();
        for(var n:nodes.values()){
            if(paths.contains(n.file()))affected.add(n.key());
            for(var e:n.links())if(!nodes.containsKey(e.target()))mark(n.key(),"missing");
        }
        for(String k:impact(nodes.values(),affected))mark(k,"git");
        propagate();
    }
    private void propagate(){
        if(stale.isEmpty())return;
        for(String k:impact(nodes.values(),stale.keySet()))if(!stale.containsKey(k))mark(k,"dependency");
    }
    private void mark(String k,String reason){stale.computeIfAbsent(k,x->new TreeSet<>()).add(reason);}
}
