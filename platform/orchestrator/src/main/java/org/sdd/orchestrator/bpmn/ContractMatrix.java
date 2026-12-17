package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import java.util.regex.Pattern;
import org.sdd.orchestrator.Workflow;

/** Deterministic contract assertions, never execution evidence. Only accepted dependencies are read. */
final class ContractMatrix {
    private ContractMatrix(){}
    private static final Set<String> METHODS=Set.of("get","post","put","patch","delete","options","head","trace");
    private static JsonNode resolve(JsonNode api,JsonNode node){
        var seen=new HashSet<String>();
        while(node.has("$ref")){
            String ref=node.path("$ref").asText();
            if(!ref.startsWith("#/")||!seen.add(ref))return null;
            node=api.at(ref.substring(1));
        }
        return node.isObject()?node:null;
    }
    private static String formats(JsonNode api,JsonNode part){
        var result=new ArrayList<String>();
        part.path("content").fields().forEachRemaining(e->{
            var node=e.getValue().path("schema");
            var schema=resolve(api,node);
            var text=e.getKey();
            if(schema!=null){
                text+=" по схеме "+node.path("$ref").asText(schema.path("type").asText("OpenAPI"));
                if(schema.path("required").isArray())text+=", обязательные поля "+schema.path("required");
                if(schema.path("additionalProperties").isBoolean()&&!schema.path("additionalProperties").asBoolean())
                    text+=", без лишних полей";
            }
            result.add(text);
        });
        return String.join(" или ",result);
    }
    private static boolean contains(String text,String token){
        return !token.isBlank()&&Pattern.compile("(?<![\\p{L}\\p{N}_])"+Pattern.quote(token)+"(?![\\p{L}\\p{N}_/])").matcher(text).find();
    }
    private static boolean matches(String text,String route,String key,String status){
        if(!contains(text,route)&&!contains(text,key))return false;
        // A numeric operand, timeout or pixel width is not evidence of an HTTP status.
        return Pattern.compile("(?iu)(?:REST|HTTP(?:/\\d(?:[.]\\d)?)?|статус(?:ом|а)?|код(?:ом|а)?(?: ответа)?|ответ(?:ом|а)?)\\s*[:=–—-]?\\s*"+status+"(?![0-9])").matcher(text).find();
    }
    static List<ObjectNode> build(ObjectMapper mapper,JsonNode dependencies){
        JsonNode api=null,plan=null;
        for(var doc:dependencies){
            if("test-plan".equals(doc.path("stepId").asText()))plan=doc;
            if("api".equals(doc.path("stepId").asText())){
                try{api=mapper.readTree(doc.at("/files/openapi.json").asText());}
                catch(java.io.IOException malformed){return List.of();}
            }
        }
        if(plan==null||api==null||!api.path("paths").isObject())return List.of();
        var rows=new TreeMap<String,ObjectNode>();
        var operations=new HashSet<String>();
        for(var path:api.path("paths"))for(String method:METHODS){
            String key=path.path(method).path("operationId").asText();
            if(!key.isBlank())operations.add(key);
        }
        for(var paths=api.path("paths").fields();paths.hasNext();){
            var path=paths.next();
            for(var method:METHODS){
                var op=path.getValue().path(method);
                String route=method.toUpperCase(Locale.ROOT)+" "+path.getKey();
                String key=op.path("operationId").asText();
                var request=resolve(api,op.path("requestBody"));
                for(var responses=op.path("responses").fields();responses.hasNext();){
                    var response=responses.next();
                    String status=response.getKey();
                    var body=resolve(api,response.getValue());
                    if(body==null||!status.matches("[1-5][0-9]{2}"))continue;
                    var links=new TreeSet<String>();
                    for(var scenario:plan.path("nodes")){
                        if(!"SCENARIO".equals(scenario.path("kind").asText()))continue;
                        String text=scenario.path("operationId").asText()+" "+scenario.path("title").asText()+" "+scenario.path("statement").asText();
                        if(operations.stream().anyMatch(other->!other.equals(key)&&contains(text,other)))continue;
                        var facts=ModelFacts.parse("SCENARIO",scenario.path("statement").asText());
                        boolean explicit=facts!=null&&contains(facts.path("when").asText(),route)&&
                            facts.path("given").asText().contains("MockMvc")&&
                            facts.path("then").asText().matches("^(?:Каждый раз )?"+status+", JSON .*");
                        if(explicit||matches(text,route,key,status))links.add(scenario.path("id").asText());
                    }
                    if(links.isEmpty()||links.size()>20)continue;
                    String id="CT_AUTO_"+Workflow.hash(route+"|"+status).substring(0,20).toUpperCase(Locale.ROOT);
                    String title=route+" · HTTP "+status;
                    if(title.length()>200)title="Проверка ответа HTTP "+status;
                    String expected=formats(api,body);
                    var row=mapper.createObjectNode().put("id",id).put("kind","CONTRACT_TEST").put("title",title);
                    row.put("statement","Передать входные данные связанного сценария для "+route+
                        (request==null||request.path("content").isEmpty()?"":". Сверить вход с контрактом ("+formats(api,request)+"), сохранив намеренные нарушения")+
                        ". Проверить статус "+status+(expected.isEmpty()?". Сверить отсутствие описанного тела с контрактом.":
                        ". Сверить Content-Type и тело ответа ("+expected+"). Проверить типы и ограничения по принятому OpenAPI."));
                    links.forEach(row.putArray("links")::add);
                    rows.put(id,row);
                }
            }
        }
        return List.copyOf(rows.values());
    }
    static String merge(ObjectMapper mapper,String raw,List<ObjectNode> rows,Map<String,Object> metrics){
        if(rows.isEmpty())return raw;
        var doc=(ObjectNode)BpmnReviewFeedback.parse(mapper,raw);
        if(!doc.path("nodes").isArray()||doc.path("nodes").isEmpty())return raw;
        var existing=new HashSet<String>();
        doc.path("nodes").forEach(n->existing.add(n.path("id").asText()));
        var generated=new ArrayList<String>();
        for(var row:rows)if(existing.add(row.path("id").asText())){
            doc.withArray("nodes").add(row);
            generated.add(row.path("id").asText());
        }
        String result=doc.toString();
        if(result.length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)throw org.sdd.common.ApiError.invalid("bpmn-agent-assembled-artifact-limit");
        metrics.put("generatedChecks",generated);
        return result;
    }
}
