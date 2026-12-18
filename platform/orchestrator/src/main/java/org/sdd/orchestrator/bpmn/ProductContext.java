package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProductEvidence.Accepted;
import org.sdd.orchestrator.bpmn.ObjectLedger.Entry;

/**
 * Read-only view of the accepted product at claim time. Never put this in the task,
 * the mutable draft, or an instruction. Knowledge grants, opinions and tool state are per call.
 */
final class ProductContext {
    static final ProductContext EMPTY=new ProductContext(Map.of(),"");
    private record Pin(Accepted accepted,int number,String previous){}
    private final Map<String,Pin> pins;
    private final String digest;
    private ProductContext(Map<String,Pin> pins,String digest){
        this.pins=Collections.unmodifiableMap(pins);
        this.digest=digest;
    }
    boolean available(){return !pins.isEmpty();}
    String digest(){return digest;}
    Set<String> stages(){return pins.keySet();}

    static ProductContext select(ObjectMapper json,BpmnProductEvidence evidence,List<Work> history,String stage){
        var accepted=evidence.accepted(history);
        if(accepted.isEmpty())return EMPTY;
        var current=new HashMap<String,String>();
        var number=new HashMap<String,Integer>();
        var previous=new HashMap<String,String>();
        var last=new HashMap<String,String>();
        for(var w:history){
            if(!"COMPLETE".equals(w.state()))continue;
            String type=evidence.type(w);
            switch(w.operation()){
                case "agent.execute","agent.rework","agent.integrate","collective.integrate",
                     "human.produce","human.rework","human.review" -> current.put(type,w.taskId());
                case "artifact.accept" -> {
                    number.merge(type,1,Integer::sum);
                    previous.put(type,last.put(type,(String)w.result().get("artifactRevision")));
                }
                default -> {}
            }
        }
        var eligible=new TreeMap<String,Pin>();
        var policy=BpmnArtifactPolicy.current();
        for(var a:accepted.values()){
            String type=a.type();
            var deps=policy.dependencies(type);
            // Never disclose a previous edition of the active task or any of its descendants.
            if(type.equals(stage)||deps.contains(stage)||!a.sourceTaskId().equals(current.get(type)))continue;
            if(!a.dependencies().keySet().equals(Set.copyOf(deps)))continue;
            if(!deps.stream().allMatch(key->{
                var parent=eligible.get(key);
                return parent!=null&&parent.accepted.sha256().equals(a.dependencies().get(key))&&
                    parent.accepted.sourceTaskId().equals(a.dependencyRevisions().get(key));
            }))continue;
            eligible.put(type,new Pin(a,number.get(type),previous.get(type)));
        }
        if(eligible.isEmpty())return EMPTY;
        var refs=new TreeMap<String,Object>();
        eligible.forEach((key,p)->refs.put(key,List.of(p.accepted.sourceTaskId(),p.accepted.sha256(),p.number,
            p.previous==null?"":Workflow.hash(p.previous))));
        return new ProductContext(eligible,Workflow.hash("product-context-v1|"+json.valueToTree(refs)));
    }

    // Only immutable accepted objects are pooled. Every consumer must first qualify against its own ledger.
    private record Key(String scope,String type,String task,String hash,int number,String base){}
    private record Document(List<Entry> rows,long bytes,long created){}
    private static final Map<Key,Document> pool=new LinkedHashMap<>(32,.75f,true);
    private static long weight;
    private static final long LIMIT=32L*1024*1024;
    private static void trim(long now,long incoming){
        var it=pool.values().iterator();
        while(it.hasNext()){
            var doc=it.next();
            if(now-doc.created>900_000_000_000L||weight+incoming>LIMIT||pool.size()>255){
                it.remove();weight-=doc.bytes;
            }
        }
    }
    private static Entry entry(String stage,int version,String id,String kind,String body,List<String> links){
        return new Entry(stage,version,id,kind,body,Workflow.hash(body),List.copyOf(links));
    }
    private static Document build(ObjectMapper json,Pin pin){
        String stage=pin.accepted.type(),raw=pin.accepted.content();
        Input.rejectKeyMaterial(raw);
        if(!Workflow.hash(raw).equals(pin.accepted.sha256()))throw new IllegalStateException("Product revision changed");
        var doc=(ObjectNode)BpmnReviewFeedback.parse(json,raw);
        if(!stage.equals(doc.path("stepId").asText()))throw new IllegalStateException("Product stage mismatch");
        var rows=new ArrayList<Entry>();
        var current=ObjectLedger.bodies(doc);
        var prior=pin.previous==null?new TreeMap<String,String>():ObjectLedger.bodies(BpmnReviewFeedback.parse(json,pin.previous));
        var index=json.createObjectNode().put("stage",stage).put("accepted",pin.number).put("sha256",pin.accepted.sha256());
        var changes=index.putObject("delta");
        if(pin.previous!=null)changes.put("base",Workflow.hash(pin.previous));
        var added=changes.putArray("added");var changed=changes.putArray("changed");
        var nodes=new HashMap<String,JsonNode>();
        for(var node:doc.path("nodes"))nodes.put(node.path("id").asText(),node);
        for(var item:current.entrySet()){
            String id=item.getKey(),body=item.getValue();
            var node=nodes.get(id);
            var links=new ArrayList<String>();
            if(node!=null)node.path("links").forEach(ref->links.add(ref.asText()));
            rows.add(entry(stage,pin.number,id,node==null?"FILE":node.path("kind").asText(),body,links));
            String old=prior.remove(id);
            if(old==null)added.add(id);
            else if(!old.equals(body))changed.add(id);
        }
        changes.set("removed",json.valueToTree(prior.keySet()));
        doc.remove(List.of("nodes","files"));
        if(pin.previous!=null){
            var before=(ObjectNode)BpmnReviewFeedback.parse(json,pin.previous);
            before.remove(List.of("nodes","files"));
            changes.put("metadata",!before.equals(doc));
        }
        rows.add(entry("catalog",pin.number,"META:"+stage,"METADATA",TeamObjectMemory.canonical(doc),List.of()));
        rows.add(entry("catalog",pin.number,"DELTA:"+stage,"CHANGES",index.toString(),List.of()));
        long bytes=rows.stream().mapToLong(r->512L+2L*(r.id().length()+r.body().length())+128L*r.links().size()).sum();
        return new Document(List.copyOf(rows),bytes,System.nanoTime());
    }

    /** Extend the lookup space only after the stage-specific work order has been planned. */
    List<Entry> extend(ObjectMapper json,String scope,List<Entry> existing,Map<String,Object> metrics){
        if(!available()||scope==null||scope.isBlank())return existing;
        var keys=new HashMap<List<String>,String>();
        for(var e:existing)keys.put(List.of(e.stage(),e.id()),e.sha());
        var rows=new ArrayList<>(existing);
        var index=json.createObjectNode().put("snapshot",digest);
        var stages=index.putObject("stages");
        int hits=0;
        for(var p:pins.values()){
            var a=p.accepted;
            var key=new Key(scope,a.type(),a.sourceTaskId(),a.sha256(),p.number,p.previous==null?"":Workflow.hash(p.previous));
            Document doc;
            synchronized(pool){
                trim(System.nanoTime(),0);
                doc=pool.get(key);
            }
            if(doc!=null)hits++;
            else{
                doc=build(json,p);
                if(doc.bytes<=LIMIT)synchronized(pool){
                    if(!pool.containsKey(key)){
                        trim(System.nanoTime(),doc.bytes);
                        pool.put(key,doc);weight+=doc.bytes;
                    }
                }
            }
            stages.putObject(a.type()).put("accepted",p.number).put("sha256",a.sha256()).put("objects",doc.rows.size()-2);
            for(var e:doc.rows){
                String prior=keys.putIfAbsent(List.of(e.stage(),e.id()),e.sha());
                if(prior==null)rows.add(e);
                else if(!prior.equals(e.sha()))throw new IllegalStateException("Conflicting product object");
            }
        }
        rows.add(entry("catalog",0,"INDEX","CATALOG",index.toString(),List.of()));
        metrics.put("productSnapshot",digest);
        metrics.put("productStages",List.copyOf(stages()));
        metrics.put("productCacheHits",hits);
        metrics.put("productExtraObjects",rows.size()-existing.size());
        return List.copyOf(rows);
    }
}
