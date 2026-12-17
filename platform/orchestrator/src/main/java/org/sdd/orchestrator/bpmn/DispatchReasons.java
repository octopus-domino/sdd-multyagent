package org.sdd.orchestrator.bpmn;

import java.time.Instant;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.RunPassport.Usage;

/** Join immutable dispatch history to explicit retry decisions, including pre-upgrade orders. */
final class DispatchReasons {
    private DispatchReasons(){}
    private static Instant instant(Object raw){
        try{return Instant.parse(String.valueOf(raw));}
        catch(java.time.DateTimeException bad){return null;}
    }
    static List<Usage> annotate(UUID run,List<Work> work,List<Usage> usage){
        var history=new HashMap<String,List<?>>();
        for(var w:work)if(w.result()!=null&&w.result().get("_sdd") instanceof Map<?,?> m&&
            m.get("agentRetryHistory") instanceof List<?> rows)
            history.put(Workflow.hash(run+"|"+w.taskId()),rows);
        var previous=new HashMap<String,Usage>();
        var result=new ArrayList<Usage>();
        for(var u:usage){
            var prior=u.taskKey()==null?null:previous.put(u.taskKey(),u);
            String reason=switch(u.operation()){
                case "artifact.part" -> "PART";
                case "format.repair" -> "FORMAT";
                case "context.expand" -> "EXPAND";
                case "consultation" -> "CONSULT";
                default -> prior==null?(u.taskKey()==null?"UNKNOWN":"INITIAL"):"UNATTRIBUTED";
            };
            String failure=null;
            if(prior!=null){
                Instant start=instant(prior.startedAt()),end=instant(u.startedAt()),latest=null;
                for(var entry:history.getOrDefault(u.taskKey(),List.of()))if(entry instanceof Map<?,?> row){
                    Instant when=instant(row.get("time"));
                    if(when==null||start==null||end==null||!when.isAfter(start)||when.isAfter(end)||
                        latest!=null&&!when.isAfter(latest))continue;
                    latest=when;
                    reason=RuntimeAdmission.WORKER.equals(row.get("actor"))?"AUTO_RETRY":"OPERATOR_RETRY";
                    String code=Objects.toString(row.get("failureCode"),"");
                    failure=code.matches("[A-Za-z0-9._-]{1,180}")?code:null;
                }
            }
            result.add(new Usage(u.role(),u.stage(),u.operation(),u.model(),u.input(),u.output(),u.cached(),u.calls(),
                u.epoch(),u.strategy(),u.requestBytes(),u.mcpCalls(),u.mcpBytes(),u.unconfirmed(),u.startedAt(),
                u.trace(),u.taskKey(),reason,failure,u.packet()));
        }
        return List.copyOf(result);
    }
}
