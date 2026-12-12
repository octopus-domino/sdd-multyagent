package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import static org.junit.jupiter.api.Assertions.*;

class HumanDecisionLedgerTest {
    private static final String ANSWER=HumanDecisionLedger.HEADER+"DOCUMENT [qa-1, arch-1] — Один этап. Включить UI.";
    private Work review(String id,String role,String actor,String text){
        return new Work(id,"review","human.review","HUMAN","analyst-reviewer","COMPLETE",Map.of("artifact","v9"),"input",
            Map.of("decision","REWORK","feedback",text,"artifact","v9","_sdd",Map.of("artifactType","requirements",
                "artifactSha256",Workflow.hash("v9"),"role",role)),actor);
    }
    @Test void technicalReturnDoesNotReplaceOrApprovePriorAnswer(){
        var answer=review("answer","analyst","analyst-reviewer",ANSWER);
        var length=review("technical","analyst","analyst-reviewer","Сократи AC_SERVER до 1300");
        var history=List.of(answer,length,review("wrong","analyst","other",ANSWER));
        var rows=HumanDecisionLedger.messages(history,"requirements",null);
        assertEquals(1,rows.size());
        assertEquals("answer",rows.getFirst().get("taskId"));
        assertEquals("analyst",rows.getFirst().get("role"));
        assertTrue(HumanDecisionLedger.messages(history,"api",null).isEmpty());
        var current=HumanDecisionLedger.messages(List.of(answer),"requirements",ANSWER).getFirst();
        assertFalse(current.containsKey("answer"));
        assertEquals("reviewRemarks",current.get("answerSource"));
        var fresh=new Work("new","new","agent.execute","AGENT","worker","COMPLETE",Map.of(),"input",
            Map.of("_sdd",Map.of("artifactType","requirements")),"worker");
        assertTrue(HumanDecisionLedger.read(List.of(answer,length,fresh)).isEmpty());
    }
}
