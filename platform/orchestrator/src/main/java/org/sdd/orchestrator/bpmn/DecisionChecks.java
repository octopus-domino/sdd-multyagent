package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;

/** Bounded, read-only supplementary evidence. A structural count is never an approval. */
final class DecisionChecks {
    private DecisionChecks(){}
    record Observation(String check,String measure,int count,List<String> examples,String artifactSha256){}
    static Observation run(EngineeringDecisions.Choice decision,JsonNode doc,JsonNode before,JsonNode deps){
        String check=decision.rule().check().replace("_GATE","");
        if(check.equals("AUDIT")){
            var all=audit(doc,before,deps);
            return new Observation(check,"STRUCTURAL_AUDIT",all.stream().mapToInt(Observation::count).sum(),
                all.stream().flatMap(v->v.examples().stream().map(s->v.check()+" · "+s)).limit(12).toList(),all.getFirst().artifactSha256());
        }
        return observe(check,doc,before,deps);
    }
    // CPU only. Bounded queue with backpressure, no database, identity or model access in these tasks.
    private static final java.util.concurrent.ExecutorService pool=new java.util.concurrent.ThreadPoolExecutor(
        0,3,15,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.SynchronousQueue<>(),
        Thread.ofPlatform().daemon().name("sdd-observe-",0).factory(),new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
    static List<Observation> audit(JsonNode doc,JsonNode before,JsonNode deps){
        var futures=List.of("TRACE","FAILURE","COMPATIBILITY").stream()
            .map(key->java.util.concurrent.CompletableFuture.supplyAsync(()->observe(key,doc,before,deps),pool)).toList();
        return futures.stream().map(java.util.concurrent.CompletableFuture::join).toList();
    }
    // Cache only small deterministic observations. Never hold documents, model answers or permission decisions.
    private static final Map<String,Observation> cache=Collections.synchronizedMap(new LinkedHashMap<>(128,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Observation> e){return size()>512;}
    });
    static Observation review(UUID run,EngineeringDecisions.Choice decision,JsonNode doc,JsonNode before,
                              JsonNode deps,Map<String,Object> meta){
        String check=decision.rule().check().replace("_GATE","");
        var requested=check.equals("AUDIT")?List.of("TRACE","FAILURE","COMPATIBILITY"):List.of(check);
        var found=new ArrayList<String>();
        var pending=new ArrayList<java.util.concurrent.CompletableFuture<Observation>>();
        String hash=Workflow.hash(doc.toString()),base=Workflow.hash(before.toString()),inputs=Workflow.hash(deps.toString());
        for(String action:requested){
            String key=Workflow.hash("observations-v2|"+run+"|"+decision.version()+"|"+decision.digest()+"|"+action+"|"+hash+"|"+
                (action.equals("COMPATIBILITY")?base:inputs));
            var hit=decision.fresh()?null:cache.get(key);
            if(hit!=null){
                found.add(action);pending.add(java.util.concurrent.CompletableFuture.completedFuture(hit));continue;
            }
            pending.add(java.util.concurrent.CompletableFuture.supplyAsync(()->{
                var result=observe(action,doc,before,deps);
                if(!decision.fresh()&&result.examples().stream().allMatch(s->s.length()<=256))cache.put(key,result);
                return result;
            },pool));
        }
        var results=pending.stream().map(java.util.concurrent.CompletableFuture::join).toList();
        meta.put("cachedChecks",List.copyOf(found));
        meta.put("observations",results);
        if(results.size()==1)return results.getFirst();
        return new Observation(check,"STRUCTURAL_AUDIT",results.stream().mapToInt(Observation::count).sum(),
            results.stream().flatMap(v->v.examples().stream().map(s->v.check()+" · "+s)).limit(12).toList(),hash);
    }
    static Set<String> impact(JsonNode before,JsonNode doc,JsonNode deps){
        var incoming=new HashMap<String,Set<String>>();
        for(var group:List.of(deps,List.of(before,doc)))for(var d:group)for(var n:d.path("nodes"))
            for(var ref:n.path("links"))incoming.computeIfAbsent(ref.asText(),k->new TreeSet<>()).add(n.path("id").asText());
        var old=new HashMap<String,JsonNode>();
        for(var n:before.path("nodes"))old.put(n.path("id").asText(),n);
        var changed=new TreeSet<String>();
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            if(!n.equals(old.remove(id)))changed.add(id);
        }
        changed.addAll(old.keySet());
        var queue=new ArrayDeque<>(changed);
        while(!queue.isEmpty())for(String id:incoming.getOrDefault(queue.remove(),Set.of()))if(changed.add(id))queue.add(id);
        return Collections.unmodifiableSet(changed);
    }
    static String blocker(com.fasterxml.jackson.databind.ObjectMapper mapper,Observation obs,String raw,String stage,String reviewer){
        if(obs.count()==0&&!obs.measure().equals("NO_EXPLICIT_HTTP_ERROR"))return "";
        String text=switch(obs.measure()){
            case "NO_REQUIREMENT_PATH"->"В доступном графе нет пути до требования. Проверьте связи объектов с требованиями.";
            case "NO_EXPLICIT_HTTP_ERROR"->"Нет явного сценария HTTP 4xx или 5xx. Проверьте применимость обязательного контроля.";
            case "HTTP_ERROR_WITHOUT_AUTOTEST"->"У негативного сценария нет связи с автотестом. Добавьте проверку или восстановите связь.";
            default->throw new IllegalArgumentException();
        };
        var finding=new BpmnCollectiveReview.Finding("DOCUMENT","BLOCKER",text,
            "Сверьте исходную редакцию и список объектов в результатах контроля. Исправьте связи или направьте замечание владельцу исходного этапа.",obs.measure());
        var opinion=new BpmnCollectiveReview.Opinion(BpmnCollectiveReview.OPINION,stage,Workflow.hash(raw),reviewer,
            "Обязательная инженерная проверка требует решения.",List.of(finding));
        String encoded=mapper.valueToTree(opinion).toString();
        BpmnCollectiveReview.parse(mapper,encoded,raw,stage,reviewer);
        return encoded;
    }
    static Observation observe(String check,JsonNode doc,JsonNode before,JsonNode deps){
        var gaps=new TreeSet<String>();
        String measure;
        switch(check){
            case "TRACE"->{
                var next=new HashMap<String,Set<String>>();
                var reachable=new HashSet<String>();
                var stack=new ArrayDeque<String>();
                for(var group:List.of(deps,List.of(doc)))for(var d:group)for(var n:d.path("nodes")){
                    String id=n.path("id").asText();
                    if("REQUIREMENT".equals(n.path("kind").asText())&&reachable.add(id))stack.add(id);
                    for(var ref:n.path("links"))next.computeIfAbsent(ref.asText(),k->new HashSet<>()).add(id);
                }
                while(!stack.isEmpty())for(String id:next.getOrDefault(stack.remove(),Set.of()))if(reachable.add(id))stack.add(id);
                for(var n:doc.path("nodes"))if(!reachable.contains(n.path("id").asText()))gaps.add(n.path("id").asText());
                measure="NO_REQUIREMENT_PATH";
            }
            case "FAILURE"->{
                var errors=new TreeSet<String>();
                var covered=new HashSet<String>();
                var references=new HashMap<String,List<String>>();
                for(var group:List.of(deps,List.of(doc)))for(var d:group)for(var n:d.path("nodes")){
                    String kind=n.path("kind").asText();
                    if(!Set.of("SCENARIO","CONTRACT_TEST","AUTOTEST").contains(kind))continue;
                    var facts=ModelFacts.parse(kind,n.path("statement").asText());
                    if("SCENARIO".equals(kind)&&facts!=null&&facts.path("then").asText().matches("HTTP [45][0-9]{2}(?: .*)?"))
                        errors.add(n.path("id").asText());
                    if("CONTRACT_TEST".equals(kind))for(var link:n.path("links"))
                        references.computeIfAbsent(n.path("id").asText(),k->new ArrayList<>()).add(link.asText());
                    if("AUTOTEST".equals(kind)&&d==doc)for(var link:n.path("links"))covered.add(link.asText());
                }
                var pending=new ArrayDeque<>(covered);
                while(!pending.isEmpty())for(String ref:references.getOrDefault(pending.remove(),List.of()))if(covered.add(ref))pending.add(ref);
                gaps.addAll(errors);gaps.removeAll(covered);
                measure=errors.isEmpty()?"NO_EXPLICIT_HTTP_ERROR":"HTTP_ERROR_WITHOUT_AUTOTEST";
            }
            case "COMPATIBILITY"->{
                if(!before.has("nodes"))measure="NO_BASELINE";
                else{
                    var current=new HashMap<String,JsonNode>();
                    for(var n:doc.path("nodes"))current.put(n.path("id").asText(),n);
                    for(var n:before.path("nodes")){
                        String id=n.path("id").asText();
                        var now=current.get(id);
                        if(!n.equals(now))gaps.add(id);
                    }
                    before.path("files").fieldNames().forEachRemaining(f->{if(!doc.path("files").path(f).equals(before.path("files").path(f)))gaps.add(f);});
                    measure="CHANGED_OR_REMOVED";
                }
            }
            default->throw new IllegalArgumentException("Unregistered extra control");
        }
        return new Observation(check,measure,gaps.size(),gaps.stream().limit(12).toList(),Workflow.hash(doc.toString()));
    }
}
