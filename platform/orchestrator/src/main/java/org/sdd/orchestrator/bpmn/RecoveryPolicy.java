package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Repair;

/** Every product capability must declare its recovery semantics before admission. */
enum RecoveryPolicy {
    READ("Чтение","kaneo.story.read","git.pr.await"),
    LOCAL("Оркестратор","kaneo.task.pick","approval.plan","review.plan","collective.plan","stage.register","stage.receive","artifact.accept","product.ready"),
    GENERATE("Model Gateway / Codex","agent.execute","agent.review","agent.integrate","agent.rework","collective.review","collective.integrate"),
    VALIDATE("Валидатор","artifact.validate"),
    TEST("Sandbox","sandbox.test"),
    PIN("База знаний","knowledge.pin"),
    CREATE("Kaneo","kaneo.task.create","kaneo.task.createMany"),
    UPDATE("Kaneo","kaneo.task.assign","kaneo.task.rework","kaneo.task.completePr","kaneo.task.publish"),
    GIT("GitHub","git.checkout","git.commit","git.pr.upsert"),
    HUMAN("Согласующий","human.work","human.produce","human.rework","human.review","human.decide");
    final String component;
    final Set<String> keys;
    RecoveryPolicy(String component,String... keys){this.component=component;this.keys=Set.of(keys);}
    static final Map<String,RecoveryPolicy> policies;
    static {
        var index=new TreeMap<String,RecoveryPolicy>();
        for(var p:values())for(var k:p.keys)if(index.put(k,p)!=null)throw new IllegalStateException(k);
        policies=Map.copyOf(index);
    }
    static RecoveryPolicy of(String op){return policies.get(op);}
    static String category(String code){
        if(code==null||code.isEmpty())return "";
        // The adapter explicitly rejected a completed response, even if both HTTP layers wrap it in 502.
        if(BpmnAgentOutputBudget.oversized(code))return "OUTPUT_SIZE";
        if(code.contains("codex-exit-"))return "CODEX_EXIT";
        if(code.endsWith("unexpected-codex-event"))return "CODEX_EVENT";
        if(code.startsWith("bpmn-collective-reply-"))return "REVIEW_RESPONSE";
        if(code.contains("claim-expired")||code.contains("interrupted"))return "INTERRUPTED";
        if(code.contains("storage")||code.contains("database"))return "STORAGE";
        if(code.contains("401")||code.contains("403")||code.contains("forbidden"))return "ACCESS";
        if(code.contains("running")||code.contains("busy"))return "ACTIVE";
        if(code.contains("timeout")||code.contains("504"))return "TIMEOUT";
        if(code.contains("429")||code.contains("budget")||code.contains("capacity"))return "LIMIT";
        if(code.contains("gateway")||code.contains("codex")||code.contains("unavailable")||code.contains("connect")||
           code.contains("transport")||code.contains("tool-")||code.contains("503")||code.contains("502"))return "TRANSPORT";
        if(code.contains("receipt")||code.contains("readback")||code.contains("evidence")||code.contains("unconfirmed")||code.contains("unknown"))return "UNCERTAIN";
        if(code.contains("conflict")||code.contains("changed")||code.contains("mismatch"))return "CONFLICT";
        if(code.contains("assembly")||code.contains("invalid")||code.contains("contract")||code.contains("patch")||code.contains("artifact"))return "CONTENT";
        return "UNCLASSIFIED";
    }
    record View(String component,String category,List<Repair> actions,boolean checkpoint,String leaseUntil){}
    static View view(Work w,boolean saved,String lease){
        var p=of(w.operation());
        String code=Objects.toString(w.failureCode(),"");
        var actions=new ArrayList<Repair>();
        if("UNKNOWN".equals(w.state())&&p!=null&&p!=HUMAN){
            if(saved)actions.add(Repair.RESTORE);
            else if(p!=GENERATE){
                if(p!=PIN)actions.add(Repair.READ);
                switch(p){
                    case VALIDATE -> {
                        if(!code.equals("bpmn-validation-running")&&!code.startsWith("bpmn-validation-dependency")
                            &&!code.equals("bpmn-artifact-size"))actions.add(Repair.VALIDATE);
                    }
                    case TEST -> {if(!code.equals("bpmn-validation-running"))actions.add(Repair.TEST);}
                    case CREATE -> {
                        if(EffectJournal.rows(w.result()).stream().anyMatch(x->x instanceof Map<?,?> m&&"START".equals(m.get("phase")))
                            &&!code.equals("bpmn-kaneo-link-unknown"))actions.add(Repair.CARDS);
                    }
                    case UPDATE,GIT,PIN -> {if(!"CONFLICT".equals(category(code)))actions.add(Repair.RESUME);}
                    default -> {}
                }
            }
        }
        String component=w.operation().startsWith("git.")?"GitHub":w.operation().startsWith("kaneo.")?"Kaneo":p==null?"BPMN":p.component;
        if(code.contains("storage")||code.contains("database"))component="PostgreSQL";
        else if(code.contains("tool-")||code.startsWith("bpmn-validation-read"))component="Tool Gateway";
        else if(code.contains("git-"))component="GitHub";
        else if(code.contains("kaneo-"))component="Kaneo";
        return new View(component,category(code),List.copyOf(actions),saved,lease);
    }
}
