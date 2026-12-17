package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import javax.lang.model.SourceVersion;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Compile one complete Spring transport contract or leave every operation to the author.
 * No external references, free-form descriptions, business logic or security defaults. */
final class OpenApiSources {
    static final String PATH="src/main/java/sdd/contract/GeneratedApi.java";
    private static final ObjectMapper STRICT=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> VERBS=Set.of("get","post","put","patch","delete");
    private static final Set<String> RESERVED=Set.of("record","yield","var","sealed","permits","wait","getClass","notify","notifyAll",
        "equals","toString","hashCode","clone","finalize","java","org","GeneratedApi","String","Object","Void","Override");
    private static final String REF="#/components/schemas/";
    private final JsonNode api;
    private final SortedMap<String,String> records=new TreeMap<>();
    private final Set<String> pending=new TreeSet<>(),operations=new TreeSet<>();
    private final StringBuilder methods=new StringBuilder();
    private OpenApiSources(JsonNode api){this.api=api;}
    private static void require(boolean valid){if(!valid)throw new IllegalArgumentException();}
    private static String identifier(String s){
        require(s.matches("[A-Za-z][A-Za-z0-9_]{0,62}")&&!SourceVersion.isKeyword(s)&&!RESERVED.contains(s));
        return s;
    }
    private static List<String> keys(JsonNode node){
        var names=new TreeSet<String>();node.fieldNames().forEachRemaining(names::add);return List.copyOf(names);
    }
    private String type(JsonNode s,int depth){
        require(depth<=8&&s.isObject());
        for(String key:List.of("allOf","anyOf","oneOf","not","discriminator","additionalProperties","readOnly","writeOnly"))
            require(!s.has(key));
        if(s.has("$ref")){
            String ref=s.path("$ref").asText();
            require(s.size()==1&&ref.startsWith(REF));
            String name=identifier(ref.substring(REF.length()));
            if(!records.containsKey(name))pending.add(name);
            return name;
        }
        String format=s.path("format").asText();
        return switch(s.path("type").asText()){
            case "string"->"java.lang.String";
            case "integer"->switch(format){
                case "int32"->"java.lang.Integer";case "int64"->"java.lang.Long";case ""->"java.math.BigInteger";
                default->throw new IllegalArgumentException();
            };
            case "number"->"java.math.BigDecimal";
            case "boolean"->"java.lang.Boolean";
            case "array"->"java.util.List<"+type(s.path("items"),depth+1)+">";
            default->throw new IllegalArgumentException();
        };
    }
    private String body(JsonNode message){
        var content=message.path("content");
        require(!message.has("$ref")&&content.size()==1&&content.has("application/json"));
        return type(content.path("application/json").path("schema"),0);
    }
    private void operation(String route,String verb,JsonNode op){
        String name=identifier(op.path("operationId").asText());
        require(operations.add(name)&&!op.has("servers")&&!op.has("callbacks"));
        var args=new ArrayList<String>();
        var params=new HashSet<String>();
        var paths=new HashSet<String>();
        for(var p:op.path("parameters")){
            String arg=identifier(p.path("name").asText());
            require(params.add(arg)&&!p.has("style")&&!p.has("explode")&&!p.has("allowReserved"));
            boolean required=p.path("required").asBoolean();
            String annotation=switch(p.path("in").asText()){
                case "path"->{require(required&&paths.add(arg));yield "PathVariable";}
                case "query"->"RequestParam";
                case "header"->"RequestHeader";
                default->throw new IllegalArgumentException();
            };
            String t=type(p.path("schema"),0);
            require(t.startsWith("java.")&&!t.startsWith("java.util."));
            args.add("@org.springframework.web.bind.annotation."+annotation+"(name=\""+arg+"\", required="+required+") "+t+" "+arg);
        }
        for(String path:paths){require(route.contains("{"+path+"}"));}
        String literal=route;
        for(String path:paths)literal=literal.replace("{"+path+"}","x");
        require(literal.matches("/[A-Za-z0-9_./-]*")&&!literal.contains("..")&&!literal.contains("//"));
        if(op.has("requestBody")){
            require(!params.contains("body")&&!verb.equals("get")&&!verb.equals("delete"));
            var request=op.path("requestBody");
            args.add("@org.springframework.web.bind.annotation.RequestBody(required="+request.path("required").asBoolean()+") "+body(request)+" body");
        }
        String response=null;
        for(String code:keys(op.path("responses"))){
            require(code.matches("[1-5][0-9]{2}|default"));
            if(!code.startsWith("2"))continue;
            var res=op.path("responses").path(code);
            require(!res.has("$ref"));
            String t=res.has("content")?body(res):"java.lang.Void";
            require(response==null||response.equals(t));response=t;
        }
        require(response!=null);
        methods.append("\n    /** ").append(verb.toUpperCase(Locale.ROOT)).append(" ").append(route).append(" */\n")
            .append("    @org.springframework.web.bind.annotation.RequestMapping(path=\"").append(route)
            .append("\", method=org.springframework.web.bind.annotation.RequestMethod.").append(verb.toUpperCase(Locale.ROOT)).append(")\n")
            .append("    org.springframework.http.ResponseEntity<").append(response).append("> ").append(name)
            .append("(").append(String.join(",\n            ",args)).append(");\n");
    }
    private String compile(){
        require(api.path("openapi").asText().matches("3[.]0[.][0-9]+")&&api.path("paths").isObject());
        for(String route:keys(api.path("paths"))){
            var entry=api.path("paths").path(route);
            require(route.length()<=200&&entry.isObject());
            for(String verb:keys(entry)){
                if(Set.of("summary","description").contains(verb))continue;
                require(VERBS.contains(verb));
                operation(route,verb,entry.path(verb));
            }
        }
        require(!operations.isEmpty());
        while(!pending.isEmpty()){
            String name=pending.iterator().next();pending.remove(name);
            if(records.containsKey(name))continue;
            var schema=api.path("components").path("schemas").path(name);
            var fields=schema.path("properties");
            require("object".equals(schema.path("type").asText())&&fields.isObject()&&fields.size()<=100&&
                !schema.has("oneOf")&&!schema.has("allOf")&&!schema.has("anyOf")&&!schema.has("discriminator")&&
                (!schema.has("additionalProperties")||schema.path("additionalProperties").isBoolean()&&!schema.path("additionalProperties").asBoolean()));
            var columns=new ArrayList<String>();
            for(String key:keys(fields))columns.add(type(fields.path(key),0)+" "+identifier(key));
            for(var key:schema.path("required"))require(fields.has(key.asText()));
            records.put(name,"    record "+name+"("+String.join(", ",columns)+") {}\n");
        }
        var result="package sdd.contract;\n\n/** HTTP transport types. Implement this interface in a REST controller. */\n"+
            "public interface GeneratedApi {\n"+String.join("",records.values())+methods+"}\n";
        require(Input.utf8Bytes(result)<=24576);
        return result;
    }
    record Source(String java,ObjectNode node){}
    static Optional<Source> generate(ObjectMapper json,JsonNode deps){
        try{
            var nodes=new HashMap<String,JsonNode>();
            JsonNode contract=null;
            for(var doc:deps){
                if("api".equals(doc.path("stepId").asText())){require(contract==null);contract=doc;}
                for(var n:doc.path("nodes"))require(nodes.putIfAbsent(n.path("id").asText(),n)==null);
            }
            if(contract==null||"NONE".equals(contract.path("apiChange").asText()))return Optional.empty();
            var compiler=new OpenApiSources(STRICT.readTree(contract.at("/files/openapi.json").asText()));
            String java=compiler.compile();
            var links=new TreeSet<String>();
            var ids=new TreeSet<String>();
            for(var n:contract.path("nodes")){
                if(!"INTERFACE".equals(n.path("kind").asText()))continue;
                require(ids.add(n.path("operationId").asText()));
                var queue=new ArrayDeque<JsonNode>();
                var seen=new HashSet<String>();
                queue.add(n);
                boolean linked=false;
                while(!queue.isEmpty()){
                    var current=queue.remove();
                    String id=current.path("id").asText();
                    if(!seen.add(id))continue;
                    if("REQUIREMENT".equals(current.path("kind").asText())){links.add(id);linked=true;continue;}
                    for(var ref:current.path("links"))if(nodes.containsKey(ref.asText()))queue.add(nodes.get(ref.asText()));
                }
                require(linked);
            }
            require(ids.equals(compiler.operations)&&links.size()<=20);
            String key="IMPL_API_"+Workflow.hash(java).substring(0,16).toUpperCase(Locale.ROOT);
            require(!nodes.containsKey(key));
            var node=json.createObjectNode().put("id",key).put("kind","IMPLEMENTATION").put("file",PATH).put("title","Типы данных и REST-интерфейс");
            node.set("links",json.valueToTree(links));
            node.put("statement",ModelFacts.render("IMPLEMENTATION",json.createObjectNode().put("unit","sdd.contract.GeneratedApi")
                .put("responsibility","Сигнатуры операций и типы обмена по принятому OpenAPI").put("check","Реализация интерфейса и контрактные тесты HTTP")));
            return Optional.of(new Source(java,node));
        }catch(java.io.IOException|IllegalArgumentException|ApiError unsupported){return Optional.empty();}
    }
}
