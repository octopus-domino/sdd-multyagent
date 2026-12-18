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
    private record Unit(String id,JsonNode node,String file,Set<String> refs){}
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
    static Report run(UUID run,JsonNode doc,JsonNode deps){
        Map<String,String> ready=new HashMap<>();
        var conflicts=new TreeSet<String>();
        for(var d:deps){
            String source=hash(d);
            for(var n:d.path("nodes")){
                String id=n.path("id").asText();
                if(ready.putIfAbsent(id,source)!=null)conflicts.add(id);
            }
        }
        var tasks=new TreeMap<String,Unit>();
        var paths=new TreeMap<String,String>();
        doc.path("files").properties().forEach(e->paths.put(e.getKey(),hash(e.getValue())));
        var common=new TreeMap<>(paths);
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            String file=n.path("file").asText("");
            common.remove(file);
            var refs=new TreeSet<String>();
            n.path("links").forEach(l->refs.add(l.asText()));
            if(tasks.put(id,new Unit(id,n,paths.getOrDefault(file,""),refs))!=null||ready.containsKey(id))
                conflicts.add(id);
        }
        conflicts.forEach(ready::remove);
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
        var pending=new TreeSet<>(tasks.keySet());
        var changed=new ArrayList<String>();
        var output=new TreeMap<String,String>();
        String stage=doc.path("stepId").asText();
        String prefix="typed-v1|"+stage+"|"+Workflow.hash(common.toString())+"|";
        int waves=0,width=0,reused=0,executed=0,typed=0;
        while(!wave.isEmpty()){
            width=Math.max(width,wave.size());waves++;
            var jobs=new LinkedHashMap<String,CompletableFuture<Result>>();
            for(var id:wave){
                var item=tasks.get(id);
                var links=new ArrayList<String>();
                for(var ref:item.refs())links.add(ready.get(ref));
                String key=Workflow.hash(prefix+hash(item.node())+"|"+item.file()+"|"+links);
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
                ready.put(id,result.digest());output.put(id,result.digest());
                for(var consumer:next.getOrDefault(id,List.of()))
                    if(waiting.merge(consumer,-1,Integer::sum)==0)wave.add(consumer);
            }
        }
        String digest=Workflow.hash(prefix+hash(doc)+"|"+hash(deps)+"|"+output);
        return new Report(digest,typed,executed+reused-typed,pending.size(),executed,reused,waves,width,
            pending.stream().limit(24).toList(),List.copyOf(changed));
    }
}
