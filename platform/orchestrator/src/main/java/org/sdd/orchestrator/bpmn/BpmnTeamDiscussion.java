package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Consultation;

/** Explicit bounded question/answer exchange. A role is a model persona, not a human identity. */
public final class BpmnTeamDiscussion {
    private static final Set<String> ROLES=Set.of("analyst","architect","qa");
    private BpmnTeamDiscussion(){}
    public static List<String> roles(BpmnOperationContract.Node node){
        String policy=BpmnCollectiveReview.policyOf(node);
        return policy.isBlank()?List.of("architect","qa","analyst"):BpmnCollectiveReview.policy(policy).discussionRoles();
    }
    public static String recipient(BpmnOperationContract.Node node,String requested,boolean team){
        if(BpmnCollectiveReview.policyOf(node).isBlank())return recipient(node.role(),requested,team);
        String role=requested==null||requested.isBlank()?node.role():requested;
        if(team?!roles(node).contains(role):!role.equals(node.role())||!BpmnCollectiveReview.AGENTS.contains(role))
            throw ApiError.invalid("bpmn-consultation-role");
        return role;
    }
    public static String recipient(String own,String requested,boolean team){
        String role=requested==null||requested.isBlank()?own:requested;
        if(!ROLES.contains(own)||!ROLES.contains(role)||(!team&&!role.equals(own)))
            throw ApiError.invalid("bpmn-consultation-role");
        return role;
    }
    public static List<Map<String,Object>> context(List<Consultation> rows,String question,String recipient,boolean team){
        return context(rows,question,recipient,team,List.of("architect","qa","analyst"));
    }
    public static List<Map<String,Object>> context(List<Consultation> rows,String question,String recipient,boolean team,List<String> roles){
        List<Consultation> completed=rows.stream().filter(r->"COMPLETE".equals(r.state())).toList();
        if(team){
            // A team turn uses actual preceding replies to the exact same question, not invented dialogue.
            // A new architect turn starts a new round; QA and analyst require the immediately preceding turn(s).
            int count=roles.indexOf(recipient);
            if(count<0)throw ApiError.invalid("bpmn-consultation-role");
            if(count==0)return List.of();
            if(rows.size()<count)throw ApiError.invalid("bpmn-discussion-prior-turn-required");
            List<Consultation> tail=rows.subList(rows.size()-count,rows.size());
            List<String> expected=roles.subList(0,count);
            for(int i=0;i<count;i++){
                var turn=tail.get(i);
                if(!"COMPLETE".equals(turn.state())||!question.equals(turn.question())||
                    !expected.get(i).equals(turn.role())||!"TEAM_DISCUSSION".equals(turn.evidence().get("mode")))
                    throw ApiError.invalid("bpmn-discussion-prior-turn-required");
            }
            completed=tail;
        }else completed=completed.subList(Math.max(0,completed.size()-2),completed.size());
        return completed.stream().map(r->Map.<String,Object>of("kind",team?"PEER_REPLY":"PREVIOUS_CONSULTATION",
            "id",r.id().toString(),"role",r.role(),"question",r.question(),"answer",r.answer())).toList();
    }
    /** Human explicitly requests application of one complete latest discussion on this exact task.
     * Earlier or partial rounds cannot be selected accidentally. */
    public static List<Consultation> completedRound(List<Consultation> rows,List<String> roles,UUID ownerAnswer,String artifactSha){
        if(rows.size()<roles.size())throw ApiError.invalid("bpmn-discussion-incomplete");
        var tail=rows.subList(rows.size()-roles.size(),rows.size());var last=tail.getLast();
        if(!last.id().equals(ownerAnswer))throw ApiError.invalid("bpmn-discussion-stale");
        for(int i=0;i<roles.size();i++){
            var row=tail.get(i);
            if(!roles.get(i).equals(row.role())||!"COMPLETE".equals(row.state())||!last.question().equals(row.question())||
                !artifactSha.equals(row.artifactSha256())||!"TEAM_DISCUSSION".equals(row.evidence().get("mode"))||row.answer().isBlank())
                throw ApiError.invalid("bpmn-discussion-incomplete");
            var expected=tail.subList(0,i).stream().map(r->r.id().toString()).toList();
            if(!expected.equals(row.evidence().get("inputConsultationIds")))throw ApiError.invalid("bpmn-discussion-incomplete");
        }
        return List.copyOf(tail);
    }
}
