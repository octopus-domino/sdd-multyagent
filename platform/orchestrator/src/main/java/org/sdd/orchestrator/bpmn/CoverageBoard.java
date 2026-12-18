package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;

/** A persisted checklist separate from the published artifact. A link is not a test result. */
final class CoverageBoard {
    private CoverageBoard(){}
    private static void valid(boolean ok){AssemblyFormat.require(ok,"plan");}
    static void accept(ObjectNode draft,ObjectNode batch,boolean patch,String stage){
        var rows=batch.remove("planRows");
        if(rows==null)return;
        valid(!patch&&rows.isArray()&&!rows.isEmpty());
        var board=draft.withObject("/coveragePlan");
        for(var row:rows){
            valid(row.isArray()&&row.size()==4);
            for(var v:row)valid(v.isTextual()&&!v.asText().isBlank()&&v.asText().length()<=100&&
                v.asText().chars().noneMatch(Character::isISOControl));
            String id=row.get(0).asText(),ref=row.get(1).asText();
            valid(id.matches("[A-Z][A-Z0-9_]{2,63}")&&(ref.matches("[A-Z][A-Z0-9_]{2,63}")||
                ("requirements".equals(stage)&&ref.equals("-"))));
            valid(!board.has(id)||board.get(id).equals(row));
            board.set(id,row);
            valid(board.size()<=BpmnProductRuntimeSupport.MAX_NODES);
        }
    }
    static List<JsonNode> pending(JsonNode draft){
        var pending=new ArrayList<JsonNode>();
        for(var row:draft.path("coveragePlan")){
            var node=draft.path("nodes").path(row.get(0).asText());
            if(node.isMissingNode()){pending.add(row);continue;}
            if(!row.get(1).asText().equals("-")){
                boolean linked=false;
                for(var ref:node.path("links"))if(ref.equals(row.get(1)))linked=true;
                AssemblyFormat.require(linked,"coverage");
            }
            if(node.hasNonNull("file")){
                var file=node.path("file").asText();
                if(!draft.path("files").has(file)||draft.path("open").has(file))pending.add(row);
            }
        }
        return pending;
    }
    static void describe(ObjectNode out,JsonNode draft,String stage){
        var remaining=pending(draft);
        if(draft.has("coveragePlan")){
            out.put("planned",draft.path("coveragePlan").size()).put("outstanding",remaining.size());
            var todo=out.putArray("nextRows");
            remaining.stream().limit(8).forEach(todo::add);
        }
        if(!stage.equals("test-plan"))return;
        var counts=new TreeMap<String,Map<String,Integer>>();
        for(var n:draft.path("nodes")){
            if(!n.path("kind").asText().equals("SCENARIO"))continue;
            String level=level(n.path("id").asText());
            for(var ref:n.path("links"))counts.computeIfAbsent(ref.asText(),k->new TreeMap<>()).merge(level,1,Integer::sum);
        }
        var grid=out.putObject("byCriterion");
        counts.entrySet().stream().limit(24).forEach(e->{
            var row=grid.putObject(e.getKey());
            e.getValue().forEach((k,v)->row.put(k,v));
        });
        out.put("criteriaCount",counts.size());
        if(out.path("unlinked").asInt()==0&&remaining.isEmpty())
            out.put("check","Сверь границы, ошибки, варианты входов и каналы. Если ничего не упущено, заверши. Не придумывай случаи ради количества.");
    }
    static String level(String id){
        if(id.startsWith("SCN_UNIT_"))return id.contains("_REST_")?"adapter":"unit";
        if(id.startsWith("SCN_WEB_"))return "browser";
        return id.startsWith("SCN_E2E_")?"integration":"other";
    }
    /** Lossless matrix expansion. Values never become instructions, permissions or code. */
    static void expand(ObjectNode batch,String stage,boolean patch){
        JsonNode groups=batch.remove("caseGroups");
        if(groups==null)return;
        AssemblyFormat.require(!patch&&stage.equals("test-plan")&&groups.isArray()&&!groups.isEmpty()&&!batch.has("nodes"),"cases");
        var result=batch.putArray("nodes");
        for(var group:groups){
            AssemblyFormat.require(group.isArray()&&group.size()==3&&group.get(0).isTextual()&&group.get(1).isTextual()
                &&group.get(2).isArray()&&!group.get(2).isEmpty(),"cases");
            for(var row:group.get(2)){
                AssemblyFormat.require(row.isArray()&&row.size()==4&&result.size()<BpmnProductRuntimeSupport.MAX_NODES,"cases");
                for(var v:row)AssemblyFormat.require(v.isTextual()&&!v.asText().isBlank(),"cases");
                var node=result.addObject().put("id",row.get(0).asText()).put("title",row.get(1).asText()).put("kind","SCENARIO");
                node.putArray("links").add(group.get(0));
                var facts=node.putObject("facts").put("given",group.get(1).asText()).put("when",row.get(2).asText()).put("then",row.get(3).asText());
                ModelFacts.render("SCENARIO",facts);
            }
        }
    }
}
