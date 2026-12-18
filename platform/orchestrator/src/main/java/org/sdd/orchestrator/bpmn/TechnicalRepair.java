package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.Pattern;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;

/** Compile trusted validator locations into a closed set of edits. No model-supplied paths. */
final class TechnicalRepair {
    static final String ACTOR="artifact-validator";
    static final String FILE="openapi.json";
    static final String FORMAT="""
        Исправь только перечисленные дефекты. Ответ ровно {"fixes":[значения в порядке repairTargets]}.
        Для schema верни объект Schema Object, для example — само значение примера по заданной схеме,
        для строки исходника — одну исправленную строку без перевода строки, для поля — только новый текст.
        Не возвращай документ, пути, PATCH или пояснения. Сохрани условия и смысл. Не меняй контракт ради примера.
        """;
    record Edit(String target,String kind,String path,String rule,JsonNode input){}
    record Plan(String hash,List<Edit> edits,JsonNode definitions){
        boolean browser(){return !edits.isEmpty()&&edits.stream().allMatch(e->"UI-SUITE".equals(e.rule()));}
        boolean local(){return browser()&&edits.size()==1&&"flatten".equals(edits.getFirst().kind());}
        String feedback(ObjectMapper mapper,String source,String role){
            var root=mapper.createObjectNode().put("schemaVersion","sdd-review-1");
            var list=root.putArray("remarks");
            edits.stream().map(Edit::target).distinct().forEach(t->list.addObject().put("target",t)
                .put("text","Исправить технические ошибки проверенной редакции · "+hash));
            return BpmnReviewFeedback.bind(mapper,root.toString(),source,role,ACTOR);
        }
        String apply(ObjectMapper mapper,String original,String response,BpmnReviewFeedback.Scope scope,
                     BpmnArtifactProtection.Locks locks,String type){
            if(!Workflow.hash(original).equals(hash)||!scope.baseSha256().equals(hash))throw invalid();
            var reply=BpmnReviewFeedback.parse(mapper,response);
            JsonNode fixes=reply.path("fixes");
            if(reply.size()!=1||!fixes.isArray()||fixes.size()!=edits.size())throw invalid();
            var doc=BpmnReviewFeedback.parse(mapper,original);
            var delta=mapper.createObjectNode().put("schemaVersion",BpmnAgentPatch.VERSION).put("baseSha256",hash);
            delta.putObject("fields");
            var nodes=delta.putArray("nodes");
            var files=delta.putObject("files");
            Map<String,ObjectNode> changes=new LinkedHashMap<>();
            Map<String,JsonNode> examples=new HashMap<>();
            ObjectNode schemas=mapper.createObjectNode();
            if(browser()){
                if(!"automated-tests".equals(type))throw invalid();
                files.put(BrowserSuite.FILE,BrowserSuite.apply(doc.path("files").path(BrowserSuite.FILE).asText(),edits,fixes));
            }else for(int i=0;i<edits.size();i++){
                Edit e=edits.get(i);JsonNode v=fixes.get(i);
                switch(e.kind()){
                    case "example"->{
                        if(v.equals(e.input().path("value")))throw invalid();
                        examples.put(e.path(),v);
                    }
                    case "schema"->{
                        if(!v.isObject()||v.isEmpty()||!v.has("type")&&!v.has("allOf")&&!v.has("oneOf")&&!v.has("anyOf"))throw invalid();
                        schemas.set(e.path(),v);
                    }
                    case "line"->{
                        if(!v.isTextual()||v.asText().matches("(?s).*[\\r\\n].*"))throw invalid();
                        String name=e.target().substring(5);
                        String[] lines=files.path(name).asText(doc.path("files").path(name).asText()).split("\n",-1);
                        int idx=Integer.parseInt(e.path())-1;
                        lines[idx]=v.asText()+(lines[idx].endsWith("\r")?"\r":"");
                        files.put(name,String.join("\n",lines));
                    }
                    default->{
                        if(!v.isTextual()||v.asText().isBlank())throw invalid();
                        changes.computeIfAbsent(e.target(),k->nodes.addObject().put("id",k).putObject("set")).set(e.path(),v);
                    }
                }
            }
            if(!examples.isEmpty()||!schemas.isEmpty()){
                String raw=doc.path("files").path(FILE).asText();
                String updated=splice(mapper,raw,examples,schemas);
                var api=BpmnReviewFeedback.parse(mapper,updated);
                if(!schemas.isEmpty()&&!absent(api).isEmpty())throw invalid();
                files.put(FILE,updated);
            }
            var applied=BpmnAgentPatch.apply(mapper,original,delta.toString(),scope,locks,type);
            if(!scope.targets().equals(Set.copyOf(applied.changedTargets())))throw invalid();
            return applied.content();
        }
    }
    private static ApiError invalid(){return ApiError.invalid("bpmn-agent-patch-invalid");}
    private static final Pattern NODE=Pattern.compile("artifact-(\\d+)#/nodes/(\\d+)/(title|statement)");
    private static final Pattern REF=Pattern.compile("#/components/schemas/([A-Za-z0-9._-]{1,160})");
    private static Set<String> absent(JsonNode api){
        var missing=new TreeSet<String>();
        for(JsonNode ref:api.findValues("$ref")){
            var m=REF.matcher(ref.asText());
            if(m.matches()&&!api.path("components").path("schemas").has(m.group(1)))missing.add(m.group(1));
        }
        return missing;
    }
    static Plan plan(ObjectMapper mapper,String raw,JsonNode receipt,int index,BpmnArtifactProtection.Locks locks){
        try{
            String hash=Workflow.hash(raw);
            if(!hash.equals(receipt.path("artifactSha256").asText())||!"FAIL".equals(receipt.path("status").asText()))return null;
            var doc=BpmnReviewFeedback.parse(mapper,raw);
            var edits=new LinkedHashSet<Edit>();
            var lines=new TreeSet<Integer>();
            boolean refs=false;
            for(JsonNode check:receipt.path("checks")){
                String status=check.path("status").asText(),rule=check.path("ruleId").asText(),loc=check.path("location").asText();
                if(Set.of("WARN","PASS","NOT_APPLICABLE").contains(status))continue;
                if(!"FAIL".equals(status))return null;
                if("UI-SUITE".equals(rule)){
                    if(!"automated-tests".equals(doc.path("stepId").asText())||!"automated-tests".equals(loc)||
                        locks.fields().containsKey("files"))return null;
                    var fixes=BrowserSuite.edits(doc.path("files").path(BrowserSuite.FILE).asText());
                    if(fixes.isEmpty())return null;
                    edits.addAll(fixes);
                    continue;
                }
                var m=NODE.matcher(loc);
                if(m.matches()&&Set.of("SCHEMA-maxLength","SCHEMA-minLength").contains(rule)&&Integer.parseInt(m.group(1))==index){
                    JsonNode node=doc.path("nodes").path(Integer.parseInt(m.group(2)));
                    String id=node.path("id").asText();
                    if(id.isBlank()||locks.nodes().containsKey(id))return null;
                    edits.add(new Edit(id,"field",m.group(3),rule,node));
                    continue;
                }
                if(locks.fields().containsKey("files"))return null;
                if("api".equals(doc.path("stepId").asText())&&loc.matches("openapi[.]json:[0-9]+")){
                    if("invalid-ref".equals(rule))refs=true;
                    else if("oas3-valid-media-example".equals(rule))lines.add(Integer.parseInt(loc.substring(loc.indexOf(':')+1)));
                    else return null;
                }else if(Set.of("checkstyle","pmd","shellcheck").contains(check.path("validator").asText())&&loc.contains(":")){
                    String name=loc.substring(0,loc.lastIndexOf(':'));
                    if(!doc.path("files").has(name))return null;
                    int line=Integer.parseInt(loc.substring(loc.lastIndexOf(':')+1));
                    String[] source=doc.path("files").path(name).asText().split("\n",-1);
                    if(line<1||line>source.length)return null;
                    edits.add(new Edit("FILE:"+name,"line",""+line,rule,mapper.valueToTree(
                        Arrays.copyOfRange(source,Math.max(0,line-3),Math.min(source.length,line+2)))));
                }else return null;
            }
            ObjectNode defs=mapper.createObjectNode();
            if(refs||!lines.isEmpty()){
                JsonNode api=BpmnReviewFeedback.parse(mapper,doc.path("files").path(FILE).asText());
                if(refs){
                    var missing=absent(api);if(missing.isEmpty())return null;
                    defs.set("paths",api.path("paths"));
                    for(String name:missing)edits.add(new Edit("FILE:"+FILE,"schema",name,"invalid-ref",mapper.valueToTree("#/components/schemas/"+name)));
                }
                if(!lines.isEmpty()){
                    examples(mapper,api,"",1,lines,edits);
                    if(!lines.isEmpty())return null;
                }
                defs.set("schemas",api.path("components").path("schemas"));
            }
            if(edits.isEmpty()||edits.size()>20)return null;
            if(edits.stream().anyMatch(e->"UI-SUITE".equals(e.rule()))&&edits.stream().anyMatch(e->!"UI-SUITE".equals(e.rule())))return null;
            return new Plan(hash,List.copyOf(edits),defs);
        }catch(RuntimeException malformed){return null;}
    }
    // Spectral reads json.dumps(..., indent=2). Each child opens on the next line.
    private static int examples(ObjectMapper mapper,JsonNode node,String path,int line,Set<Integer> lines,Set<Edit> out){
        if(!node.isContainerNode()||node.isEmpty())return line;
        var it=node.isArray()?null:node.fields();
        for(int i=0;i<node.size();i++){
            var entry=it==null?null:it.next();
            String key=entry==null?""+i:entry.getKey();
            JsonNode child=entry==null?node.get(i):entry.getValue();
            String ptr=path+"/"+key.replace("~","~0").replace("/","~1");
            int start=++line;
            line=examples(mapper,child,ptr,line,lines,out);
            if(path.startsWith("/paths/")&&path.matches(".*/content/[^/]+")&&node.has("schema")){
                if(key.equals("example"))addExample(mapper,ptr,start,line,lines,out,node,child);
                if(key.equals("examples")&&child.isObject()){
                    int pos=start;
                    for(var row:child.properties()){
                        int end=examples(mapper,row.getValue(),"",pos+1,new HashSet<>(),new HashSet<>());
                        if(row.getValue().has("value"))addExample(mapper,ptr+"/"+row.getKey().replace("~","~0").replace("/","~1")+"/value",
                            pos+1,end,lines,out,node,row.getValue().get("value"));
                        pos=end;
                    }
                }
            }
        }
        return line+1;
    }
    private static void addExample(ObjectMapper mapper,String ptr,int start,int end,Set<Integer> lines,Set<Edit> out,JsonNode media,JsonNode value){
        if(lines.removeIf(n->n>=start&&n<=end)){
            var input=mapper.createObjectNode();input.set("schema",media.get("schema"));input.set("value",value);
            out.add(new Edit("FILE:"+FILE,"example",ptr,"oas3-valid-media-example",input));
        }
    }
    // Replace only selected source ranges, preserving all other literals including decimal precision.
    static String splice(ObjectMapper mapper,String raw,Map<String,JsonNode> replace,ObjectNode additions){
        var spec=BpmnReviewFeedback.parse(mapper,raw);
        String dest="/components/schemas";
        if(!additions.isEmpty()&&!spec.path("components").has("schemas")){
            additions=mapper.createObjectNode().set("schemas",additions);dest="/components";
            if(!spec.has("components")){additions=mapper.createObjectNode().set("components",additions);dest="";}
        }
        var result=new StringBuilder();int offset=0,applied=0;
        try(var parser=mapper.getFactory().createParser(raw)){
            while(parser.nextToken()!=null){
                if(parser.currentToken()==JsonToken.FIELD_NAME||parser.currentToken().isStructEnd())continue;
                String path=parser.getParsingContext().pathAsPointer().toString();
                if(replace.containsKey(path)){
                    int start=(int)parser.currentTokenLocation().getCharOffset();
                    parser.skipChildren();parser.finishToken();
                    result.append(raw,offset,start).append(replace.get(path));
                    offset=(int)parser.currentLocation().getCharOffset();applied++;
                }else if(path.equals(dest)&&!additions.isEmpty()&&parser.currentToken()==JsonToken.START_OBJECT){
                    int start=(int)parser.currentLocation().getCharOffset();
                    String text=additions.toString();
                    result.append(raw,offset,start).append(text,1,text.length()-1);
                    if(!spec.at(dest).isEmpty())result.append(',');
                    offset=start;additions=mapper.createObjectNode();
                }
            }
        }catch(java.io.IOException e){throw invalid();}
        if(applied!=replace.size()||!additions.isEmpty())throw invalid();
        return result.append(raw.substring(offset)).toString();
    }
}
