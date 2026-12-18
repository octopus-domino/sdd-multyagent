package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.function.Function;
import org.sdd.common.ApiError;
import org.sdd.common.Input;

/** One sequential stream per leased draft. No partial object is visible to the renderer. */
final class BoundedBatches {
    private BoundedBatches(){}
    static final int LIMIT=3500;
    private static final String OPEN="pendingPiece";
    static boolean pending(ObjectNode state){return state.has(OPEN);}
    private static void check(boolean ok){
        if(!ok)throw ApiError.invalid("bpmn-assembly-object-piece");
    }
    static String cursor(ObjectNode state){
        var open=state.path(OPEN);
        return "piece.index="+open.path("parts").size();
    }
    static void configure(com.fasterxml.jackson.databind.ObjectMapper mapper,ObjectNode request,ObjectNode state,boolean smaller){
        if(!(request.at("/messages/0") instanceof ObjectNode system))return;
        int budget=smaller?1200:3000;
        if(request.has("max_tokens"))request.put("max_tokens",Math.min(budget,request.path("max_tokens").asInt()));
        String rule="""

            Лимит порции 3500 символов JSON с экранированием. Сохраняй несколько порций через stage_objects в одном вызове, в ответе только {"done":true} или {"done":false}. Если MCP недоступен, верни одну порцию с done.
            Для большой правки передавай after частями. Сначала {"piece":{"index":0,"file":"путь","before":"уникальный фрагмент","text":"начало","last":false}}. Далее только {"piece":{"index":1,"text":"продолжение","last":true}}. Увеличивай index на 1. Для любого другого объекта (включая JSON, facts, replacements) без file и before передавай в text части одной строки JSON порции без done, next и piece. Не повторяй начало. До last=true не смешивай с другими изменениями.
            """;
        if(smaller)rule+=" После превышения длины передавай до 900 символов текста за раз.";
        system.put("content",system.path("content").asText().replace("до 9000 символов","до 3500 символов")
            .replace("16000 символов","3500 символов")+rule);
        if(pending(state)){
            var open=state.path(OPEN);
            var parts=open.path("parts");
            String tail=parts.path(parts.size()-1).asText();
            int start=Math.max(0,tail.length()-240);
            if(Character.isLowSurrogate(tail.charAt(start)))start++;
            var user=(ObjectNode)request.at("/messages/1");
            var resume=state.objectNode().put("index",parts.size()).put("tail",tail.substring(start))
                .put("mode",open.has("file")?"after":"batch");
            if(open.has("file"))resume.set("file",open.get("file"));
            var packet=(ObjectNode)BpmnReviewFeedback.parse(mapper,user.path("content").asText());
            packet.remove("completionRequest");
            packet.set("continuePiece",resume);
            packet.withObject("/objectTask").put("goal","Продолжи только continuePiece с указанного index. tail уже сохранён.");
            user.put("content",packet.toString());
        }
    }

    /** Bound escaped JSON, leaving supplementary characters intact. */
    static List<String> split(String text){return split(text,LIMIT-100);}
    private static List<String> split(String text,int budget){
        List<String> parts=new ArrayList<>();
        int start=0,used=0;
        for(int i=0;i<text.length();){
            int cp=text.codePointAt(i);
            check(cp<0xd800||cp>0xdfff);
            int size=cp<32?6:cp=='"'||cp=='\\'?2:Character.charCount(cp);
            if(used+size>budget){
                parts.add(text.substring(start,i));start=i;used=0;
            }
            used+=size;i+=Character.charCount(cp);
        }
        if(start<text.length())parts.add(text.substring(start));
        return parts;
    }
    static ObjectNode receive(ObjectNode state,ObjectNode batch,Function<String,ObjectNode> parse){
        if(!batch.has("piece")){
            check(!pending(state)||batch.isEmpty());
            if(batch.isEmpty()||batch.toString().length()<=LIMIT)return batch;
            // Compatible final answers can contain many operations or one oversized value.
            // Feed them through the same bounded receiver, with no extra model round trip.
            var parts=split(batch.toString());
            ObjectNode completed=null;
            for(int i=0;i<parts.size();i++){
                var frame=state.objectNode().put("index",i).put("text",parts.get(i)).put("last",i+1==parts.size());
                completed=append(state,frame,parse);
            }
            return completed;
        }
        check(batch.size()==1&&batch.get("piece") instanceof ObjectNode);
        var frame=(ObjectNode)batch.get("piece");
        if(frame.toString().length()+10<=LIMIT)return append(state,frame,parse);
        // Keep the external index stable even when one logical piece spans multiple internal frames.
        check(frame.path("last").isBoolean()&&frame.path("text").isTextual());
        var text=frame.get("text").textValue();
        check(!text.isEmpty());
        var header=frame.deepCopy().put("text","");
        int budget=LIMIT-10-header.toString().length();
        AssemblyFormat.require(budget>=12,"longpiece");
        var parts=split(text,Math.min(LIMIT-100,budget));
        var scratch=state.objectNode();
        if(pending(state))scratch.set(OPEN,state.get(OPEN).deepCopy());
        int index=scratch.path(OPEN).path("parts").size();
        ObjectNode result=null;
        for(int i=0;i<parts.size();i++){
            var row=i==0?header:state.objectNode().put("index",index+i);
            row.put("text",parts.get(i)).put("last",i+1==parts.size()&&frame.get("last").asBoolean());
            result=append(scratch,row,parse);
        }
        if(result==null){
            var saved=(ObjectNode)scratch.get(OPEN);
            var chunks=saved.withArray("parts");
            while(chunks.size()>index)chunks.remove(chunks.size()-1);
            chunks.add(text);
            state.set(OPEN,saved);
        }else state.remove(OPEN);
        return result;
    }
    private static ObjectNode append(ObjectNode state,ObjectNode frame,Function<String,ObjectNode> parse){
        if(frame.path("index").isTextual()&&frame.path("index").asText().matches("0|[1-9][0-9]{0,5}"))
            frame.put("index",Integer.parseInt(frame.path("index").asText()));
        check(frame.toString().length()+10<=LIMIT&&frame.path("index").isInt()&&frame.path("last").isBoolean()
            &&frame.path("text").isTextual()&&!frame.path("text").asText().isEmpty());
        int index=frame.get("index").intValue();
        check(index==state.path(OPEN).path("parts").size()&&index<8192);
        var open=state.withObject("/"+OPEN);
        if(frame.has("file")){
            check(index==0&&frame.size()==5&&frame.get("file").isTextual()&&frame.path("before").isTextual());
            open.set("file",frame.get("file"));open.set("before",frame.get("before"));
        }else check(frame.size()==3);
        String text=frame.get("text").textValue();
        check(!Character.isLowSurrogate(text.charAt(0))&&!Character.isHighSurrogate(text.charAt(text.length()-1)));
        int size=open.path("size").asInt()+text.length();
        check(size<=BpmnProductRuntimeSupport.ARTIFACT_LIMIT);
        open.put("size",size);
        var parts=open.withArray("parts");
        parts.add(text);
        if(!frame.get("last").asBoolean())return null;
        var joined=new StringBuilder(size);
        for(var part:parts)joined.append(part.textValue());
        String complete=joined.toString();
        Input.rejectKeyMaterial(complete);
        ObjectNode result;
        if(open.has("file")){
            result=state.objectNode();
            var edit=result.putArray("textEdits").addObject().put("after",complete);
            edit.set("file",open.get("file"));edit.set("before",open.get("before"));
        }else result=parse.apply(complete);
        check(result!=null&&!result.isEmpty()&&!result.has("piece")&&!result.has("next")&&!result.has("done"));
        state.remove(OPEN);
        return result;
    }
}
