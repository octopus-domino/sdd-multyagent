package org.sdd.orchestrator.bpmn;
import org.sdd.common.Input;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** Only accepted, pinned inputs. No generated row represents proof that a test ran. */
final class DerivedArtifacts {
    private DerivedArtifacts(){}
    record Output(String content,Map<String,Object> receipt){}
    /** Direct traceability within this snapshot only. Missing links never imply a failed test. */
    static List<ObjectLedger.Entry> trace(ObjectMapper mapper,List<ObjectLedger.Entry> rows,String stage){
        var index=new TreeMap<String,ObjectLedger.Entry>();
        for(var e:rows)if("model".equals(e.stage())){
            int slash=e.id().indexOf('/');
            if(slash<1||index.putIfAbsent(e.id().substring(slash+1),e)!=null)return List.of();
        }
        if(index.size()<2||index.size()>256)return List.of();
        var reverse=new TreeMap<String,SortedSet<String>>();
        for(var e:index.values())for(String id:e.links())if(index.containsKey(id))
            reverse.computeIfAbsent(id,k->new TreeSet<>()).add(e.id());
        if(reverse.isEmpty())return List.of();
        var report=mapper.createObjectNode().put("stage",stage).put("scope","visible links only, not execution evidence");
        var table=report.putArray("objects");
        var sources=new ArrayList<String>();
        int version=1;
        for(var pair:index.entrySet()){
            var e=pair.getValue();
            sources.add(e.id());
            version=Math.max(version,e.version());
            var row=table.addObject().put("id",e.id()).put("kind",e.kind()).put("revision",e.version()).put("sha256",e.sha());
            row.set("usedBy",mapper.valueToTree(reverse.getOrDefault(pair.getKey(),Collections.emptySortedSet())));
        }
        String body=report.toString();
        if(Input.utf8Bytes(body)>24000)return List.of();
        return List.of(new ObjectLedger.Entry("generated",version,"FILE:model/trace.json","SOURCE",body,Workflow.hash(body),List.copyOf(sources)));
    }

    static Output contracts(ObjectMapper mapper,JsonNode deps,List<ObjectNode> matrix,BpmnArtifactProtection.Locks locks){
        if(matrix.isEmpty()||!locks.fields().isEmpty()||!locks.nodes().isEmpty())return null;
        var scenarios=new TreeMap<String,JsonNode>();
        var delegated=new TreeMap<String,String>();
        var ids=new HashSet<String>();
        JsonNode spec=null;
        for(var doc:deps){
            for(var node:doc.path("nodes")){
                String id=node.path("id").asText();
                if(id.isBlank()||!ids.add(id))return null;
                if("test-plan".equals(doc.path("stepId").asText())){
                    if(!"SCENARIO".equals(node.path("kind").asText()))return null;
                    var facts=ModelFacts.parse("SCENARIO",node.path("statement").asText());
                    if(facts==null||facts.path("given").asText().isBlank()||facts.path("when").asText().isBlank()||
                        facts.path("then").asText().isBlank())return null;
                    if(!node.hasNonNull("operationId")&&id.startsWith("SCN_WEB_")&&
                        facts.path("given").asText().contains("Chromium")&&!facts.path("then").asText().matches("(?is).*HTTP\\s+[1-5][0-9]{2}.*")){
                        delegated.put(id,"automated-tests:browser");continue;
                    }
                    if(!node.hasNonNull("operationId")&&id.startsWith("SCN_UNIT_")&&
                        facts.path("given").asText().startsWith("JUnit")&&!node.path("statement").asText().matches("(?is).*(MockMvc|HTTP|REST|(?:GET|POST|DELETE|PUT|PATCH) /).*")){
                        delegated.put(id,"code:unit");continue;
                    }
                    scenarios.put(id,node);
                }
            }
            if("api".equals(doc.path("stepId").asText())){
                if(spec!=null)return null;
                spec=BpmnReviewFeedback.parse(mapper,doc.at("/files/openapi.json").asText());
            }
        }
        if(spec==null||!spec.path("paths").isObject()||scenarios.isEmpty())return null;
        var expected=new TreeSet<String>();
        for(var paths=spec.path("paths").fields();paths.hasNext();){
            var route=paths.next();
            if(!route.getValue().isObject()||route.getValue().has("$ref"))return null;
            for(var item=route.getValue().fields();item.hasNext();){
                var op=item.next();
                if(!Set.of("get","post","put","delete","patch","options","head","trace").contains(op.getKey()))continue;
                var responses=op.getValue().path("responses");
                if(!responses.isObject()||responses.isEmpty()||op.getValue().has("callbacks"))return null;
                for(var codes=responses.fieldNames();codes.hasNext();){
                    String code=codes.next();
                    if(!code.matches("[1-5][0-9]{2}"))return null;
                    String key=op.getKey().toUpperCase(Locale.ROOT)+" "+route.getKey()+"|"+code;
                    expected.add("CT_AUTO_"+Workflow.hash(key).substring(0,20).toUpperCase(Locale.ROOT));
                }
            }
        }
        var doc=mapper.createObjectNode().put("schemaVersion","1.0").put("stepId","contract-tests")
            .put("title","Проверки ответов API").put("summary","Сценарии тест-плана и проверки структуры ответов по принятому OpenAPI. Выполнение проверок предстоит.")
            .put("apiChange","NONE");
        doc.putObject("files");
        var nodes=doc.putArray("nodes");
        var covered=new TreeSet<String>();
        for(var row:matrix){
            String key=row.path("id").asText();
            if(!expected.remove(key)||!ids.add(key)||row.path("links").isEmpty())return null;
            for(var link:row.path("links")){
                String id=link.asText();
                if(!scenarios.containsKey(id))return null;
                if(!covered.add(id)){
                    // A composite scenario may cover multiple statuses of the SAME operation.
                    String text=scenarios.get(id).path("statement").asText();
                    var routes=java.util.regex.Pattern.compile("(?:GET|POST|DELETE|PUT|PATCH|HEAD|TRACE|OPTIONS) /[A-Za-z0-9_./{}-]*")
                        .matcher(text).results().map(java.util.regex.MatchResult::group).distinct().toList();
                    if(routes.size()!=1)return null;
                    for(var candidate:matrix)for(var other:candidate.path("links"))
                        if(other.asText().equals(id)&&!candidate.path("title").asText().startsWith(routes.getFirst()+" · HTTP "))return null;
                }
            }
            nodes.add(row.deepCopy());
        }
        if(!expected.isEmpty()||!covered.equals(scenarios.keySet()))return null;
        for(var entry:scenarios.entrySet()){
            String id="CT_CASE_"+Workflow.hash(entry.getKey()).substring(0,20).toUpperCase(Locale.ROOT);
            if(!ids.add(id))return null;
            var scenario=entry.getValue();
            nodes.addObject().put("id",id).put("kind","CONTRACT_TEST").put("title",scenario.path("title").asText())
                .put("statement",scenario.path("statement").asText()).putArray("links").add(entry.getKey());
        }
        if(nodes.size()>BpmnProductRuntimeSupport.MAX_NODES||doc.toString().length()>BpmnProductRuntimeSupport.ARTIFACT_LIMIT)return null;
        String content=ModelResponseProcessor.artifact(mapper,doc.toString(),"contract-tests",locks);
        return new Output(content,Map.of("mode","CONTRACT_COMPILER","modelCalled",false,"sourceSha256",
            Workflow.hash(TeamObjectMemory.canonical(deps)),"generatedChecks",nodes.findValuesAsText("id"),"scenarios",covered,"otherChecks",delegated));
    }

    static Output normalize(ObjectMapper mapper,String base,String stage,List<Issue> issues,
                            BpmnReviewFeedback.Scope scope,BpmnArtifactProtection.Locks locks){
        if(issues==null||issues.isEmpty()||scope==null||scope.legacy())return null;
        var doc=BpmnReviewFeedback.parse(mapper,base);
        var patch=mapper.createObjectNode();
        var edits=patch.putArray("nodes");
        patch.putObject("fields");patch.putObject("files");
        var resolutions=patch.putArray("resolutions");
        var seen=new HashSet<String>();
        for(var issue:issues){
            if(!issue.topic().equals("SET_TITLE")||!"MINOR".equals(issue.severity())||!seen.add(issue.target())||
                locks.nodes().containsKey(issue.target()))return null;
            boolean found=false;
            for(var n:doc.path("nodes"))if(issue.target().equals(n.path("id").asText())){
                String old=n.path("title").asText(),title=old.strip().replaceAll(" +"," ");
                if(title.isBlank()||old.equals(title)||!issue.recommendation().equals(title))return null;
                edits.addObject().put("id",issue.target()).putObject("set").put("title",title);
                found=true;
            }
            if(!found)return null;
            resolutions.addObject().put("id",issue.id()).put("status","APPLIED").put("rationale","Нормализованы пробелы заголовка.");
        }
        try{
            var output=ModelResponseProcessor.patch(mapper,patch.toString(),base,scope,locks,stage,issues);
            var applied=output.patch();
            if(!CheckedRevision.matches(base,applied.content(),issues))return null;
            return new Output(applied.content(),Map.of("mode","COLLECTIVE_INTEGRATION","modelCalled",false,
                "resolutions",output.resolutions(),"baseSha256",scope.baseSha256(),"patchSha256",applied.patchSha256(),
                "changedTargets",applied.changedTargets(),"reviewerRole",scope.role(),"legacyRemarkScope",false));
        }catch(ApiError|ModelResponseProcessor.Rejected invalid){return null;}
    }
}
