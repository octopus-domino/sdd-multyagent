package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;

/** Only accepted batches enter the ledger. Imported material is never counted as a new transfer. */
final class ReworkTrace {
    private ReworkTrace(){}
    private static final String KEY="transferAudit";
    private static final List<String> FILE_KEYS=List.of("textEdits","replacements","files","sections","chunks");

    static void begin(ObjectNode state,int portions){
        if(state.get(KEY) instanceof ObjectNode saved){
            saved.put("restored",portions);
            return;
        }
        var audit=state.putObject(KEY).put("restored",portions).put("bytes",0L).put("batchCount",0);
        if(state.has("importedFrom"))audit.put("importedFrom",state.path("importedFrom").asText());
        audit.put("converted",state.path("converted").size()).put("fragments",state.path("fragments").size());
        audit.putObject("paths");
        var recovered=audit.putArray("recovered");
        var seen=new LinkedHashSet<String>();
        for(String key:List.of("textEdits","replacements","files","open","fragments"))
            state.path(key).fieldNames().forEachRemaining(seen::add);
        seen.forEach(recovered::add);
        var unfinished=audit.putArray("startedEarlier");
        state.path("open").fieldNames().forEachRemaining(unfinished::add);
        state.path("files").fieldNames().forEachRemaining(unfinished::add);
    }

    private static ObjectNode path(ObjectNode audit,String name,JsonNode base){
        var paths=(ObjectNode)audit.get("paths");
        if(!paths.has(name))paths.putObject(name).put("existing",base.has(name));
        return (ObjectNode)paths.get(name);
    }

    static void record(ObjectNode state,ObjectNode batch,JsonNode base){
        if(!(state.get(KEY) instanceof ObjectNode audit))return;
        var payload=batch.objectNode();
        for(String key:FILE_KEYS){
            var group=batch.path(key);
            if(group.isEmpty())continue;
            payload.set(key,group);
            if(key.equals("files")){
                group.fieldNames().forEachRemaining(name->path(audit,name,base).put("files",1));
                continue;
            }
            for(var item:group){
                String name=item.path("file").asText();
                var row=path(audit,name,base);
                row.put(key,row.path(key).asInt()+1);
                if(key.equals("chunks"))row.put("unfinished",!item.path("last").asBoolean());
                if(key.equals("textEdits")||key.equals("replacements")){
                    var ops=row.withArray("ops");
                    if(ops.size()>=128){row.put("more",true);continue;}
                    var op=ops.addObject();
                    if(key.equals("textEdits")){
                        String source=base.path(name).asText(),before=item.path("before").asText();
                        int at=source.indexOf(before);
                        op.put("offset",at).put("removed",before.length()).put("inserted",item.path("after").asText().length());
                    }else op.put("pointer",item.path("pointer").asText()).put("fromDraft",item.path("fromDraft").asBoolean());
                }
            }
        }
        if(!payload.isEmpty()){
            audit.put("bytes",audit.path("bytes").asLong()+Input.utf8Bytes(payload.toString()));
            audit.put("batchCount",audit.path("batchCount").asInt()+1);
        }
        for(String key:List.of("nodes","fields"))if(batch.has(key))
            audit.put(key,audit.path(key).asInt()+batch.path(key).size());
    }

    static ObjectNode technical(ObjectMapper mapper,TechnicalRepair.Plan repair,String content,int bytes){
        var out=mapper.createObjectNode();
        var paths=out.putObject("paths");
        int count=0;
        for(var item:repair.edits())if(item.target().startsWith("FILE:")){
            String name=item.target().substring(5);
            if(!paths.has(name))paths.putObject(name).put("existing",true);
            ((ObjectNode)paths.get(name)).withArray("ops").addObject().put("fix",item.path());
            count++;
        }
        int total=repair.edits().size();
        if(count==total&&total>0){
            var files=BpmnReviewFeedback.parse(mapper,content).path("files");
            var equivalent=mapper.createObjectNode();
            var values=equivalent.putObject("files");
            paths.fieldNames().forEachRemaining(name->values.set(name,files.path(name)));
            out.put("equivalent",Input.utf8Bytes(equivalent.toString()));
        }
        return out.put("technical",true).put("restored",0).put("issues",total).put("delivered",total)
            .put("answered",total).put("nodes",total-count).put("edits",count).put("full",0).put("created",0).put("bytes",bytes);
    }

    static ObjectNode snapshot(ObjectNode state,JsonNode files,int total){
        var audit=state.path(KEY);
        var out=audit instanceof ObjectNode obj?obj.deepCopy():state.objectNode();
        out.put("issues",total).put("answered",state.path("resolutions").size());
        out.put("pending",DraftMigration.missing(state).size());
        var equivalent=state.objectNode();
        var values=equivalent.putObject("files");
        int full=0,created=0,edits=0,open=0;
        for(var e:out.withObject("/paths").properties()){
            var row=e.getValue();
            if(row.has("textEdits")){
                var offsets=new TreeMap<Integer,JsonNode>();
                state.path("textEdits").path(e.getKey()).fields().forEachRemaining(r->offsets.put(Integer.valueOf(r.getKey()),r.getValue()));
                var positions=new HashMap<Integer,Integer>();
                int shift=0;
                for(var range:offsets.entrySet()){
                    positions.put(range.getKey(),range.getKey()+shift);
                    shift+=range.getValue().path("after").asText().length()-range.getValue().path("before").asText().length();
                }
                for(var op:row.path("ops"))if(op.has("offset")){
                    Integer start=positions.get(op.path("offset").asInt());
                    if(start!=null)((ObjectNode)op).put("newOffset",start.intValue());
                }
            }
            edits+=row.path("textEdits").asInt()+row.path("replacements").asInt();
            if(row.path("unfinished").asBoolean()||!files.has(e.getKey())){open++;continue;}
            if(!row.path("existing").asBoolean())created++;
            else if(row.has("files")||row.has("chunks")||row.has("sections"))full++;
            values.set(e.getKey(),files.get(e.getKey()));
        }
        out.put("full",full).put("created",created).put("edits",edits).put("open",open);
        boolean partial=false;
        for(var path:out.path("startedEarlier"))if(values.has(path.asText()))partial=true;
        if(open==0&&!values.isEmpty()&&!partial)
            out.put("equivalent",Input.utf8Bytes(equivalent.toString()));
        return out;
    }
}
