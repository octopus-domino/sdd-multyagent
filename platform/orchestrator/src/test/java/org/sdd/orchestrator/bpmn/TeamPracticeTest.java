package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.RoleRegistry;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

class TeamPracticeTest {
    private final ObjectMapper json=new ObjectMapper();
    private void check(boolean b){if(!b)throw new AssertionError();}
    private Work work(String kind,String state,String code){
        return new Work("task","a","agent.execute",kind,"lead",state,Map.of(),"hash",Map.of(),"operator",2,code);
    }
    @Test void confirmedAssemblyFailureAllowsSettingsWithoutAuthorizingUnknownWrites(){
        check(RunPassport.configurable(work("AGENT","UNKNOWN","bpmn-assembly-invalid")));
        check(RunPassport.configurable(work("AGENT","UNKNOWN","bpmn-assembly-part-keys")));
        check(RunPassport.configurable(work("AGENT","UNKNOWN","gateway-codex-answer-too-long")));
        check(!RunPassport.configurable(work("AGENT","UNKNOWN","timeout")));
        check(!RunPassport.configurable(work("AGENT","CLAIMED","bpmn-assembly-invalid")));
        check(!RunPassport.configurable(work("SERVICE","UNKNOWN","bpmn-assembly-invalid")));
        check(RunPassport.configurable(work("HUMAN","PENDING",null)));
    }
    @Test void professionalDataIsScopedAndDoesNotReplaceSystemBoundaries()throws Exception{
        var raw=json.readTree("""
            {"rules":"shared","roles":{"lead":"scope A"},"instructions":{"implementation-plan":"do A"},
            "disabled":["accessibility"],"skills":[{"name":"checks","stage":"implementation-plan",
            "role":"lead","instruction":"local only","enabled":true}]}
            """);
        var revision=new TeamPractice.Revision(1,"a","now",TeamPractice.parse(raw));
        var data=json.createObjectNode();
        revision.add(json,data,"lead","implementation-plan",List.of("implementation-plan"));
        check(data.at("/teamPractice/skills/implementation-plan").asText().equals("do A"));
        check(data.at("/teamPractice/additional/0/instruction").asText().equals("local only"));
        var other=json.createObjectNode();
        revision.add(json,other,"qa","implementation-plan",List.of("review"));
        check(other.path("teamPractice").size()==1);
        var later=json.createObjectNode();
        revision.add(json,later,"lead","release-review",List.of("release-review"));
        check(later.at("/teamPractice/additional").isMissingNode());
        String standard=RoleRegistry.passports().get("lead").contract();
        String trusted=revision.standard("lead",standard);
        check(!trusted.contains("scope A")&&trusted.contains("## Границы решений и эскалация"));
        check(!revision.fingerprint("x").equals(TeamPractice.BASE.fingerprint("x")));
        check(TeamPractice.parse(json.valueToTree(revision.document())).equals(revision.document()));
    }
    @Test void mandatorySkillsAndUnknownRolesAreRejected()throws Exception{
        for(String bad:List.of("\"disabled\":[\"requirements\"]","\"roles\":{\"intruder\":\"a\"}","\"instructions\":{\"no-such-skill\":\"bad\"}")){
            var doc=json.valueToTree(TeamPractice.BASE.document());
            ((com.fasterxml.jackson.databind.node.ObjectNode)doc).setAll((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{"+bad+"}"));
            try{TeamPractice.parse(doc);throw new AssertionError();}catch(ApiError expected){check(expected.code().equals("bpmn-practice-invalid"));}
        }
    }
}
