package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.concurrent.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;

/** Pure object checks. A content key covers local inputs and the full prerequisite chain.
 * Neither model answers nor human approvals enter this cache. */
final class ModelExecution {
    private ModelExecution(){}
    record Report(String digest,int typed,int legacy,int blocked,int executed,int reused,
                  int waves,int width,List<String> blockedIds,List<String> recomputed){}
    private record Result(String digest,boolean typed){}
    private record Unit(String id,JsonNode node,String source,Set<String> refs){}
    private static final ExecutorService workers=new ThreadPoolExecutor(0,4,20,TimeUnit.SECONDS,
        new SynchronousQueue<>(),Thread.ofPlatform().daemon().name("sdd-model-",0).factory(),
        new ThreadPoolExecutor.CallerRunsPolicy());
    private static final Map<String,Result> memo=Collections.synchronizedMap(new LinkedHashMap<>(256,.75f,true){
        protected boolean removeEldestEntry(Map.Entry<String,Result> entry){return size()>8192;}
    });
    private static String hash(JsonNode n){return Workflow.hash(TeamObjectMemory.canonical(n));}
    private static Result compile(JsonNode n,String key){
        if(!n.isObject())return new Result(key,false);
        var formal=ModelFacts.project(n);
        if(!formal.has("facts"))return new Result(key,false);
        // Only a lossless projection can stand for a signed document.
        var restored=formal.deepCopy();
        try{ModelFacts.materialize(restored);}catch(ApiError unsupported){return new Result(key,false);}
        if(!restored.equals(n))return new Result(key,false);
        return new Result(Workflow.hash(key+"|"+hash(formal)),true);
    }
    private static String index(JsonNode doc,Map<String,Unit> tasks,Set<String> conflicts,Set<String> current){
        var paths=new TreeMap<String,String>();
        doc.path("files").properties().forEach(e->paths.put(e.getKey(),hash(e.getValue())));
        var common=new TreeMap<>(paths);
        for(var n:doc.path("nodes"))if(n.hasNonNull("file"))common.remove(n.path("file").asText());
        var shared=new TreeMap<String,String>();
        doc.properties().forEach(e->{
            if(!Set.of("nodes","files").contains(e.getKey()))shared.put(e.getKey(),hash(e.getValue()));
        });
        String prefix=Workflow.hash("typed-v2|"+shared+"|"+common);
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            if(current!=null)current.add(id);
            var refs=new TreeSet<String>();
            n.path("links").forEach(l->refs.add(l.asText()));
            String source=prefix+"|"+paths.getOrDefault(n.path("file").asText(""),"");
            if(id.isBlank()||tasks.putIfAbsent(id,new Unit(id,n,source,refs))!=null)conflicts.add(id);
        }
        return prefix;
    }
    static Report run(UUID run,JsonNode doc,JsonNode deps){
        // A dependency document can contain many independent objects. A shared file or
        // metadata change affects all its objects. An owned file affects only its readers.
        var ready=new HashMap<String,String>();
        var conflicts=new TreeSet<String>();
        var tasks=new TreeMap<String,Unit>();
        var current=new TreeSet<String>();
        for(var d:deps)index(d,tasks,conflicts,null);
        String prefix=index(doc,tasks,conflicts,current);

        var waiting=new HashMap<String,Integer>();
        var next=new HashMap<String,List<String>>();
        var wave=new ArrayList<String>();
        for(var task:tasks.values()){
            if(conflicts.contains(task.id()))continue;
            int missing=0;
            for(var ref:task.refs())if(!ready.containsKey(ref)){
                next.computeIfAbsent(ref,k->new ArrayList<>()).add(task.id());
                missing++;
            }
            if(missing==0)wave.add(task.id());else waiting.put(task.id(),missing);
        }
        var pending=new TreeSet<>(current);
        var changed=new ArrayList<String>();
        var output=new TreeMap<String,String>();
        int waves=0,width=0,reused=0,executed=0,typed=0;
        while(!wave.isEmpty()){
            int active=(int)wave.stream().filter(current::contains).count();
            if(active>0){width=Math.max(width,active);waves++;}
            var jobs=new LinkedHashMap<String,CompletableFuture<Result>>();
            for(var id:wave){
                var item=tasks.get(id);
                var links=new ArrayList<String>();
                for(var ref:item.refs())links.add(ready.get(ref));
                String key=Workflow.hash(item.source()+"|"+hash(item.node())+"|"+links);
                if(!current.contains(id)){
                    jobs.put(id,CompletableFuture.completedFuture(new Result(key,false)));
                    continue;
                }
                String address=run+"|"+key;
                var cached=run==null?null:memo.get(address);
                if(cached!=null){
                    jobs.put(id,CompletableFuture.completedFuture(cached));reused++;continue;
                }
                executed++;
                if(changed.size()<24)changed.add(id);
                jobs.put(id,CompletableFuture.supplyAsync(()->{
                    var result=compile(item.node(),key);
                    if(run!=null)memo.put(address,result);
                    return result;
                },workers));
            }
            wave=new ArrayList<>();
            for(var job:jobs.entrySet()){
                var result=job.getValue().join();
                if(result.typed())typed++;
                String id=job.getKey();
                pending.remove(id);
                ready.put(id,result.digest());if(current.contains(id))output.put(id,result.digest());
                for(var consumer:next.getOrDefault(id,List.of()))
                    if(waiting.merge(consumer,-1,Integer::sum)==0)wave.add(consumer);
            }
        }
        String digest=Workflow.hash(prefix+hash(doc)+"|"+hash(deps)+"|"+output);
        return new Report(digest,typed,executed+reused-typed,pending.size(),executed,reused,waves,width,
            pending.stream().limit(24).toList(),List.copyOf(changed));
    }
}
