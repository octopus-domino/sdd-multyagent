import org.sdd.orchestrator.*;
import java.time.Instant;
import java.util.List;

public class ApprovalTimingChecks {
    public static void main(String[] args) {
        var route=new ApprovalPolicy.Route("CODE","lead",List.of("qa","peer"),"PARALLEL",24,60,2,"lead",true,false);
        Instant deadline=Instant.parse("2026-01-02T12:00:00Z");
        var slot=new ApprovalState.Slot("qa","q","q","task","PENDING",deadline.toString(),false,false);
        check(ApprovalTiming.due(slot,route,deadline.minusSeconds(3601)),false,false);
        check(ApprovalTiming.due(slot,route,deadline.minusSeconds(3600)),true,false);
        check(ApprovalTiming.due(slot.notified(true,false),route,deadline.plusSeconds(7199)),false,false);
        check(ApprovalTiming.due(slot.notified(true,false),route,deadline.plusSeconds(7200)),false,true);
        check(ApprovalTiming.due(slot.notified(true,true),route,deadline.plusSeconds(10000)),false,false);
        check(ApprovalTiming.due(slot.decided("APPROVE"),route,deadline.plusSeconds(10000)),false,false);
        check(ApprovalTiming.due(slot.notified(true,true).delegated("q2"),route,deadline.plusSeconds(10000)),true,false);
        if(!slot.delegated("q2").dueAt().equals(slot.dueAt()))throw new AssertionError("deadline changed");
        System.out.println("PASS: 8 approval timing assertions");
    }
    private static void check(ApprovalTiming.Due due,boolean reminder,boolean escalation){
        if(due.reminder()!=reminder||due.escalation()!=escalation)throw new AssertionError(due);
    }
}
