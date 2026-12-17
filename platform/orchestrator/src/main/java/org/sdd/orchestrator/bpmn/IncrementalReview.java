package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** Deterministic routing. Never extrapolate an approval, verification or a finding to new text. */
final class IncrementalReview {
    private IncrementalReview(){}
    /** Ignore JSON whitespace outside strings only. Preserve number literals, key order and file bytes. */
    static String layoutKey(String material){return Workflow.hash(compactJson(material));}
    static String compactJson(String material){
        StringBuilder out=new StringBuilder(material.length());
        boolean quoted=false,escape=false;
        for(int i=0;i<material.length();i++){
            char c=material.charAt(i);
            if(!quoted&&(c==' '||c=='\t'||c=='\n'||c=='\r'))continue;
            out.append(c);
            if(escape)escape=false;
            else if(quoted&&c=='\\')escape=true;
            else if(c=='"')quoted=!quoted;
        }
        return out.toString();
    }
    static boolean recurring(ObjectMapper mapper,BpmnProductEvidence evidence,List<Work> history,
                             int current,String type,String material,List<Issue> findings){
        String key=layoutKey(material);
        for(int i=current;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!type.equals(evidence.type(w)))continue;
            if(Set.of("human.review","human.decide","agent.execute","agent.rework").contains(w.operation()))break;
            if(!"collective.integrate".equals(w.operation()))continue;
            if(w.inputs().get("artifact") instanceof String prior&&key.equals(layoutKey(prior)))return true;
            if(stalled(mapper,evidence.meta(w).path("issues"),findings))return true;
        }
        return false;
    }
    record Action(String target,String owner,String severity,String recommendation,String detail){}
    static Action action(Issue i){
        var text=java.text.Normalizer.normalize(i.recommendation(),java.text.Normalizer.Form.NFC)
            .replaceAll("(?U)\\s+"," ").strip();
        return new Action(i.target(),i.to(),i.severity(),text,text.length()<35?i.observation():"");
    }
    /** Compact only the model packet. The original findings and every resolution ID stay in the journal. */
    static List<Issue> forAuthor(List<Issue> findings){
        Map<Action,String> first=new HashMap<>();
        List<Issue> packet=new ArrayList<>();
        for(var f:findings){
            String id=first.putIfAbsent(action(f),f.id());
            String reference="То же действие, что в "+id;
            if(id==null||!Set.of("MAJOR","MINOR").contains(f.severity())||reference.length()>=f.recommendation().length()){
                packet.add(f);
            }else{
                packet.add(new Issue(f.id(),f.sourceTaskId(),f.from(),f.to(),f.target(),f.severity(),
                    f.observation(),reference,f.topic()));
            }
        }
        return List.copyOf(packet);
    }
    record Subject(String target,String topic,String severity,String fallback){}
    private static Subject subject(Issue i){
        return new Subject(i.target(),i.topic(),i.severity(),i.topic().isBlank()?i.observation().strip()+"\n"+i.recommendation().strip():"");
    }
    static boolean stalled(ObjectMapper mapper,JsonNode previous,List<Issue> current){
        if(!previous.isArray()||previous.isEmpty()||current.isEmpty())return false;
        var earlier=new HashMap<Subject,Integer>();
        for(JsonNode row:previous)earlier.merge(subject(mapper.convertValue(row,Issue.class)),1,Integer::sum);
        var now=new HashMap<Subject,Integer>();
        for(Issue f:current)now.merge(subject(f),1,Integer::sum);
        if(now.equals(earlier))return true;
        // A resolved item or a different number of authors must not restart the same work.
        var attempted=new HashSet<Action>();
        for(JsonNode row:previous)attempted.add(action(mapper.convertValue(row,Issue.class)));
        return current.stream().allMatch(i->Set.of("MAJOR","MINOR").contains(i.severity())&&attempted.contains(action(i)));
    }

    /** Compare persisted producer input with the validated result. A new topology needs a full review. */
    static List<String> delta(JsonNode before,JsonNode after){
        var full=List.of("DOCUMENT");
        if(!before.path("nodes").isArray()||!after.path("nodes").isArray()||
            before.path("nodes").size()!=after.path("nodes").size())return full;
        var copy=after.deepCopy();
        var changed=new ArrayList<String>();
        var ids=new HashSet<String>();
        for(int i=0;i<after.path("nodes").size();i++){
            var old=before.path("nodes").get(i);
            var n=copy.path("nodes").get(i);
            String id=n.path("id").asText();
            if(!(n instanceof ObjectNode item)||id.isBlank()||!ids.add(id)||!n.path("links").isArray())return full;
            if(old.equals(n))continue;
            for(String field:List.of("statement","title")){
                if(old.path(field).equals(n.path(field)))continue;
                if(!old.path(field).isTextual()||!n.path(field).isTextual())return full;
                item.set(field,old.path(field));
            }
            changed.add(id);
        }
        // File contents are atomic. An added/deleted/unbound file still requires a global review.
        if(!before.path("files").equals(after.path("files"))){
            if(!(copy.path("files") instanceof ObjectNode files)||!before.path("files").isObject()||
                before.path("files").size()!=files.size())return full;
            var names=new TreeSet<String>();
            files.fieldNames().forEachRemaining(names::add);
            for(String file:names){
                var old=before.path("files").path(file);
                if(!old.isTextual()||!files.path(file).isTextual())return full;
                if(old.equals(files.get(file)))continue;
                boolean linked=false;
                for(var node:after.path("nodes"))if(file.equals(node.path("file").asText()))linked=true;
                if(!linked)return full;
                changed.add("FILE:"+file);
                files.set(file,old);
            }
        }
        if(!copy.equals(before))return full;
        return List.copyOf(changed);
    }

    // Links on delivery objects point to prerequisites. Unknown and cross-cutting relations stay symmetric.
    private static final Set<String> CONSUMERS=Set.of("TASK","TEST","TEST_CASE","SCENARIO","CONTRACT_TEST",
        "IMPLEMENTATION","AUTOTEST","REVIEW","DEPLOYMENT","RUNBOOK","INTERFACE","COMPONENT","ARCH_MODEL");
    private static boolean directed(JsonNode node){return CONSUMERS.contains(node.path("kind").asText());}

    // Never use this exception for whole-opinion reuse, deletions, evidence or contract changes.
    static List<String> additions(JsonNode before,JsonNode after){
        if(!(after instanceof ObjectNode obj)||!before.path("nodes").isArray()||!after.path("nodes").isArray()||
            before.path("nodes").size()>=after.path("nodes").size())return List.of();
        var copy=obj.deepCopy();
        var ids=new HashSet<String>();
        var changes=new LinkedHashSet<String>();
        var kept=copy.putArray("nodes");
        for(var n:after.path("nodes")){
            String id=n.path("id").asText(),kind=n.path("kind").asText();
            if(id.isBlank()||!ids.add(id))return List.of();
            if(kept.size()<before.path("nodes").size()&&n.equals(before.path("nodes").get(kept.size()))){kept.add(n);continue;}
            if(!Set.of("CRITERION","TASK","SCENARIO").contains(kind)||n.has("file")||n.has("operationId")||
                !n.path("links").isArray()||n.path("links").isEmpty()||ModelFacts.parse(kind,n.path("statement").asText())==null)return List.of();
            changes.add(id);
            n.path("links").forEach(l->changes.add(l.asText()));
        }
        return copy.equals(before)?List.copyOf(changes):List.of();
    }

    /** A local receipt covers only disconnected, byte-stable objects. Global edits invalidate the set. */
    // A changed edge can affect either endpoint and all their consumers. Only local edges qualify.
    static List<String> linkedDelta(JsonNode before,JsonNode after){
        var full=List.of("DOCUMENT");
        if(!before.path("nodes").isArray()||!after.path("nodes").isArray()||
           before.path("nodes").size()!=after.path("nodes").size()||!before.path("files").equals(after.path("files")))return full;
        var copy=after.deepCopy();
        var roots=new TreeSet<String>();
        var ids=new HashSet<String>();
        int i=0;
        for(var node:copy.path("nodes")){
            var old=before.path("nodes").get(i++);
            String id=node.path("id").asText();
            if(!ids.add(id)||!old.path("id").asText().equals(id)||!(node instanceof ObjectNode item))return full;
            if(old.path("links").equals(node.path("links")))continue;
            roots.add(id);
            for(var links:List.of(old.path("links"),node.path("links"))){
                if(!links.isArray())return full;
                for(var link:links)if(link.isTextual())roots.add(link.asText());else return full;
            }
            item.set("links",old.path("links"));
        }
        if(roots.isEmpty()||!ids.containsAll(roots))return full;
        roots.addAll(delta(before,copy));
        return roots.contains("DOCUMENT")?full:List.copyOf(roots);
    }

    static Map<String,String> retained(JsonNode before,JsonNode after,Set<String> required){
        var delta=delta(before,after);
        if(delta.contains("DOCUMENT"))delta=linkedDelta(before,after);
        if(delta.contains("DOCUMENT"))delta=additions(before,after);
        if(delta.isEmpty()||delta.contains("DOCUMENT"))return Map.of();
        var graph=new HashMap<String,Set<String>>();
        var digests=new TreeMap<String,String>();
        for(var n:after.path("nodes")){
            String id=n.path("id").asText();
            digests.put(id,Workflow.hash(TeamObjectMemory.canonical(n)));
            var adjacent=graph.computeIfAbsent(id,k->new HashSet<>());
            for(var link:n.path("links")){
                if(!link.isTextual()||link.asText().isBlank())return Map.of();
                graph.computeIfAbsent(link.asText(),k->new HashSet<>()).add(id);
                if(!directed(n))adjacent.add(link.asText());
            }
            if(!n.path("file").asText().isBlank())adjacent.add("FILE:"+n.get("file").asText());
            if(n.hasNonNull("file"))graph.computeIfAbsent("FILE:"+n.get("file").asText(),k->new HashSet<>()).add(id);
        }
        if(!graph.keySet().containsAll(required)||required.contains("DOCUMENT"))return Map.of();
        var queue=new ArrayDeque<>(delta);
        queue.addAll(required);
        var seen=new HashSet<String>();
        while(!queue.isEmpty()){
            var key=queue.remove();
            if(!seen.add(key))continue;
            digests.remove(key);
            queue.addAll(graph.getOrDefault(key,Set.of()));
        }
        return digests;
    }

    static Map<String,String> partial(ObjectMapper mapper,BpmnProductEvidence evidence,List<Work> history,Work producer,Work prior,
            String material,String role,List<Issue> checks){
        var owner=evidence.meta(producer);
        var prev=evidence.meta(prior);
        var required=new HashSet<String>();
        boolean rework="agent.rework".equals(producer.operation());
        if(!(producer.inputs().get(rework?"previousRevision":"artifact") instanceof String base)||
            !base.equals(prior.inputs().get("artifact")))return Map.of();
        if(rework){
            if(owner.path("humanEditApplied").asBoolean()||!(producer.inputs().get("feedback") instanceof String feedback))return Map.of();
            var head=history.subList(0,history.indexOf(producer));
            // Require the immediately preceding producer and a local, revision-bound scope.
            Work previous=head.stream().filter(w->"COMPLETE".equals(w.state())&&evidence.type(producer).equals(evidence.type(w))&&
                Set.of("agent.execute","agent.rework","collective.integrate","human.produce","human.rework","human.review").contains(w.operation()))
                .reduce((a,c)->c).orElse(null);
            if(previous==null||!base.equals(previous.result().get("artifact"))||
                !previous.taskId().equals(prev.path("producerTaskId").asText()))return Map.of();
            try{required.addAll(BpmnReviewFeedback.read(mapper,feedback,base).targets());}
            catch(org.sdd.common.ApiError invalid){return Map.of();}
        }else if(!Workflow.hash(base).equals(owner.path("collectiveBaseSha256").asText())||
            !owner.path("producerTaskId").asText().equals(prev.path("producerTaskId").asText())||
            !owner.path("peerReviewTaskIds").isArray()||!mapper.convertValue(owner.path("peerReviewTaskIds"),List.class).contains(prior.taskId()))
            return Map.of();
        String raw=Objects.toString(prior.result().get("opinion"),"");
        if(!Workflow.hash(raw).equals(prev.path("opinionSha256").asText()))return Map.of();
        for(var issue:checks)required.add(issue.target());
        for(var issue:owner.path("issues"))required.add(issue.path("target").asText());
        for(var finding:BpmnCollectiveReview.parse(mapper,raw,base,evidence.type(producer),role).findings())
            required.add(finding.target());
        var original=BpmnReviewFeedback.parse(mapper,base);
        if(!ObjectReviewLedger.compatible(prev,original,required))return Map.of();
        return retained(original,BpmnReviewFeedback.parse(mapper,material),required);
    }

    /** Carry only across disjoint, explicitly owned objects. Unknown ownership forces review. */
    static Set<String> localChanges(JsonNode before,JsonNode after,String role){
        boolean plan="implementation-plan".equals(after.path("stepId").asText());
        if(!BpmnProductOperations.artifactType(after.path("stepId").asText())||!after.path("files").isObject()||
            (plan&&!after.path("files").isEmpty())||!after.path("nodes").isArray()||!before.path("nodes").isArray()||
            before.path("nodes").size()!=after.path("nodes").size())return Set.of();
        var copy=after.deepCopy();
        var changed=new TreeSet<String>();
        var affected=new HashSet<String>();
        var ids=new HashSet<String>();
        for(int i=0;i<after.path("nodes").size();i++){
            var old=before.path("nodes").get(i);
            var n=copy.path("nodes").get(i);
            String id=n.path("id").asText();
            if(!(n instanceof ObjectNode item)||id.isBlank()||!ids.add(id)||
                (plan&&!"TASK".equals(n.path("kind").asText()))||n.path("kind").asText().isBlank()||
                Set.of("ADR","DECISION","CONSTRAINT","SECURITY","RISK","REQUIREMENT","CRITERION").contains(n.path("kind").asText())||
                n.path("role").asText().isBlank()||!n.path("links").isArray()||!old.path("statement").isTextual()||
                !n.path("statement").isTextual())return Set.of();
            if(!old.path("statement").equals(n.path("statement"))){
                if(n.has("file"))return Set.of();
                changed.add(id);
                item.set("statement",old.path("statement"));
            }
            if(role.equals(n.path("role").asText()))affected.add(id);
        }
        if(changed.isEmpty()||!copy.equals(before)||(!plan&&affected.isEmpty()))return Set.of();
        // Connected tasks may be affected even when their own text is unchanged.
        boolean grew;
        do{
            grew=false;
            for(JsonNode n:after.path("nodes")){
                String id=n.path("id").asText();
                for(JsonNode l:n.path("links")){
                    if(!l.isTextual()||l.asText().isBlank())return Set.of();
                    if(affected.contains(id))grew|=affected.add(l.asText());
                    if(affected.contains(l.asText()))grew|=affected.add(id);
                }
            }
        }while(grew);
        return Collections.disjoint(changed,affected)?changed:Set.of();
    }

    /** An unedited human approval re-enters validation in the published BPMN.
     * Replay only its immediately preceding ordered review set, never another human cycle. */
    static String approvedSource(BpmnProductEvidence evidence,List<Work> history,Work producer,List<Work> peers,String material){
        if(!"human.review".equals(producer.operation())||!"APPROVE".equals(producer.result().get("decision"))||
            !material.equals(producer.inputs().get("artifact"))||!material.equals(producer.result().get("artifact"))||
            producer.actor()==null||!producer.actor().equals(producer.assignee()))return "";
        String type=evidence.type(producer);
        for(int i=history.indexOf(producer)-1;i>=0;i--){
            Work w=history.get(i);
            if(!"COMPLETE".equals(w.state())||!type.equals(evidence.type(w)))continue;
            if(Set.of("agent.execute","agent.rework","collective.integrate","human.review","human.decide").contains(w.operation()))break;
            if(!"collective.plan".equals(w.operation()))continue;
            var ids=evidence.meta(w).path("reviewTaskIds");
            if(!"HUMAN".equals(w.result().get("reviewAction"))||!material.equals(w.inputs().get("artifact"))||
                !ids.isArray()||ids.size()<=peers.size())return "";
            for(int j=0;j<peers.size();j++)
                if(!ids.get(j).asText().equals(evidence.meta(peers.get(j)).path("reusedOpinionTaskId").asText()))return "";
            return ids.get(peers.size()).asText();
        }
        return "";
    }

    // Only the author needs to confirm a minor isolated correction outside a second role's scope.
    // The caller still verifies severity, exact APPLIED targets and the preceding clean opinion.
    static Set<String> independentMinor(JsonNode before,JsonNode after,String role){
        String stage=after.path("stepId").asText();
        if(!BpmnProductOperations.artifactType(stage)||BpmnArtifactPolicy.current().rule(stage).requiredRoles().contains(role)
            ||Set.of("security","product").contains(role))return Set.of();
        var changes=new HashSet<>(delta(before,after));
        if(changes.isEmpty()||changes.contains("DOCUMENT")||changes.stream().anyMatch(id->id.startsWith("FILE:")))return Set.of();
        var keep=retained(before,after,Set.of());
        if(keep.isEmpty()||changes.size()+keep.size()!=after.path("nodes").size())return Set.of();
        for(var n:after.path("nodes"))if(changes.contains(n.path("id").asText())){
            if(!directed(n)||n.has("file")||n.has("operationId")||role.equals(n.path("role").asText())||
                !Set.of("TASK","SCENARIO","CONTRACT_TEST","AUTOTEST","REVIEW","RUNBOOK","DEPLOYMENT").contains(n.path("kind").asText()))
                return Set.of();
        }
        return changes;
    }

    static Set<String> carry(ObjectMapper mapper,BpmnProductEvidence evidence,Work producer,Work prior,
            List<Work> peers,String material,String role){
        if(!"collective.integrate".equals(producer.operation())||!evidence.type(producer).equals(evidence.type(prior))
            ||!(producer.inputs().get("artifact") instanceof String base)||!base.equals(prior.inputs().get("artifact")))return Set.of();
        JsonNode owner=evidence.meta(producer),m=evidence.meta(prior);
        if(!Workflow.hash(base).equals(owner.path("collectiveBaseSha256").asText())||
            !owner.path("producerTaskId").asText().equals(m.path("producerTaskId").asText())||
            !owner.path("peerReviewTaskIds").isArray()||!mapper.convertValue(owner.path("peerReviewTaskIds"),List.class).contains(prior.taskId())||
            !m.path("inference").path("checks").isEmpty()||m.has("reusedOpinionTaskId")||
            !owner.path("issues").isArray()||owner.path("issues").isEmpty())return Set.of();
        String raw=Objects.toString(prior.result().get("opinion"),"");
        if(!Workflow.hash(raw).equals(m.path("opinionSha256").asText())||
            !BpmnCollectiveReview.parse(mapper,raw,base,evidence.type(producer),role).findings().isEmpty())return Set.of();
        var original=BpmnReviewFeedback.parse(mapper,base);
        var next=BpmnReviewFeedback.parse(mapper,material);
        var pending=new HashSet<String>();
        if(!ObjectReviewLedger.compatible(m,original,pending)||!pending.isEmpty())return Set.of();
        var changed=localChanges(original,next,role);
        if(changed.isEmpty()&&m.has("objectReviews")&&m.has("opinionContextKey"))
            changed=independentMinor(original,next,role);
        if(changed.isEmpty())return Set.of();
        var targets=new HashSet<String>();
        var applied=new HashSet<String>();
        for(var r:owner.path("inference").path("resolutions"))if("APPLIED".equals(r.path("status").asText()))applied.add(r.path("id").asText());
        for(var i:owner.path("issues")){
            if(!"MINOR".equals(i.path("severity").asText())||role.equals(i.path("from").asText())||
                !applied.contains(i.path("id").asText()))return Set.of();
            targets.add(i.path("target").asText());
        }
        if(!targets.equals(changed))return Set.of();
        for(Work peer:peers){
            var meta=evidence.meta(peer);
            if(!BpmnCollectiveReview.parse(mapper,(String)peer.result().get("opinion"),material,evidence.type(producer),meta.path("role").asText()).findings().isEmpty())return Set.of();
            for(var c:meta.path("inference").path("checks"))if(!"VERIFIED".equals(c.path("status").asText()))return Set.of();
        }
        return changed;
    }
}
