package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnGitHubExecutor.*;
import static org.sdd.orchestrator.bpmn.GitHubRepository.sha;

/** Pull request publication, reconciliation and independent review evidence. */
record GitHubPullRequests(Config config, ObjectMapper mapper, GitHubRequests transport,
                          GitHubRepository repository) {
    private JsonNode pr(UUID run,int number,String head){
        if(number<=0||!sha(head))throw ApiError.invalid("bpmn-git-pr");
        JsonNode row=transport.get("/pulls/"+number);
        if(row.path("number").asInt(-1)!=number||row.path("head").path("repo").path("id").asLong(-1)!=config.repositoryId()
            ||row.path("base").path("repo").path("id").asLong(-1)!=config.repositoryId()||!repository.branch(run).equals(row.path("head").path("ref").asText())
            ||!config.baseBranch().equals(row.path("base").path("ref").asText())||!head.equals(row.path("head").path("sha").asText()))
            throw ApiError.invalid("bpmn-git-pr-head-changed");
        return row;
    }
    public Pull upsert(UUID run,String taskId,String branch,String head){return upsert(run,taskId,branch,head,false);}
    public Pull reconcilePull(UUID run,String taskId,String branch,String head){return upsert(run,taskId,branch,head,true);}
    private Pull upsert(UUID run,String taskId,String branch,String head,boolean reconcile){
        repository.verifyRepository();Input.identifier(taskId);
        if(!repository.branch(run).equals(branch)||!head.equals(repository.ref(branch,false)))throw ApiError.invalid("bpmn-git-head-changed");
        String owner=config.repository().split("/")[0];
        JsonNode list=transport.get("/pulls?state=all&head="+repository.enc(owner+":"+branch)+"&base="+repository.enc(config.baseBranch())+"&per_page=100");
        if(!list.isArray()||list.size()>1)throw ApiError.unavailable("bpmn-git-pr-ambiguous");
        int number;
        if(list.isEmpty()){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            var body=mapper.createObjectNode().put("title","SDD: "+taskId).put("head",branch).put("base",config.baseBranch())
                .put("body","SDD-RUN:"+run+"\nKaneo: "+taskId);
            number=transport.post("/pulls",body).path("number").asInt(-1);
        }else number=list.get(0).path("number").asInt(-1);
        JsonNode row=pr(run,number,head);
        if(!"open".equals(row.path("state").asText())||!row.path("body").asText("").equals("SDD-RUN:"+run+"\nKaneo: "+taskId))throw ApiError.invalid("bpmn-git-pr-not-open");
        return new Pull(number,"https://github.com/"+config.repository()+"/pull/"+number,head);
    }
    /** V4 publication body is constructed from verified runtime facts, not model claims. */
    static String checkedBody(UUID run,String taskId,String head,String codeSha,String testsSha,String receipt){
        Input.identifier(taskId);
        if(!sha(head)||!codeSha.matches("[a-f0-9]{64}")||!testsSha.matches("[a-f0-9]{64}"))throw ApiError.invalid("bpmn-git-checked-body");
        try{UUID.fromString(receipt);}catch(RuntimeException invalid){throw ApiError.invalid("bpmn-git-checked-body");}
        return "SDD-RUN:"+run+"\nKaneo: "+taskId+"\n\n## Проверенный комплект разработчика\n"+
            "- Commit: "+head+"\n- Code artifact SHA-256: "+codeSha+"\n- Tests artifact SHA-256: "+testsSha+
            "\n- Sandbox: PASS\n- Receipt: "+receipt+"\n\nOpenSpec: openspec/changes/"+BpmnOpenSpec.changeId(run)+
            "\n\nСлияние и независимые решения выполняются отдельно.";
    }
    public Pull upsertChecked(UUID run,String taskId,String branch,String head,String codeSha,String testsSha,String receipt,boolean reconcile){
        repository.verifyRepository();String expected=checkedBody(run,taskId,head,codeSha,testsSha,receipt);
        if(!repository.branch(run).equals(branch)||!head.equals(repository.ref(branch,false)))throw ApiError.invalid("bpmn-git-head-changed");
        String owner=config.repository().split("/")[0];
        JsonNode list=transport.get("/pulls?state=all&head="+repository.enc(owner+":"+branch)+"&base="+repository.enc(config.baseBranch())+"&per_page=100");
        if(!list.isArray()||list.size()>1)throw ApiError.unavailable("bpmn-git-pr-ambiguous");
        int number;
        if(list.isEmpty()){
            if(reconcile)throw ApiError.unavailable("bpmn-git-reconciliation-unconfirmed");
            number=transport.post("/pulls",mapper.createObjectNode().put("title","SDD: "+taskId).put("head",branch).put("base",config.baseBranch()).put("body",expected)).path("number").asInt(-1);
        }else number=list.get(0).path("number").asInt(-1);
        JsonNode row=pr(run,number,head);
        if(!"open".equals(row.path("state").asText()))throw ApiError.invalid("bpmn-git-pr-not-open");
        String old=row.path("body").asText("");
        if(!expected.equals(old)){
            String[] lines=old.split("\n",-1);
            boolean ours=false;
            if(lines.length>=9&&lines[0].equals("SDD-RUN:"+run)&&lines[1].equals("Kaneo: "+taskId)&&
                lines[4].startsWith("- Commit: ")&&lines[5].startsWith("- Code artifact SHA-256: ")&&
                lines[6].startsWith("- Tests artifact SHA-256: ")&&lines[8].startsWith("- Receipt: ")){
                try{ours=old.equals(checkedBody(run,taskId,lines[4].substring("- Commit: ".length()),lines[5].substring("- Code artifact SHA-256: ".length()),
                    lines[6].substring("- Tests artifact SHA-256: ".length()),lines[8].substring("- Receipt: ".length())));}
                catch(RuntimeException ignored){ours=false;}
            }
            if(reconcile||!ours)throw ApiError.unavailable("bpmn-git-pr-body-conflict");
            transport.request("PATCH","/pulls/"+number,mapper.createObjectNode().put("body",expected),false);
            row=pr(run,number,head);
        }
        if(!"open".equals(row.path("state").asText())||!expected.equals(row.path("body").asText("")))throw ApiError.unavailable("bpmn-git-pr-body-unconfirmed");
        return new Pull(number,"https://github.com/"+config.repository()+"/pull/"+number,head);
    }
    private List<JsonNode> pages(String path){
        List<JsonNode> rows=new ArrayList<>();
        for(int p=1;p<=10;p++){
            JsonNode batch=transport.get(path+(path.contains("?")?"&":"?")+"per_page=100&page="+p);
            if(!batch.isArray())throw ApiError.unavailable("bpmn-git-list");
            batch.forEach(rows::add);if(batch.size()<100)return List.copyOf(rows);
        }throw ApiError.unavailable("bpmn-git-list-incomplete");
    }
    /** Explicit owner decision in a public synthetic pilot; not an independent GitHub review. */
    static Review pilotDecision(Config config,JsonNode pr,List<JsonNode> comments,String head){
        if(config.acceptance()!=Acceptance.SINGLE_OPERATOR_PILOT||!sha(head))throw ApiError.invalid("bpmn-git-pilot-mode");
        if(!"open".equals(pr.path("state").asText())||pr.path("merged").asBoolean(false))
            return new Review("WAITING","Учебный PR должен оставаться открытым; слияние не требуется.",head);
        String accept="SDD-PILOT ACCEPT "+head;
        String rework="SDD-PILOT REWORK "+head;
        JsonNode latest=null;String decision="",feedback="";
        for(JsonNode row:comments){
            if(!config.reviewers().contains(row.path("user").path("login").asText())||
                !"OWNER".equals(row.path("author_association").asText())||!row.path("id").isIntegralNumber()||row.path("id").asLong()<=0||
                !row.path("body").isTextual())continue;
            String body=row.path("body").asText().replace("\r\n","\n").strip();
            String candidate="",details="";
            if(body.equals(accept))candidate="APPROVE";
            else if(body.startsWith(rework+"\n")&&!body.substring(rework.length()+1).isBlank()){
                candidate="REWORK";details=body.substring(rework.length()+1).strip();
            }
            if(candidate.isEmpty()||latest!=null&&row.path("id").asLong()<=latest.path("id").asLong())continue;
            latest=row;decision=candidate;feedback=details;
        }
        if(latest==null)return new Review("WAITING","Ожидается явное решение владельца в комментарии PR: "+accept+" либо "+rework+" с замечаниями на следующей строке. Это учебная приёмка, не независимое ревью.",head);
        if(feedback.length()>7600)throw ApiError.invalid("bpmn-git-feedback-limit");
        Input.rejectKeyMaterial(feedback);
        String label="Учебное решение владельца, НЕ независимое ревью; GitHub comment "+latest.path("id").asLong()+"; commit "+head+".";
        return new Review(decision,feedback.isBlank()?label:label+"\n"+feedback,head);
    }
    public Review review(UUID run,int number,String head){
        repository.verifyRepository();JsonNode pr=pr(run,number,head);
        if(config.acceptance()==Acceptance.SINGLE_OPERATOR_PILOT)
            return pilotDecision(config,pr,pages("/issues/"+number+"/comments"),head);
        String author=pr.path("user").path("login").asText("");
        Map<String,JsonNode> latest=new HashMap<>();
        for(var review:pages("/pulls/"+number+"/reviews")){
            String reviewer=review.path("user").path("login").asText("");
            if(reviewer.equalsIgnoreCase(author)||!config.reviewers().contains(reviewer)||!head.equals(review.path("commit_id").asText()))continue;
            String state=review.path("state").asText();
            if(!Set.of("APPROVED","CHANGES_REQUESTED","DISMISSED").contains(state))continue;
            var old=latest.get(reviewer);
            if(old==null||review.path("id").asLong()>old.path("id").asLong())latest.put(reviewer,review);
        }
        List<JsonNode> rejected=latest.values().stream().filter(x->"CHANGES_REQUESTED".equals(x.path("state").asText())).toList();
        if(!rejected.isEmpty()){
            Set<Long> reviewIds=new HashSet<>();StringBuilder feedback=new StringBuilder();
            for(var row:rejected){reviewIds.add(row.path("id").asLong());feedback.append(row.path("body").asText("")).append('\n');}
            for(var comment:pages("/pulls/"+number+"/comments"))if(reviewIds.contains(comment.path("pull_request_review_id").asLong()))
                feedback.append(comment.path("path").asText()).append(':').append(comment.path("line").asText()).append(' ').append(comment.path("body").asText()).append('\n');
            String result=feedback.toString().strip();if(result.isBlank())result="GitHub: запрошены изменения; откройте PR.";
            if(result.length()>8000)throw ApiError.invalid("bpmn-git-feedback-limit");
            return new Review("REWORK",result,head);
        }
        boolean all=config.reviewers().stream().allMatch(name->latest.containsKey(name)&&"APPROVED".equals(latest.get(name).path("state").asText()));
        if(!all)return new Review("WAITING","Ожидаются независимые решения по текущему коммиту.",head);
        if(config.acceptance()==Acceptance.MERGE&&!pr.path("merged").asBoolean(false))return new Review("WAITING","Ожидается ручное слияние PR.",head);
        if(config.acceptance()==Acceptance.MERGE&&!sha(pr.path("merge_commit_sha").asText()))throw ApiError.unavailable("bpmn-git-merge-evidence");
        if(!"open".equals(pr.path("state").asText())&&!pr.path("merged").asBoolean(false))return new Review("WAITING","PR закрыт без подтверждённого слияния.",head);
        return new Review("APPROVE","GitHub: независимые решения по "+head+" подтверждены.",head);
    }

    @Override public String toString(){return "GitHubPullRequests";}
}
