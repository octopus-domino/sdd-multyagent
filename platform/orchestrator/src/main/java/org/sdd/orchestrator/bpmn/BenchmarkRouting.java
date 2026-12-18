package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.bpmn.BpmnProductService.ModelPin;

/** Versioned, operator-supplied offline results. No live telemetry can switch an active draft. */
public final class BenchmarkRouting {
    private BenchmarkRouting(){}
    public record Sample(String source,String profile,String revision,String sha256,int passed,
                         int tokens,int millis,int memoryMiB){}
    public record Trial(String suite,int cases,int minimumPassed,int memoryMiB,int maxMillis,List<Sample> samples){
        public Trial {samples=List.copyOf(samples);}
        Sample choose(Map<String,ModelPin> pins,boolean mcp){
            return samples.stream().filter(s->s.passed()>=minimumPassed&&s.memoryMiB()<=memoryMiB&&s.millis()<=maxMillis)
                .filter(s->!mcp||s.revision().startsWith("codex-cli-"))
                .filter(s->pins==null||new ModelPin(s.profile(),s.revision(),s.sha256()).equals(pins.get(s.source())))
                .min(Comparator.comparingInt(Sample::passed).reversed().thenComparingInt(Sample::tokens)
                    .thenComparingInt(Sample::millis).thenComparingInt(Sample::memoryMiB).thenComparing(Sample::source))
                .orElse(null);
        }
    }
    private static void require(boolean ok){if(!ok)throw ApiError.invalid("bpmn-benchmark-invalid");}
    private static int number(JsonNode node,String key,int min,int max){
        require(node.path(key).isInt());
        int v=node.path(key).asInt();require(v>=min&&v<=max);return v;
    }
    static Map<String,Trial> parse(JsonNode values){
        if(values.isMissingNode())return Map.of();
        require(values.isObject()&&values.size()<=48);
        var result=new TreeMap<String,Trial>();
        for(var item:values.properties()){
            String[] k=item.getKey().split("/",-1);
            require(k.length==2&&BpmnProductOperations.artifactTypes().contains(k[0])&&Set.of("STANDARD","MEDIUM","HIGH").contains(k[1]));
            var v=item.getValue();
            require(v.isObject());
            Input.only((ObjectNode)v,"suite","cases","minimumPassed","memoryMiB","maxMillis","samples");
            int cases=number(v,"cases",1,1000000);
            String suite=Input.text(v,"suite",64);
            require(suite.matches("[a-f0-9]{64}"));
            var samples=new ArrayList<Sample>();
            var seen=new HashSet<String>();
            var rows=v.path("samples");
            require(rows.isArray()&&rows.size()>=2&&rows.size()<=8);
            for(var row:rows){
                require(row.isObject());
                Input.only((ObjectNode)row,"source","profile","revision","sha256","passed","tokens","millis","memoryMiB");
                String source=Input.text(row,"source",32);
                require(BpmnCollectiveReview.AGENTS.contains(source)&&seen.add(source));
                var pin=new ModelPin(Input.text(row,"profile",128),Input.text(row,"revision",128),Input.text(row,"sha256",64));
                samples.add(new Sample(source,pin.profile(),pin.revision(),pin.sha256(),number(row,"passed",0,cases),
                    number(row,"tokens",1,Integer.MAX_VALUE),number(row,"millis",1,Integer.MAX_VALUE),
                    number(row,"memoryMiB",0,1000000)));
            }
            var trial=new Trial(suite,cases,number(v,"minimumPassed",1,cases),number(v,"memoryMiB",0,1000000),
                number(v,"maxMillis",1,Integer.MAX_VALUE),samples);
            require(trial.choose(null,false)!=null);
            result.put(item.getKey(),trial);
        }
        return Map.copyOf(result);
    }
}
