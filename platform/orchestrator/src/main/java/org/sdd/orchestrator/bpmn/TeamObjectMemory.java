package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.sdd.orchestrator.Workflow;
import java.util.*;

/** A request-local index over exactly the revisions admitted by BpmnProductEvidence.
 * The journal remains the only source of text. Older runs need no backfill. */
final class TeamObjectMemory {
    private static final Set<String> GLOBAL=Set.of("DECISION","ADR","RISK","SECURITY","CONSTRAINT");
    private final Map<String,JsonNode> objects=new LinkedHashMap<>();
    private final Map<String,Set<String>> consumers=new HashMap<>();
    private final Set<String> global=new TreeSet<>();
    private boolean complete=true;

    TeamObjectMemory(JsonNode data){
        for(var doc:data.path("acceptedDependencies"))add(doc);
        for(String key:List.of("artifact","previousArtifact"))if(data.has(key))add(data.get(key));
        for(var id:consumers.keySet())if(!objects.containsKey(id))complete=false;
    }

    static String canonical(JsonNode value){
        if(!value.isContainerNode())return value.toString();
        if(value.isArray()){
            var values=new StringJoiner(",","[","]");
            for(var item:value)values.add(canonical(item));
            return values.toString();
        }
        var keys=new TreeSet<String>();
        value.fieldNames().forEachRemaining(keys::add);
        var values=new StringJoiner(",","{","}");
        for(String key:keys)values.add(com.fasterxml.jackson.databind.node.TextNode.valueOf(key)+":"+canonical(value.get(key)));
        return values.toString();
    }

    private void add(JsonNode doc){
        if(!doc.path("nodes").isArray())complete=false;
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText("");
            if(id.isBlank()||objects.putIfAbsent(id,n)!=null||!n.path("links").isArray()||n.has("projection"))complete=false;
            if(GLOBAL.contains(n.path("kind").asText()))global.add(id);
            for(var ref:n.path("links"))consumers.computeIfAbsent(ref.asText(),k->new TreeSet<>()).add(id);
        }
    }

    // Hashes are audit evidence only. They are never substituted for text in a model request.
    static Map<String,String> versions(JsonNode doc){
        var versions=new TreeMap<String,String>();
        for(var n:doc.path("nodes"))versions.put(n.path("id").asText(),Workflow.hash(canonical(n)));
        doc.path("files").fields().forEachRemaining(e->versions.put("FILE:"+e.getKey(),Workflow.hash(e.getValue().asText())));
        return versions;
    }

    /** Follow prerequisites and include acceptance criteria bound to selected requirements.
     * Do not fan out from a shared requirement to every other task in the project. */
    Set<String> resolve(Set<String> seeds){
        if(!complete||seeds.isEmpty()||!objects.keySet().containsAll(seeds))return objects.keySet();
        var result=new TreeSet<>(seeds);
        result.addAll(global);
        var queue=new ArrayDeque<>(result);
        while(!queue.isEmpty()){
            String id=queue.removeFirst();
            for(var link:objects.get(id).path("links"))if(result.add(link.asText()))queue.add(link.asText());
            for(var child:consumers.getOrDefault(id,Set.of()))
                if("CRITERION".equals(objects.get(child).path("kind").asText())&&result.add(child))queue.add(child);
        }
        return result;
    }

    /** A task explicitly bound to a stage may address its own plan slice. Keep non-task inputs intact. */
    int projectTasks(ObjectNode data){
        String stage=data.path("artifactType").asText("");
        if(!complete||stage.isEmpty()||data.has("question"))return 0;
        var roots=new TreeSet<String>();
        for(var e:objects.entrySet()){
            var n=e.getValue();
            if("TASK".equals(n.path("kind").asText())&&stage.equals(n.path("artifactType").asText()))roots.add(e.getKey());
        }
        if(roots.isEmpty())return 0;
        for(String key:List.of("artifact","previousArtifact"))
            for(var n:data.path(key).path("nodes"))roots.add(n.path("id").asText());
        for(var n:objects.values())if(!"TASK".equals(n.path("kind").asText()))
            for(var link:n.path("links"))roots.add(link.asText());
        var keep=resolve(roots);
        int count=0;
        for(var doc:data.path("acceptedDependencies"))for(var n:doc.path("nodes")){
            if("TASK".equals(n.path("kind").asText())&&!keep.contains(n.path("id").asText())&&
               !n.has("file")&&n.path("statement").asText().length()>48&&n instanceof ObjectNode item){
                item.remove("statement");item.put("projection","INDEX_ONLY");count++;
            }
        }
        return count;
    }

    /** Additional calls see only linked source objects, the current assignment and pinned decisions.
     * Missing or ambiguous references fall back to the full admitted source, never a guessed match. */
    ObjectNode slice(ObjectNode data,ObjectNode draft,Set<String> targets){
        var out=data.objectNode();
        for(String k:List.of("service","project","projectCheck","teamPractice","skillIds","artifactType","originalStory","sharedStory",
                "reviewRemarks","executionEvidence","knowledgeCandidates","protectedHumanContent"))
            if(data.has(k))out.set(k,data.get(k));
        var seeds=new TreeSet<String>();
        var local=new LinkedHashMap<String,JsonNode>();
        var index=out.putArray("outline");
        for(var node:draft.path("nodes")){
            String id=node.path("id").asText();
            local.put(id,node);
            var ref=index.addObject();
            for(String k:List.of("id","title","file","operationId","artifactType"))if(node.has(k))ref.set(k,node.get(k));
            if(targets.contains(id)||targets.contains("FILE:"+node.path("file").asText()))seeds.add(id);
        }
        var active=EngineeringGraph.neighborhood(local,seeds);
        var rows=out.putArray("assigned");
        for(String id:active){
            var n=local.get(id);
            if(n==null)continue;
            rows.add(n);
            for(var link:n.path("links"))if(!local.containsKey(link.asText()))seeds.add(link.asText());
        }
        for(String id:local.keySet())if(!objects.containsKey(id))seeds.remove(id);
        if(!complete||seeds.isEmpty()||!objects.keySet().containsAll(seeds)){
            for(String k:List.of("previousArtifact","acceptedDependencies"))if(data.has(k))out.set(k,data.get(k));
        }else{
            var sources=out.putObject("sources");
            for(String id:resolve(seeds))sources.set(id,objects.get(id));
            var summaries=out.putArray("documents");
            for(var doc:data.path("acceptedDependencies")){
                var summary=summaries.addObject();
                for(String k:List.of("stepId","summary"))if(doc.has(k))summary.set(k,doc.get(k));
                if(!doc.path("files").isObject())continue;
                var selected=summary.putObject("files");
                var owned=new HashSet<String>();
                for(var n:doc.path("nodes"))if(n.has("file")){
                    String file=n.path("file").asText();
                    owned.add(file);
                    if(sources.has(n.path("id").asText())&&doc.path("files").has(file))selected.set(file,doc.path("files").get(file));
                }
                // Files with no known owner cannot safely be excluded.
                doc.path("files").fields().forEachRemaining(e->{
                    if(!owned.contains(e.getKey()))selected.set(e.getKey(),e.getValue());
                    else if(!selected.has(e.getKey()))summary.withArray("fileIndex").add(e.getKey());
                });
            }
        }
        var old=data.at("/previousArtifact/files");
        if(old.isObject()&&!out.has("previousArtifact")){
            var selected=out.putObject("previousFiles");
            var paths=out.putArray("fileIndex");
            var attached=new TreeSet<String>();
            for(var id:resolve(seeds))if(objects.get(id).has("file"))attached.add(objects.get(id).path("file").asText());
            old.fields().forEachRemaining(entry->{
                String name=entry.getKey();
                if(targets.contains("FILE:"+name)||attached.contains(name))selected.set(name,entry.getValue());
                else paths.add(name);
            });
        }
        out.set("summary",draft.path("summary"));
        return out;
    }
}
