package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Consultation;

/** Explicit bounded question/answer exchange. A role is a model persona, not a human identity. */
public final class BpmnTeamDiscussion {
    private static final Set<String> ROLES=Set.of("analyst","architect","qa");
    private BpmnTeamDiscussion(){}
    public static String recipient(String own,String requested,boolean team){
        String role=requested==null||requested.isBlank()?own:requested;
        if(!ROLES.contains(own)||!ROLES.contains(role)||(!team&&!role.equals(own)))
            throw ApiError.invalid("bpmn-consultation-role");
        return role;
    }
    public static List<Map<String,Object>> context(List<Consultation> rows,String question,String recipient,boolean team){
        List<Consultation> completed=rows.stream().filter(r->"COMPLETE".equals(r.state())).toList();
        if(team){
            // A team turn uses actual preceding replies to the exact same question, not invented dialogue.
            // A new architect turn starts a new round; QA and analyst require the immediately preceding turn(s).
            if("architect".equals(recipient))return List.of();
            int count="qa".equals(recipient)?1:2;
            if(rows.size()<count)throw ApiError.invalid("bpmn-discussion-prior-turn-required");
            List<Consultation> tail=rows.subList(rows.size()-count,rows.size());
            List<String> expected=count==1?List.of("architect"):List.of("architect","qa");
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
}
