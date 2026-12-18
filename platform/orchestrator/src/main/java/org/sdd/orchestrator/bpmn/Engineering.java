package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;

/** Local engineering work. Derived material is part of the ordinary draft, never an approval. */
final class Engineering {
    private Engineering(){}
    record Seed(List<ObjectNode> nodes,Map<String,String> files,String mode){
        static final Seed EMPTY=new Seed(List.of(),Map.of(),"");
        void install(ObjectNode state){
            for(var n:nodes)state.withObject("/nodes").set(n.path("id").asText(),n.deepCopy());
            files.forEach(state.withObject("/files")::put);
            state.put("engineeringMode",mode);
        }
    }
    static Seed seed(ObjectMapper json,String stage,JsonNode deps){
        if("code".equals(stage))return OpenApiSources.generate(json,deps)
            .map(s->new Seed(List.of(s.node()),Map.of(OpenApiSources.PATH,s.java()),"SPRING_API")).orElse(Seed.EMPTY);
        if(!"runbook".equals(stage))return Seed.EMPTY;
        var rows=new ArrayList<ObjectNode>();
        var ids=new HashSet<String>();
        for(var d:deps)for(var n:d.path("nodes"))ids.add(n.path("id").asText());
        for(var d:deps)if("deployment".equals(d.path("stepId").asText()))for(var n:d.path("nodes")){
            if(!"DEPLOYMENT".equals(n.path("kind").asText()))continue;
            var f=ModelFacts.parse("DEPLOYMENT",n.path("statement").asText());
            String ref=n.path("id").asText();
            if(f==null||!ref.matches("[A-Z][A-Z0-9_]{2,63}")||!d.path("files").has(n.path("file").asText()))continue;
            String id="OPS_"+Workflow.hash(ref).substring(0,20).toUpperCase(Locale.ROOT);
            if(!ids.add(id)||rows.size()>=32)return Seed.EMPTY;
            var facts=json.createObjectNode().put("signal","Не пройдена проверка после поставки")
                .put("action",f.path("rollback").asText()).put("check",f.path("check").asText())
                .put("escalation","Если повторная проверка неуспешна, передать ответственному за поставку версию и результаты проверки.");
            try{
                String title="Восстановление · "+f.path("unit").asText()+" · "+f.path("environment").asText();
                if(title.length()>200)continue;
                var row=json.createObjectNode().put("id",id).put("kind","RUNBOOK").put("title",title)
                    .put("statement",ModelFacts.render("RUNBOOK",facts));
                row.putArray("links").add(ref);rows.add(row);
            }catch(ApiError unsupported){/* long or noncanonical text remains an author task */}
        }
        return rows.isEmpty()?Seed.EMPTY:new Seed(List.copyOf(rows),Map.of(),"OPERATIONS");
    }
    static String guide(String mode){
        return switch(mode){
            case "SPRING_API"->"В draft уже есть "+OpenApiSources.PATH+". Прочитай этот файл и реализуй sdd.contract.GeneratedApi через @RestController. Используй вложенные DTO. Не дублируй их и маршруты. Проверь ограничения, сериализацию, ошибки и безопасность по исходному OpenAPI.";
            case "OPERATIONS"->"В draft уже есть инструкции восстановления по принятой поставке. Прочитай их, дополни эксплуатационные сценарии запуска, наблюдения, диагностики и эскалации по проекту.";
            default->"";
        };
    }

    /** A complete PASS is necessary, but insufficient without an exact scenario-to-source mapping. */
    static DerivedArtifacts.Output quality(ObjectMapper json,JsonNode deps,JsonNode evidence,BpmnArtifactProtection.Locks locks){
        var report=EvidenceReport.build(json,"quality-review",deps,evidence);
        if(report==null||!report.path("sameSnapshot").asBoolean()||!report.path("missingStages").isEmpty()||
            report.path("handoffs").asInt()!=0||report.path("scenarios").asInt()==0||report.path("unconfirmed").asInt(-1)!=0)return null;
        var meta=evidence.at("/sandbox/_sdd");
        if(meta.path("nonPassingMethods").asInt(-1)!=0||meta.path("methodCount").asInt()<=0)return null;
        var doc=json.createObjectNode().put("schemaVersion","1.0").put("stepId","quality-review").put("apiChange","NONE")
            .put("title","Результаты проверок сборки").put("summary","Подтверждён запуск всех связанных сценариев. Вывод ограничен проверенной редакцией и составом тест-плана.");
        doc.putObject("files");var rows=doc.putArray("nodes");
        var ids=new TreeSet<String>();
        var impl=new TreeSet<String>();
        var sources=new TreeMap<String,Set<String>>();
        var scenarios=new TreeSet<String>();
        for(var d:deps){
            String stage=d.path("stepId").asText();
            if(Set.of("code","automated-tests").contains(stage)&&d.path("files").isEmpty())return null;
            if(Set.of("code","automated-tests").contains(stage))for(var file:d.path("files").properties())
                if(!Workflow.hash(file.getValue().asText()).equals(meta.at("/receipt/files").path(file.getKey()).asText()))return null;
            if(Set.of("code","automated-tests","test-plan").contains(stage)){
                String key=stage.equals("test-plan")?"planSha256":stage.equals("code")?"codeSha256":"testsSha256";
                if(!meta.path(key).asText().equals(Workflow.hash(d.toString())))return null;
            }
            for(var n:d.path("nodes")){
                String id=n.path("id").asText();
                if(!ids.add(id))return null;
                if(stage.equals("test-plan")&&"SCENARIO".equals(n.path("kind").asText()))scenarios.add(id);
                if(stage.equals("code")&&"IMPLEMENTATION".equals(n.path("kind").asText()))impl.add(id);
                if(!stage.equals("automated-tests")||!"AUTOTEST".equals(n.path("kind").asText()))continue;
                String file=n.path("file").asText();
                if(!d.path("files").has(file))return null;
                for(var link:n.path("links"))sources.computeIfAbsent(link.asText(),k->new TreeSet<>()).add(id);
            }
        }
        if(impl.isEmpty()||scenarios.isEmpty()||!scenarios.equals(sources.keySet())||scenarios.size()>BpmnProductRuntimeSupport.MAX_NODES)return null;
        for(String scenario:scenarios){
            if(!"PASS".equals(meta.path("caseExecution").path(scenario).asText())||sources.get(scenario).size()!=1)return null;
            String key="QA_"+Workflow.hash(scenario).substring(0,20).toUpperCase(Locale.ROOT);
            if(!ids.add(key))return null;
            var facts=json.createObjectNode().put("subject",scenario)
                .put("observation","Sandbox PASS · "+report.path("commit").asText()+" · "+meta.at("/receipt/receiptId").asText())
                .put("risk","Подтверждено выполнение связанной проверки. Полнота утверждений и ручные проверки требуют оценки согласующего.")
                .put("action","При изменении реализации, тестов или ожидания повторить проверку.");
            var row=rows.addObject().put("id",key).put("kind","REVIEW").put("title","Пройден сценарий "+scenario)
                .put("statement",ModelFacts.render("REVIEW",facts));
            row.putArray("links").add(scenario).add(sources.get(scenario).iterator().next());
        }
        // Keep implementation references separate. Do not assert which classes a test exercised.
        var list=new ArrayList<>(impl);
        for(int i=0;i<list.size();i+=20){
            String key="QA_BUILD_"+i;
            if(!ids.add(key)||rows.size()>=BpmnProductRuntimeSupport.MAX_NODES)return null;
            var f=json.createObjectNode().put("subject","Состав сборки").put("observation","Проверена сборка "+report.path("commit").asText())
                .put("risk","Связь с исходным файлом не подтверждает покрытие всех ветвей.").put("action","Сверить инструментальные показатели покрытия и ограничения проверки.");
            var row=rows.addObject().put("id",key).put("kind","REVIEW").put("title","Проверенная реализация").put("statement",ModelFacts.render("REVIEW",f));
            row.set("links",json.valueToTree(list.subList(i,Math.min(i+20,list.size()))));
        }
        if(Input.utf8Bytes(doc.toString())>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)return null;
        return new DerivedArtifacts.Output(ModelResponseProcessor.artifact(json,doc.toString(),"quality-review",locks),
            Map.of("mode","QUALITY_REPORT","modelCalled",false,"evidenceReport",report,"sourceSha256",Workflow.hash(TeamObjectMemory.canonical(deps))));
    }

    record Audit(int objects,int edges,int files,int javaFiles,int tests,int unresolved,int duplicateIds,int unboundFiles,
                 int cycles,Map<String,Integer> findings,List<String> examples,ModelExecution.Report model){}
    static Audit audit(ObjectMapper json,String content,List<String> dependencies){
        return audit(json,content,dependencies,null);
    }
    static Audit audit(ObjectMapper json,String content,List<String> dependencies,UUID run){
        var deps=json.createArrayNode();
        for(String raw:dependencies)deps.add(BpmnReviewFeedback.parse(json,raw));
        return audit(BpmnReviewFeedback.parse(json,content),deps,run);
    }
    static Audit audit(JsonNode doc,JsonNode deps){return audit(doc,deps,null);}
    private static Audit audit(JsonNode doc,JsonNode deps,UUID run){
        var known=new HashSet<String>();var counts=new TreeMap<String,Integer>();
        var examples=new ArrayList<String>();var owners=new HashSet<String>();
        for(var d:deps)for(var n:d.path("nodes"))known.add(n.path("id").asText());
        int edges=0,broken=0,duplicates=0,orphan=0,java=0,tests=0;
        String stage=doc.path("stepId").asText();
        if("code".equals(stage)){
            try{
                var units=DeveloperTests.collect(doc,deps,false);
                for(var entry:units.entrySet()){
                    var source=entry.getValue().path("source").asText();
                    tests+=JavaChecks.tests(source,DeveloperTests.target(entry.getKey()),null).size();
                    JavaChecks.inspect(source,counts);
                }
                for(String gap:DeveloperTests.missing(doc,DeveloperTests.requiredScenarios(deps))){
                    int separator=gap.indexOf(':');
                    counts.merge(gap.substring(0,separator),1,Integer::sum);
                    if(examples.size()<10)examples.add(gap.substring(separator+1));
                }
            }catch(ApiError|StackOverflowError bad){counts.merge("UNVERIFIED_JAVA",1,Integer::sum);}
        }
        var degree=new HashMap<String,Integer>();
        var reverse=new HashMap<String,List<String>>();
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            if(!known.add(id))duplicates++;
            degree.put(id,0);
        }
        for(var n:doc.path("nodes")){
            String id=n.path("id").asText();
            if(n.has("file"))owners.add(n.path("file").asText());
            for(var link:n.path("links")){
                String target=link.asText();edges++;
                if(!known.contains(target)){broken++;if(examples.size()<10)examples.add(id+" → "+target);}
                if(degree.containsKey(target)){
                    degree.merge(id,1,Integer::sum);
                    reverse.computeIfAbsent(target,k->new ArrayList<>()).add(id);
                }
            }
        }
        String target=switch(stage){
            case "requirements","code"->"REQUIREMENT";
            case "test-plan"->"CRITERION";
            case "automated-tests"->"SCENARIO";
            default->"";
        };
        if(!target.isEmpty()){
            String source=switch(stage){
                case "requirements"->"CRITERION";
                case "code"->"IMPLEMENTATION";
                case "test-plan"->"SCENARIO";
                default->"AUTOTEST";
            };
            var missing=new TreeSet<String>();
            for(var d:deps)for(var n:d.path("nodes"))if(target.equals(n.path("kind").asText()))missing.add(n.path("id").asText());
            for(var n:doc.path("nodes"))if(target.equals(n.path("kind").asText()))missing.add(n.path("id").asText());
            for(var n:doc.path("nodes"))if(source.equals(n.path("kind").asText()))
                for(var link:n.path("links"))missing.remove(link.asText());
            if(!missing.isEmpty())counts.put("UNCOVERED",missing.size());
            for(String id:missing)if(examples.size()<10)examples.add(id);
        }
        var frontier=new ArrayDeque<String>();
        degree.forEach((id,n)->{if(n==0)frontier.add(id);});
        while(!frontier.isEmpty()){
            String id=frontier.remove();degree.remove(id);
            for(String dependent:reverse.getOrDefault(id,List.of()))if(degree.merge(dependent,-1,Integer::sum)==0)frontier.add(dependent);
        }
        for(var file:doc.path("files").properties()){
            String path=file.getKey(),body=file.getValue().asText();
            if(!owners.contains(path)&&Set.of("code","deployment","automated-tests").contains(doc.path("stepId").asText()))orphan++;
            if(!path.endsWith(".java"))continue;
            java++;
            try{
                JavaChecks.inspect(body,counts);
                if(path.startsWith("src/test/java/"))tests+=JavaChecks.tests(body,DeveloperTests.target(path),null).size();
            }catch(ApiError|StackOverflowError bad){counts.merge("UNVERIFIED_JAVA",1,Integer::sum);}
        }
        return new Audit(doc.path("nodes").size(),edges,doc.path("files").size(),java,tests,broken,duplicates,orphan,degree.size(),counts,examples,ModelExecution.run(run,doc,deps));
    }
}
