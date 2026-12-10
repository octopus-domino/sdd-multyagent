package org.sdd.orchestrator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Предметное состояние поверх задач Flowable. Прошлые раунды и события не удаляются. */
public final class ApprovalState {
    /** Неизменяемая опубликованная политика. */
    public record Policy(UUID id,int version,String sha256,ApprovalPolicy.Config config,String author,String createdAt) {}
    /** Слот роли; assignee может измениться только через проверенное делегирование. */
    public record Slot(String role,String original,String assignee,String taskId,String status,
                       String dueAt,boolean reminded,boolean escalated) {
        public Slot withTask(String id,Instant due) {return new Slot(role,original,assignee,id,"PENDING",due.toString(),false,false);}
        public Slot decided(String decision) {return new Slot(role,original,assignee,taskId,decision,dueAt,reminded,escalated);}
        public Slot delegated(String actor) {return new Slot(role,original,actor,taskId,status,dueAt,false,escalated);}
        public Slot notified(boolean reminder,boolean escalation) {return new Slot(role,original,assignee,taskId,status,dueAt,reminder,escalation);}
    }
    /** Отдельный экземпляр согласования одной редакции. */
    public record Round(UUID id,UUID policyId,ApprovalGraph.Revision revision,ApprovalPolicy.Route route,String processId,
                        String status,List<Slot> slots,String createdAt,String externalRef) {
        public Round withSlots(List<Slot> values) {return new Round(id,policyId,revision,route,processId,status,List.copyOf(values),createdAt,externalRef);}
        public Round finish(String value,String external) {return new Round(id,policyId,revision,route,processId,value,slots,createdAt,external);}
        public Round rebind(ApprovalGraph.Revision value) {return new Round(id,policyId,value,route,processId,status,slots,createdAt,externalRef);}
    }
    /** Состояние истории; activeKeys — актуальные раунды, в том числе завершённые. */
    public record State(UUID policyId,List<Round> rounds,Map<String,UUID> activeKeys,boolean securityImpact) {
        public Round round(UUID id) {return rounds.stream().filter(r->r.id().equals(id)).findFirst().orElseThrow();}
        public State replace(Round value) {
            List<Round> next=new ArrayList<>(rounds);
            int i=0;while(i<next.size()&&!next.get(i).id().equals(value.id()))i++;
            if(i==next.size())next.add(value);else next.set(i,value);
            return new State(policyId,List.copyOf(next),activeKeys,securityImpact);
        }
        public State active(Map<String,UUID> keys) {return new State(policyId,rounds,Map.copyOf(keys),securityImpact);}
        public State security(boolean impact) {return new State(policyId,rounds,activeKeys,impact);}
        public State policy(UUID id) {return new State(id,rounds,Map.of(),securityImpact);}
    }
    /** Версия строки, согласованная с версией инженерного процесса. */
    public record Stored(int version,int syncedRunVersion,State state) {}
    /** Неизменяемая запись действий, напоминаний и внешних подтверждений. */
    public record Event(UUID id,UUID runId,UUID roundId,String kind,String actor,String recipient,Map<String,Object> details,String createdAt) {}
    private ApprovalState() {}
}
