package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Pure projections of an approved model. No database calls, execution or publication. */
final class DomainCompiler {
    record Bundle(String head,Map<String,String> files,Map<String,String> hashes,List<String> warnings,List<String> sources){}
    private static final ObjectMapper JSON=new ObjectMapper();
    static final Map<String,String> SQL=Map.of("string","text","number","numeric","integer","bigint","boolean","boolean");
    private static final Map<String,String> JAVA=Map.of("string","String","number","java.math.BigDecimal","integer","Long","boolean","Boolean");
    final Map<String,Map<String,JsonNode>> tables=new TreeMap<>();
    private final Map<String,String> files=new TreeMap<>();
    final List<String> warnings=new ArrayList<>(),sources=new ArrayList<>();
    private final List<JsonNode> operations=new ArrayList<>();
    private final Set<String> seen=new HashSet<>();
    boolean invalid;
    DomainCompiler(){}
    static String quote(String value){return "\""+value+"\"";}
    private void error(String reason){invalid=true;warnings.add(reason);}
    private static boolean reserved(String s){
        return javax.lang.model.SourceVersion.isKeyword(s)||Set.of("getClass","wait","notify","notifyAll","hashCode","toString","clone",
            "java","finalize","record","yield","var","sealed","permits","constructor","prototype").contains(s);
    }
    void add(ObjectLedger.Entry e){
        if(!"product".equals(e.stage())||!Set.of("API","DATA","CONSTRAINT").contains(e.kind()))return;
        int split=e.body().indexOf('\n');
        if(split<0||!e.body().startsWith("MODEL/1 ",split+1)){
            warnings.add(e.id()+" · исходный текст не использован при генерации");return;
        }
        JsonNode fact;
        try{
            fact=BpmnReviewFeedback.parse(JSON,e.body().substring(split+9));
            ModelFacts.render(e.kind(),fact);
        }catch(org.sdd.common.ApiError malformed){error(e.id()+" · проверьте структуру полей");return;}
        sources.add(e.id());
        if(e.kind().equals("CONSTRAINT")){
            var checks=BoundaryChecks.generate(e.id(),fact);
            if(checks.isEmpty())warnings.add(e.id()+" · граница не является поддерживаемым десятичным числом");
            else files.putAll(checks);
            return;
        }
        if(e.kind().equals("API")){
            if(!seen.add("op:"+fact.path("operation"))||!seen.add("path:"+fact.path("method")+":"+fact.path("path")))
                error(e.id()+" · повтор операции или маршрута");
            operations.add(fact);return;
        }
        String entity=fact.path("entity").asText(),field=fact.path("field").asText();
        if(reserved(field)||reserved(entity)||Set.of("oid","tableoid","xmin","xmax","cmin","cmax","ctid").contains(field)){
            error(e.id()+" · зарезервированное имя");return;
        }
        var table=tables.computeIfAbsent(entity,k->new TreeMap<>());
        if(table.putIfAbsent(field,fact)!=null)error(e.id()+" · повтор поля");
        if(tables.size()>128)error("Поддерживается до 128 сущностей");
        if(table.size()>128)error(entity+" · более 128 полей");
    }
    private void entity(String name,Map<String,JsonNode> table,ObjectNode schema){
        var ddl=new StringJoiner(",\n  ","CREATE TABLE "+quote(name)+" (\n  ","\n);\n");
        var components=new StringJoiner(", ");
        var assignments=new StringJoiner(", ");
        var columns=new StringJoiner(", ");
        var parameters=new StringJoiner(", ");
        var keys=new ArrayList<String>();
        var missing=new StringBuilder();
        var props=schema.put("type","object").put("additionalProperties",false).putObject("properties");
        var required=JSON.createArrayNode();
        var sample=JSON.createObjectNode();
        for(var item:table.entrySet()){
            String field=item.getKey(),type=item.getValue().path("type").asText();
            boolean key=item.getValue().path("key").asBoolean(),mandatory=item.getValue().path("required").asBoolean();
            props.putObject(field).put("type",type);
            if(type.equals("integer"))props.withObject("/"+field).put("format","int64");
            if(mandatory){
                required.add(field);
                missing.append("    java.util.Objects.requireNonNull(").append(field).append(", ").append(quote(field)).append(");\n");
            }
            switch(type){
                case "string"->sample.put(field,"value");
                case "boolean"->sample.put(field,true);
                default->sample.put(field,1);
            }
            if(key)keys.add(field);else assignments.add(quote(field)+" = ?");
            ddl.add(quote(field)+" "+SQL.get(type)+(key?" PRIMARY KEY":mandatory?" NOT NULL":""));
            columns.add(quote(field));parameters.add("?");
            components.add(JAVA.get(type)+" "+field);
        }
        if(!required.isEmpty())schema.set("required",required);
        if(keys.size()>1){error(name+" · несколько первичных ключей");return;}
        String dto=name+"Dto";
        files.put(dto+".java","public record "+dto+"("+components+") {\n  public "+dto+" {\n"+missing+"  }\n}\n");
        files.put(name+".sql",ddl.toString());
        if(keys.isEmpty())warnings.add(name+" · нет ключа, CRUD не сформирован");
        else{
            String where=" WHERE "+quote(keys.getFirst())+" = ?",from=" FROM "+quote(name);
            var queries=JSON.createObjectNode().put("create","INSERT INTO "+quote(name)+" ("+columns+") VALUES ("+parameters+")")
                .put("read","SELECT "+columns+from+where).put("delete","DELETE"+from+where);
            if(assignments.length()>0)queries.put("update","UPDATE "+quote(name)+" SET "+assignments+where);
            else warnings.add(name+" · кроме ключа нет изменяемых полей");
            files.put(name+".crud.json",queries.toPrettyString());
        }
        String script="""
            import test from 'node:test';
            import assert from 'node:assert/strict';
            const schema = %s;
            const sample = %s;
            function valid(row) {
              return (schema.required || []).every(k => Object.hasOwn(row,k)) &&
                Object.entries(row).every(([k,v]) => {
                  if (!Object.hasOwn(schema.properties,k)) return false;
                  const t = schema.properties[k].type;
                  if (t === 'integer') return Number.isSafeInteger(v);
                  return t === 'number' ? Number.isFinite(v) : typeof v === t;
                });
            }
            test('required and unknown fields', () => {
              assert.ok(valid(sample));
              assert.ok(!valid({...sample, '$unknown': 1}));
              for (const k of Object.keys(sample)) {
                const copy = {...sample};
                delete copy[k];
                assert.equal(valid(copy), !(schema.required || []).includes(k));
                for (const invalid of [null, {}, []]) assert.ok(!valid({...sample,[k]:invalid}));
                if (schema.properties[k].type === 'integer') assert.ok(!valid({...sample,[k]:0.5}));
              }
            });
            """.formatted(schema,sample);
        files.put(name+".contract.test.mjs",script);
    }
    private void operation(JsonNode op,ObjectNode paths){
        String method=op.path("method").asText().toLowerCase(Locale.ROOT);
        String path=op.path("path").asText(),status=op.path("status").asText();
        ObjectNode route=paths.has(path)?(ObjectNode)paths.get(path):paths.putObject(path);
        var operation=route.putObject(method).put("operationId",op.path("operation").asText());
        operation.put("description",op.path("description").asText()).putArray("tags").add("Product");
        var auth=operation.putArray("security");
        if("bearer".equals(op.path("access").asText()))auth.addObject().putArray("bearerAuth");
        var responses=operation.putObject("responses");
        responses.putObject("default").put("description","Ошибка операции");
        var response=responses.putObject(status).put("description","HTTP "+status);
        for(String direction:List.of("request","response")){
            String name=op.path(direction).asText();
            if(name.equals("-"))continue;
            if(!tables.containsKey(name)){error(path+" · нет типа "+name+" в доступном срезе");continue;}
            var part=direction.equals("request")?operation.putObject("requestBody").put("required",true):response;
            part.putObject("content").putObject("application/json").putObject("schema").put("$ref","#/components/schemas/"+name);
        }
    }
    static Bundle compile(String head,List<ObjectLedger.Entry> rows){
        var compiler=new DomainCompiler();
        rows.stream().sorted(Comparator.comparing(ObjectLedger.Entry::id)).forEach(compiler::add);
        var spec=JSON.createObjectNode().put("openapi","3.0.3");
        spec.putObject("info").put("title","Product API").put("version","1.0."+Workflow.hash(TeamObjectMemory.canonical(JSON.valueToTree(List.of(compiler.tables,compiler.operations)))).substring(0,12));
        ((ObjectNode)spec.get("info")).put("description","Операции согласованной модели продукта");
        spec.putArray("servers").addObject().put("url","/");
        spec.putArray("tags").addObject().put("name","Product").put("description","Операции продукта");
        var paths=spec.putObject("paths");
        var schemas=spec.putObject("components").putObject("schemas");
        if(compiler.operations.stream().anyMatch(op->op.path("access").asText().equals("bearer")))
            spec.withObject("/components").putObject("securitySchemes").putObject("bearerAuth").put("type","http").put("scheme","bearer");
        if(!compiler.invalid){
            compiler.tables.forEach((name,fields)->compiler.entity(name,fields,schemas.putObject(name)));
            compiler.operations.forEach(op->compiler.operation(op,paths));
            if(!compiler.invalid&&!compiler.operations.isEmpty()){
                var client=DomainClient.module(compiler.operations,schemas);
                if(client==null)compiler.error("Путь API содержит неоднозначные сегменты");
                else compiler.files.put("client.mjs",client);
            }
        }
        if(!compiler.tables.isEmpty()||!compiler.operations.isEmpty())compiler.files.put("openapi.json",spec.toPrettyString());
        if(compiler.files.values().stream().mapToLong(Input::utf8Bytes).sum()>2_000_000)compiler.error("Разделите набор на меньшие модели");
        if(compiler.invalid)compiler.files.clear();
        var hashes=new TreeMap<String,String>();
        compiler.files.forEach((file,text)->hashes.put(file,Workflow.hash(text)));
        return new Bundle(head,compiler.files,hashes,compiler.warnings,compiler.sources);
    }
    static Bundle from(ProductGraphStore.Frame frame,String head){
        if(!head.equals(frame.head()))throw RunStore.conflict();
        var rows=new ArrayList<ObjectLedger.Entry>();
        for(var n:frame.nodes())if(n.source().equals("Model")&&!frame.stale().containsKey(n.key()))
            rows.add(new ObjectLedger.Entry("product",n.version(),n.key(),n.kind(),n.title().replace('\n',' ')+"\n"+n.body(),n.sha(),List.of()));
        return compile(head,rows);
    }
}
