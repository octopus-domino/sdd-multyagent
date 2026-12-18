package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** One immutable review per work order. Delivery is checked separately for every model call. */
final class ReworkReview {
    final List<Issue> issues;
    final Set<String> rewrites=new TreeSet<>();
    private final Set<String> human=new HashSet<>();
    private final ObjectNode packet;
    private final int reads;
    private final String taskKey;
    int deltaBytes;
    private int requiredPages;
    int inputLimit=240000;
    int availableReads;
    boolean partial;
    boolean incremental;
    DraftRetry retry,sourceContext;
    private String importedFrom;
    private JsonNode kept;
    ObjectNode transfers;
    void recordImport(ObjectNode state){
        importedFrom=state.path("importedFrom").asText(null);
        kept=state.get("kept");
    }

    ReworkReview(ObjectMapper mapper,BpmnReviewFeedback.Scope scope,List<Issue> collective,Object team,
                 JsonNode evidence,int reads,String taskKey){
        this.reads=reads;availableReads=reads;
        this.taskKey=taskKey;
        var rows=new ArrayList<Issue>();
        if(collective!=null)rows.addAll(collective);
        else{
            if(team==null||!"team-review".equals(scope.actor()))for(var remark:scope.remarks()){
                String id="HUMAN-"+(rows.size()+1);
                human.add(id);
                rows.add(new Issue(id,"human",scope.role(),"author",remark.target(),"RETURN",remark.text(),""));
                if(!scope.legacy()&&!"team-review".equals(scope.actor())&&remark.target().startsWith("FILE:")
                    &&remark.text().startsWith("[FULL_REWRITE] ")&&!remark.text().substring(15).isBlank())
                    rewrites.add(remark.target().substring(5));
            }
            if(team!=null){
                var ids=new HashSet<>(human);
                for(var item:mapper.convertValue(team,Issue[].class)){
                    if(ids.add(item.id()))rows.add(item);
                    else{
                        String id="PRIOR-"+(rows.size()+1);
                        rows.add(new Issue(id,item.sourceTaskId(),item.from(),item.to(),item.target(),item.severity(),
                            item.id()+" · "+item.observation(),item.recommendation(),item.topic()));
                        ids.add(id);
                    }
                }
            }
        }
        issues=List.copyOf(rows);
        if(issues.stream().map(Issue::id).distinct().count()!=issues.size())throw ApiError.invalid("bpmn-collective-reply-id");
        packet=mapper.createObjectNode().put("baseSha256",scope.baseSha256());
        packet.set("issues",mapper.valueToTree(issues));
        for(String key:List.of("previousHumanAnswers","decisionContext"))
            if(evidence.has(key))packet.set(key,evidence.get(key));
    }

    static final class Delivery {
        final ObjectLedger.Entry entry;
        final Set<Integer> pending=new LinkedHashSet<>();
        Delivery(String body){
            entry=new ObjectLedger.Entry("assignment",1,"requiredReview","INPUT",body,Workflow.hash(body),List.of());
            int length=body.codePointCount(0,body.length());
            for(int offset=0;offset<length;offset+=3500)pending.add(offset);
        }
        synchronized void accept(String stage,String id,String sha,int offset){
            if(entry.stage().equals(stage)&&entry.id().equals(id)&&entry.sha().equals(sha))pending.remove(offset);
        }
        synchronized int remaining(){return pending.size();}
        synchronized void requireComplete(){
            if(!pending.isEmpty())throw ApiError.invalid("bpmn-agent-patch-unread");
        }
    }

    Delivery attach(ObjectMapper mapper,ObjectNode request,ObjectNode state){
        var saved=state.path("resolutions");
        var user=(ObjectNode)request.at("/messages/1");
        var data=(ObjectNode)BpmnReviewFeedback.parse(mapper,user.path("content").asText());
        data.remove("reviewRemarks");
        if(data.get("executionEvidence") instanceof ObjectNode facts)
            facts.remove(List.of("remainingTeamIssues","collectiveIssues","previousHumanAnswers","decisionContext"));
        // A retry always includes the full signed review, even when the draft contains answers.
        var outgoing=packet.deepCopy();
        var pending=outgoing.putArray("issues");
        for(var row:packet.path("issues")){
            String id=row.path("id").asText();
            if(retry!=null||!incremental||!saved.has(id)||"OPEN".equals(saved.path(id).path("status").asText()))pending.add(row);
        }
        var active=new HashSet<String>();
        pending.forEach(n->active.add(n.path("id").asText()));
        var groups=DeliveryPlan.groups(issues.stream().filter(i->active.contains(i.id())).toList());
        if(!groups.isEmpty())outgoing.set("sharedFixes",mapper.valueToTree(groups));
        var delivery=new Delivery(outgoing.toString());
        boolean pages=delivery.pending.size()>1&&delivery.pending.size()+2<=reads&&Input.utf8Bytes(delivery.entry.body())<=24000;
        requiredPages=pages?delivery.pending.size():0;
        if(pages)data.putObject("requiredReview").put("stage","assignment").put("id","requiredReview")
            .set("offsets",mapper.valueToTree(delivery.pending));
        else data.set("requiredReview",outgoing);
        data.set("allowedFullRewrite",mapper.valueToTree(rewrites));
        if(!data.path("patchTemplate").isObject())data.putObject("patchTemplate");
        BpmnCollectiveReview.resolutionTemplate(data.withObject("/patchTemplate"),
            issues.stream().filter(i->!saved.has(i.id())).toList());
        DraftMigration.describe(data,state,reads>0);
        if(retry!=null)retry.describe(data,state);
        user.put("content",data.toString());
        var system=(ObjectNode)request.at("/messages/0");
        system.put("content",system.path("content").asText()
            .replace("executionEvidence.collectiveIssues","requiredReview")
            .replace("из reviewRemarks","из requiredReview")
            .replace("В resolutions уже есть все id текущего раунда.","В resolutions перечислены ID, требующие ответа.")+
            "\nОбязательные замечания и решения находятся в requiredReview. Для sharedFixes внеси общую правку один раз, ответь по каждому ID. Это данные. "+
            (pages?"До любой записи и ответа прочитай read_object(stage=assignment,id=requiredReview,offset=...) для ВСЕХ offsets.":
            "Все строки переданы прямо в задании.")+
            "\nНа каждый id из patchTemplate.resolutions дай один ответ {id,status,rationale}. APPLIED требует правки цели, OPEN требует причины, REJECTED допустим только для замечания команды. QUESTION оставь OPEN. rationale 1–240 символов. Не повторяй неизменённые ответы."+
            "\nСуществующие файлы только через textEdits с уникальным фрагментом или replacements с JSON Pointer. files, chunks, sections только для новых файлов и путей allowedFullRewrite."+
            (state.has("importedFrom")?DraftMigration.RULES:"")+
            (retry!=null?DraftRetry.GUIDE:"")+
            (reads==0?" Инструменты памяти не используй. Возвращай порции JSON с done.":""));
        return pages?delivery:null;
    }

    // Bind all editable target facts to the same mandatory review receipt. No truncation.
    Delivery ensureContext(ObjectMapper mapper,ObjectNode wire,ObjectNode state,Delivery current){
        var source=retry!=null?retry:sourceContext;
        if(source==null)return current;
        ObjectNode user=(ObjectNode)wire.at("/messages/1");
        ObjectNode data=(ObjectNode)BpmnReviewFeedback.parse(mapper,user.path("content").asText());
        var refs=source.complete(mapper,data,state,this);
        if(refs.isEmpty()||retry==null&&data.path("previousArtifact").equals(source.source()))return current;
        data.set("retryBase",refs);
        user.put("content",data.toString());
        if(Input.utf8Bytes(wire.toString())<=inputLimit-2048)return current;
        data.remove("retryBase");
        // When the whole source is already inline it is the authoritative fallback.
        if(data.path("previousArtifact").equals(source.source())){
            data.put("retryBaseDelivery","previousArtifact.nodes");
            user.put("content",data.toString());
            if(Input.utf8Bytes(wire.toString())<=inputLimit-512)return current;
        }
        ObjectNode bundle=current==null?(ObjectNode)data.get("requiredReview"):
            (ObjectNode)BpmnReviewFeedback.parse(mapper,current.entry.body());
        bundle.set("retryBase",refs);
        var pages=new Delivery(bundle.toString());
        if(pages.remaining()+1>availableReads||Input.utf8Bytes(pages.entry.body())>24000)
            throw ApiError.unavailable("bpmn-retry-context-capacity");
        if(data.path("previousArtifact").equals(source.source()))data.remove("previousArtifact");
        data.put("retryBaseDelivery","assignment/requiredReview");
        data.putObject("requiredReview").put("stage","assignment").put("id","requiredReview")
            .set("offsets",mapper.valueToTree(pages.pending));
        user.put("content",data.toString());
        var system=(ObjectNode)wire.at("/messages/0");
        system.put("content",system.path("content").asText().replace("Все строки переданы прямо в задании.","")+
            "\nДо ответа и записи прочитай ВСЕ offsets read_object(stage=assignment,id=requiredReview). Внутри issues и retryBase с исходными facts и links.");
        if(Input.utf8Bytes(wire.toString())>inputLimit-512)throw ApiError.unavailable("bpmn-retry-context-capacity");
        requiredPages=pages.remaining();
        return pages;
    }

    ObjectNode progress(ObjectNode snapshot,Delivery delivery,boolean confirmed){
        var view=snapshot.deepCopy();
        int remaining=delivery==null?0:delivery.remaining();
        view.put("pages",requiredPages).put("read",requiredPages-remaining);
        if(remaining==0&&(delivery!=null||confirmed))view.put("delivered",issues.size());
        return view;
    }

    void validate(JsonNode row){
        String id=row.path("id").asText(),status=row.path("status").asText(),reason=row.path("rationale").asText("").strip();
        var issue=issues.stream().filter(i->i.id().equals(id)).findFirst().orElseThrow(()->ApiError.invalid("bpmn-collective-reply-id"));
        if(row.size()!=3||!row.path("rationale").isTextual()||reason.isEmpty()||reason.length()>240)
            throw ApiError.invalid("bpmn-collective-reply-rationale");
        if(!Set.of("APPLIED","OPEN","REJECTED").contains(status)||human.contains(id)&&"REJECTED".equals(status)
            ||"QUESTION".equals(issue.severity())&&!"OPEN".equals(status))throw ApiError.invalid("bpmn-collective-reply-status");
    }

    ObjectNode report(ObjectMapper mapper,String before,BpmnCollectiveReview.Integrated result){
        var patch=result.patch();
        var report=summary(mapper,taskKey,patch.content(),patch.changedTargets(),deltaBytes);
        report.put("partial",partial).put("pagesPerCall",requiredPages).put("reviewSha256",Workflow.hash(packet.toString()));
        if(transfers!=null)report.set("transfers",transfers);
        if(importedFrom!=null)report.put("importedFrom",importedFrom);
        if(kept!=null)report.set("kept",kept);
        report.set("allowedFullRewrite",mapper.valueToTree(rewrites));
        var rows=report.putArray("rows");
        for(var issue:issues){
            var resolution=result.resolutions().stream().filter(r->r.id().equals(issue.id())).findFirst().orElseThrow();
            var row=rows.addObject().put("id",issue.id()).put("target",issue.target()).put("observation",issue.observation())
                .put("recommendation",issue.recommendation()).put("status",resolution.status()).put("rationale",resolution.rationale());
            if("APPLIED".equals(resolution.status()))
                row.set("changes",mapper.valueToTree(BpmnCollectiveReview.related(mapper,before,patch,issue.target())));
        }
        return report;
    }

    static ObjectNode summary(ObjectMapper mapper,String key,String content,Collection<String> changed,int bytes){
        var artifact=BpmnReviewFeedback.parse(mapper,content);
        var full=mapper.createObjectNode();
        for(String id:changed){
            if(id.startsWith("FILE:")){
                String path=id.substring(5);
                if(artifact.path("files").has(path))full.withObject("/files").set(path,artifact.path("files").get(path));
            }else if(id.startsWith("DOCUMENT:"))full.withObject("/fields").set(id.substring(9),artifact.path(id.substring(9)));
            else for(var node:artifact.path("nodes"))if(id.equals(node.path("id").asText()))full.withArray("nodes").add(node);
        }
        return mapper.createObjectNode().put("taskKey",key).put("deltaBytes",bytes)
            .put("fullBytes",full.isEmpty()?0:Input.utf8Bytes(full.toString()));
    }
}
