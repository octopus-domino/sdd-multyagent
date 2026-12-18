package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.*;

/** Closed, finite vocabularies. No user expressions, interpolation or script execution. */
final class ProductModel {
    private ProductModel(){}
    static final Set<String> KINDS=Set.of("GOAL","REQUIREMENT","CONSTRAINT","DECISION","COMPONENT","API",
        "DATA","SCREEN","TEST","DELIVERY","OPERATION","PROCESS","TABLE","MACHINE");
    private static final ObjectMapper JSON=new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static void require(boolean valid,String code){
        if(!valid)throw ApiError.invalid("model-"+code);
    }
    private static String value(JsonNode n){
        require(n.isTextual()&&!n.asText().isBlank()&&n.asText().length()<=128&&
            n.asText().equals(n.asText().strip())&&n.asText().chars().noneMatch(Character::isISOControl),"value");
        return n.asText();
    }
    private static Set<String> domain(JsonNode n){
        require(n.isArray()&&n.size()>0&&n.size()<=128,"domain");
        var values=new LinkedHashSet<String>();
        for(var item:n)require(values.add(value(item)),"duplicate");
        return values;
    }
    static String normalize(String kind,String body){
        require(KINDS.contains(kind),"kind");
        if(!Set.of("TABLE","MACHINE","PROCESS").contains(kind))return body;
        JsonNode spec;
        try{spec=JSON.readTree(body);}catch(Exception ex){throw ApiError.invalid("model-format");}
        require(spec instanceof ObjectNode,"format");
        if(kind.equals("PROCESS"))return ProcessDiagram.validate(spec).toString();
        boolean machine=kind.equals("MACHINE");
        if(machine)Input.only((ObjectNode)spec,"initial","states","events","rows","examples");
        else Input.only((ObjectNode)spec,"fields","domains","rows","examples");
        var domains=new ArrayList<Set<String>>();
        if(machine){
            domains.add(domain(spec.path("states")));
            domains.add(domain(spec.path("events")));
            require(domains.getFirst().contains(value(spec.path("initial"))),"initial");
        }else{
            int count=domain(spec.path("fields")).size();
            require(count<=8&&spec.path("domains").isArray()&&spec.path("domains").size()==count,"domain");
            for(var d:spec.path("domains"))domains.add(domain(d));
        }
        int combinations=1;
        for(var d:domains){
            combinations*=d.size();
            require(combinations<=1024,"size");
        }
        var rows=spec.path("rows");
        require(rows.isArray()&&rows.size()<=1024,"size");
        var seen=new HashSet<List<String>>();
        var next=new HashMap<String,Set<String>>();
        for(var row:rows){
            var tuple=tuple(row,domains);
            require(seen.add(tuple),"duplicate");
            if(machine){
                String target=value(row.get(2));
                require(domains.getFirst().contains(target),"target");
                next.computeIfAbsent(tuple.getFirst(),k->new HashSet<>()).add(target);
            }
        }
        require(seen.size()==combinations,"gap");
        if(machine){
            var visited=new HashSet<String>();
            var queue=new ArrayDeque<>(List.of(spec.path("initial").asText()));
            while(!queue.isEmpty()){
                var state=queue.remove();
                if(visited.add(state))queue.addAll(next.get(state));
            }
            require(visited.equals(domains.getFirst()),"unreachable");
        }
        var examples=spec.path("examples");
        require(examples.isArray()&&!examples.isEmpty()&&examples.size()<=1024,"examples");
        var covered=new HashSet<List<String>>();
        for(var example:examples){
            var key=tuple(example,domains);
            require(covered.add(key),"duplicate");
            if(machine)require(domains.getFirst().contains(example.get(2).asText()),"target");
        }
        String result=TeamObjectMemory.canonical(spec);
        require(result.length()<=32000,"size");
        return result;
    }
    private static List<String> tuple(JsonNode row,List<Set<String>> domains){
        require(row.isArray()&&row.size()==domains.size()+1,"row");
        var key=new ArrayList<String>();
        for(var d:domains){
            String part=value(row.get(key.size()));
            require(d.contains(part),"value");
            key.add(part);
        }
        value(row.get(domains.size()));
        return key;
    }
    /** Check new writes, never reinterpret old accepted documents when replaying. */
    static void validate(ProductGraph graph,JsonNode patch){
        for(var n:patch.path("notes")){
            DiagramDocument.validate(n);
            String key="note:"+n.path("id").asText();
            var old=graph.nodes.get(key);
            if(old!=null&&!n.path("delete").asBoolean())
                require(old.kind().equals(n.path("kind").asText("NOTE")),"kind");
            if(n.has("kind")){
                require(KINDS.contains(n.path("kind").asText()),"kind");
                if(n.has("baseVersion"))require(n.path("baseVersion").isInt()&&n.path("baseVersion").intValue()>=0,"version");
                if(old!=null)require(old.sha().equals(n.path("expected").asText()),"version");
            }
        }
        boolean structured=false;
        for(var n:patch.path("notes"))if(n.has("kind")&&n.path("body").asText().startsWith("MODEL/1 ")){
            structured=true;
            ModelFacts.render(n.path("kind").asText(),BpmnReviewFeedback.parse(JSON,n.path("body").asText().substring(8)));
        }
        graph.external(patch);
        if(structured){
            var keys=new HashSet<String>();
            for(var object:graph.nodes.values())if(object.source().equals("Model")&&object.body().startsWith("MODEL/1 ")&&!graph.stale.containsKey(object.key())){
                var f=BpmnReviewFeedback.parse(JSON,object.body().substring(8));
                if(object.kind().equals("API")){
                    require(keys.add("route:"+f.path("method")+":"+f.path("path"))&&keys.add("operation:"+f.path("operation")),"duplicate");
                }
                if(object.kind().equals("DATA")){
                    var prefix="data:"+f.path("entity")+":";
                    require(keys.add(prefix+f.path("field")),"duplicate");
                    if(f.path("key").asBoolean())require(keys.add(prefix+"#pk"),"duplicate");
                }
            }
        }
        for(var n:patch.path("notes"))if(n.has("kind")){
            String key="note:"+n.path("id").asText();
            require(!graph.stale.containsKey(key),"stale");
            var current=graph.nodes.get(key);
            if(ModelProgram.executable(current.kind()))ModelProgram.compile(current.kind(),current.body());
            var edges=current.links();
            require(new HashSet<>(edges).size()==edges.size(),"duplicate");
            if(n.path("kind").asText().equals("TEST"))
                require(edges.stream().anyMatch(e->e.type().equals("verifies")),"coverage");
        }
    }
}
