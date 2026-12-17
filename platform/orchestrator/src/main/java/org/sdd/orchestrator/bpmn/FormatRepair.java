package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.*;
import java.util.function.Function;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Repair syntax only. A second call sees no keys, values, evidence, prompts or tools. */
final class FormatRepair {
    private FormatRepair(){}
    private static final ObjectMapper STRICT=new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern TOKEN=Pattern.compile("\"(?:[^\"\\\\]++|\\\\.)*+\"|-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|true|false|null|[\\[\\]{},:]|\\s+");
    private static boolean valid(String text,boolean trailing){
        try{
            var reader=STRICT.reader();
            if(trailing)reader=reader.with(com.fasterxml.jackson.core.json.JsonReadFeature.ALLOW_TRAILING_COMMA);
            return reader.readTree(text).isObject();
        }catch(java.io.IOException e){return false;}
    }
    static String normalize(String raw,Function<String,String> fix){
        String text=raw.strip();
        if(text.startsWith("\uFEFF"))text=text.substring(1).strip();
        var fence=Pattern.compile("(?s)\\x60{3}(?:json)?\\s+(.*?)\\s+\\x60{3}").matcher(text);
        if(fence.matches())text=fence.group(1).strip();
        if(!text.startsWith("{")||!text.endsWith("}"))return raw;
        if(valid(text,false))return text;
        var tokens=new ArrayList<String>();
        var mask=new StringBuilder();
        var matcher=TOKEN.matcher(text);
        int pos=0;
        while(matcher.find()){
            if(matcher.start()!=pos)return raw;
            if(pos>0&&Character.isDigit(text.charAt(pos-1))&&Character.isDigit(text.charAt(pos)))return raw;
            pos=matcher.end();
            String t=matcher.group();
            if(t.isBlank())continue;
            tokens.add(t);
            mask.append(t.startsWith("\"")?'S':t.length()==1&&"[]{},:".contains(t)?t.charAt(0):'V');
        }
        if(pos!=text.length())return raw;
        if(valid(text,true)){
            var out=new StringBuilder();
            for(int i=0;i<tokens.size();i++)
                if(!tokens.get(i).equals(",")||!"}]".contains(tokens.get(i+1)))out.append(tokens.get(i));
            return out.toString();
        }
        if(mask.length()>800||!Pattern.compile("[SV}\\]](?:[SV{\\[])").matcher(mask).find())return raw;
        String answer=fix.apply(mask.toString()).strip();
        if(answer.length()<=mask.length()||answer.length()>mask.length()+4)return raw;
        var out=new StringBuilder();
        int i=0;
        for(char c:answer.toCharArray()){
            if(i<tokens.size()&&mask.charAt(i)==c)out.append(tokens.get(i++));
            else if(c==','||c==':')out.append(c);
            else return raw;
        }
        return i==tokens.size()&&out.length()<=16000&&valid(out.toString(),false)?out.toString():raw;
    }
    /** Only explicit issue IDs can bind a check. Never derive a verdict or identity from row order. */
    static String checks(String raw,List<BpmnCollectiveReview.Issue> expected){
        if(expected.isEmpty()||!valid(raw,false))return raw;
        try{
            var answer=(ObjectNode)STRICT.readTree(raw);
            var original=answer.path("checks");
            var rows=STRICT.createArrayNode();
            if(original.isArray())rows.addAll((com.fasterxml.jackson.databind.node.ArrayNode)original);
            else if(original.isObject()){
                if(original.path("id").isTextual()||original.path("issueId").isTextual())rows.add(original);
                else{
                    var fields=original.fields();
                    while(fields.hasNext()){
                        var pair=fields.next();
                        if(!(pair.getValue() instanceof ObjectNode item)||item.has("id")||item.has("issueId"))return raw;
                        rows.add(item.put("id",pair.getKey()));
                    }
                }
            }else return raw;
            var ids=new HashMap<String,String>();
            for(var issue:expected)if(ids.put(issue.id(),issue.target())!=null)return raw;
            boolean changed=!original.isArray();
            for(var row:rows){
                if(!(row instanceof ObjectNode item))return raw;
                if(item.has("issueId")){
                    if(item.has("id"))return raw;
                    item.set("id",item.remove("issueId"));
                    changed=true;
                }
                String id=item.path("id").textValue();
                if(id==null||!ids.containsKey(id))return raw;
                if(item.has("target")){
                    if(!ids.get(id).equals(item.path("target").textValue()))return raw;
                    item.remove("target");
                    changed=true;
                }
                String status=item.path("status").textValue();
                if(status==null||!status.strip().matches("[a-zA-Z]+"))return raw;
                String normalized=status.strip().toUpperCase(Locale.ROOT);
                if(!Set.of("OPEN","VERIFIED").contains(normalized))return raw;
                if(!status.equals(normalized)){item.put("status",normalized);changed=true;}
                ids.remove(id);
            }
            if(!changed)return raw;
            answer.set("checks",rows);
            return answer.toString();
        }catch(java.io.IOException ex){return raw;}
    }
    // Each frame expects a key (K), colon (:), value (V), or separator (,).
    // normalize replays the original tokens and validates the whole document strictly.
    static String separators(String mask){
        var states=new ArrayDeque<Character>();
        var kinds=new ArrayDeque<Character>();
        var result=new StringBuilder();
        states.push('V');
        for(char token:mask.toCharArray()){
            char state=states.pop();
            if("SV{[".indexOf(token)>=0){
                if(state==','){
                    if(kinds.isEmpty())return mask;
                    result.append(',');
                    state=kinds.peek()=='{'?'K':'V';
                }
                if(state==':'){result.append(':');state='V';}
                if(state=='K'&&token!='S')return mask;
                states.push(state=='K'?':':',');
                if(token=='{'||token=='['){
                    kinds.push(token);
                    states.push(token=='{'?'K':'V');
                }
            }else if(token=='}'||token==']'){
                if(kinds.isEmpty()||kinds.pop()!=(token=='}'?'{':'['))return mask;
            }else if(token==':'&&state==':')states.push('V');
            else if(token==','&&state==','&&!kinds.isEmpty())states.push(kinds.peek()=='{'?'K':'V');
            else return mask;
            result.append(token);
        }
        return result.toString();
    }
    static String apply(AgentInference gateway,SharedStoryContext story,ObjectNode body,String raw,String role,
                        String stage,String revision,String pin,Map<String,Object> metrics){
        if(gateway!=null&&gateway.meter() instanceof RunPassport.Account a&&a.focused()){
            String local=normalize(raw,FormatRepair::separators);
            if(!raw.equals(local)){
                metrics.put("beforeFormatSha256",Workflow.hash(raw));
                metrics.put("localFormatRepair",true);
                return local;
            }
        }
        if(gateway==null||!AdaptiveContext.enabled(gateway,story)){
            // Legacy runs get local syntax repair only. No extra inference or policy mutation.
            String local=normalize(raw,mask->mask);
            if(!raw.equals(local))metrics.put("beforeFormatSha256",Workflow.hash(raw));
            return local;
        }
        String result=normalize(raw,mask->{
            gateway.budget(story,stage,false);
            var wire=gateway.mapper().createObjectNode().put("model",body.path("model").asText()).put("stream",false)
                .put("max_tokens",Math.min(1024,body.path("max_tokens").asInt()));
            var messages=wire.putArray("messages");
            messages.addObject().put("role","system").put("content","S = JSON string, V = scalar. Return only the same skeleton inserting missing commas or colons. Keep S and V literally. No tools.");
            messages.addObject().put("role","user").put("content",mask);
            var response=BpmnCapacity.inference(()->gateway.infer(wire,story,null,revision,pin,
                Map.of("inline",true,"route","REPAIR"),null,role,stage,"format.repair"));
            if(!Objects.equals(revision,response.headers().firstValue("X-Model-Revision").orElse(""))||
               !Objects.equals(pin,response.headers().firstValue("X-Model-Sha256").orElse("")))
                throw ApiError.unavailable("model-version-changed");
            var choice=response.body().path("choices").path(0);
            metrics.merge("repairCalls",1,(a,b)->(int)a+1);
            return "stop".equals(choice.path("finish_reason").asText())?choice.at("/message/content").asText(""):"";
        });
        if(!raw.equals(result))metrics.put("beforeFormatSha256",Workflow.hash(raw));
        return result;
    }
}
