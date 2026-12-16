package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Finite table interpreter. Only data enters the interpreter. No generated source is loaded by the server. */
record ModelProgram(List<String> fields,String initial,List<Case> rows,List<Case> examples) {
    record Case(List<String> input,String output){}
    record Result(String head,String key,String sha,String output,int combinations,int examples,
                  Map<String,String> files,Map<String,String> hashes){}
    private static final ObjectMapper JSON=new ObjectMapper();
    static boolean executable(String kind){return "TABLE".equals(kind)||"MACHINE".equals(kind);}
    private static List<String> strings(JsonNode n){
        if(!n.isArray())throw ApiError.invalid("model-row");
        var parts=new ArrayList<String>();
        for(var part:n){
            if(!part.isTextual())throw ApiError.invalid("model-value");
            parts.add(part.asText());
        }
        return List.copyOf(parts);
    }
    private static List<Case> cases(JsonNode rows){
        var result=new ArrayList<Case>();
        for(var row:rows){
            var parts=strings(row);
            result.add(new Case(List.copyOf(parts.subList(0,parts.size()-1)),parts.getLast()));
        }
        return List.copyOf(result);
    }
    static ModelProgram compile(String kind,String body){
        if(!executable(kind))throw ApiError.invalid("model-kind");
        var spec=BpmnReviewFeedback.parse(JSON,ProductModel.normalize(kind,body));
        var fields=kind.equals("TABLE")?strings(spec.path("fields")):List.of("state","event");
        var p=new ModelProgram(fields,spec.path("initial").asText(null),cases(spec.get("rows")),cases(spec.get("examples")));
        var outputs=new HashMap<List<String>,String>();
        p.rows.forEach(row->outputs.put(row.input,row.output));
        for(var example:p.examples)
            if(!example.output.equals(outputs.get(example.input)))throw ApiError.invalid("model-example-mismatch");
        return p;
    }
    String apply(List<String> input){
        return rows.stream().filter(r->r.input.equals(input)).findFirst().orElseThrow(()->ApiError.invalid("model-value")).output;
    }
    static Result run(ProductGraphStore.Frame f,String head,String key,JsonNode input,String language){
        if(!head.equals(f.head()))throw RunStore.conflict();
        var n=f.nodes().stream().filter(v->v.key().equals(key)).findFirst()
            .orElseThrow(()->ApiError.invalid("model-kind"));
        if(f.stale().containsKey(key))throw ApiError.invalid("model-stale");
        String kind=n.kind(),body=n.body();
        if(!n.source().equals("Model")){
            if(!n.source().endsWith("/requirements")||!n.kind().equals("CRITERION"))throw ApiError.invalid("model-kind");
            var facts=ModelFacts.parse(n.kind(),BpmnReviewFeedback.parse(JSON,n.body()).path("statement").asText());
            if(facts==null||!facts.has("rule"))throw ApiError.invalid("model-kind");
            kind=facts.path("rule").asText();body=TeamObjectMemory.canonical(facts.path("spec"));
        }
        var p=compile(kind,body);
        String output=p.apply(strings(input));
        var files=ModelSources.generate(p,n.source().equals("Model")?key:"rule:"+n.id(),Workflow.hash(body),language);
        var hashes=new TreeMap<String,String>();
        files.forEach((name,text)->hashes.put(name,Workflow.hash(text)));
        return new Result(head,key,n.sha(),output,p.rows.size(),p.examples.size(),files,hashes);
    }
}
