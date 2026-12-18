package org.sdd.orchestrator.bpmn;

import java.util.*;
import java.util.concurrent.Semaphore;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** Only verified, compiled queued processes enter this isolated engine. No worker, Spring beans,
 * gateway, credentials, actual payloads or external effects are supplied to the engine. */
final class RouteRehearsal {
    private static final Semaphore capacity=new Semaphore(1);
    private static final Set<String> ports=Set.of("decision","nextRole","reviewAction","route","verdict","outcome");
    record Source(String xml,Map<String,Node> nodes,List<Work> history){}
    public record Trace(String status,int replayed,int repairs,List<String> tasks,String sha256){}
    static Trace run(Source source,String scenario,String stage,int rounds){
        if(!Set.of("pass","fail","repair","reject","timeout","length","budget").contains(scenario)
            ||!BpmnProductOperations.artifactType(stage)||rounds<1||rounds>6)throw ApiError.invalid("bpmn-rehearsal-input");
        if(!capacity.tryAcquire())throw ApiError.unavailable("bpmn-rehearsal-busy");
        try{
            String name="rehearsal-"+UUID.randomUUID();
            var cfg=new StandaloneInMemProcessEngineConfiguration();
            cfg.setEngineName(name);
            cfg.setEnableConfiguratorServiceLoader(false);
            cfg.setJdbcUrl("jdbc:h2:mem:"+name+";DB_CLOSE_DELAY=0");
            cfg.setDatabaseSchemaUpdate("true");
            cfg.setAsyncExecutorActivate(false);
            var engine=cfg.buildProcessEngine();
            try{
                var repo=engine.getRepositoryService();
                var deployment=repo.createDeployment().addString("route.bpmn20.xml",source.xml()).deploy();
                var def=repo.createProcessDefinitionQuery().deploymentId(deployment.getId()).singleResult();
                var rt=engine.getRuntimeService();
                var tasks=engine.getTaskService();
                Map<String,Object> initial=new HashMap<>();
                for(String input:BpmnProductRuntimeSupport.START_INPUTS)initial.put(DraftProcessCompiler.variable(input),input);
                var run=rt.startProcessInstanceById(def.getId(),UUID.randomUUID().toString(),initial);
                var path=new ArrayList<String>();
                var done=source.history().stream().filter(w->"COMPLETE".equals(w.state())).toList();
                var pending=source.history().stream().filter(w->!Set.of("COMPLETE","CANCELLED").contains(w.state())).toList();
                int replay=0,repairs=0;
                var votes=new HashMap<String,Set<String>>();
                String status="LIMIT";
                boolean failed=false,started=false;
                long deadline=System.nanoTime()+60_000_000_000L;
                for(int i=0;i<2048&&System.nanoTime()<deadline;i++){
                    var live=tasks.createTaskQuery().processInstanceId(run.getId()).list();
                    if(live.isEmpty()){
                        status=replay<done.size()||(!started&&!pending.isEmpty())?"DIVERGED":
                            rt.createProcessInstanceQuery().processInstanceId(run.getId()).singleResult()!=null?"WAIT":
                            failed?"FAILED":!scenario.equals("pass")&&repairs==0?"UNREACHED":"END";
                        break;
                    }
                    var previous=replay<done.size()?done.get(replay):null;
                    if(live.size()==1&&replay>0){
                        var waiting=live.getFirst();
                        var old=source.nodes().get(waiting.getTaskDefinitionKey());
                        var target=ApprovalTransition.target(old,source.nodes().values());
                        String priorTask=done.get(replay-1).taskId();
                        if(target.isPresent()&&source.history().stream().anyMatch(w->"CANCELLED".equals(w.state())&&
                            old.activityId().equals(w.activityId())&&"retire-peer-v1".equals(w.result().get("approvalTransition"))&&
                            priorTask.equals(w.result().get("previousPlan")))){
                            rt.createChangeActivityStateBuilder().processInstanceId(run.getId())
                                .moveExecutionToActivityId(waiting.getExecutionId(),target.get().activityId()).changeState();
                            continue;
                        }
                    }
                    if(previous==null&&!started&&!pending.isEmpty()&&
                        !live.stream().map(t->t.getTaskDefinitionKey()).sorted().toList().equals(
                            pending.stream().map(Work::activityId).sorted().toList())){status="DIVERGED";break;}
                    var task=previous==null?live.stream().min(Comparator.comparing(t->t.getTaskDefinitionKey())).orElseThrow():live.stream().filter(t->t.getTaskDefinitionKey().equals(previous.activityId())).findFirst().orElse(null);
                    if(task==null){status="DIVERGED";break;}
                    var node=source.nodes().get(task.getTaskDefinitionKey());
                    if(node==null||previous!=null&&!node.operationKey().equals(previous.operation())){status="DIVERGED";break;}
                    var type=node.settings().getOrDefault("artifactType","");
                    var op=node.operationKey();
                    var approved=votes.computeIfAbsent(type,k->new HashSet<>());
                    var vars=new HashMap<String,Object>();
                    if(previous==null){
                        if(!started&&!pending.isEmpty()&&pending.stream().noneMatch(w->w.activityId().equals(node.activityId()))){status="DIVERGED";break;}
                        started=true;path.add(node.activityId());
                        if(failed&&node.kind()==BpmnOperationContract.Kind.HUMAN){status="HUMAN";break;}
                        if(type.equals(stage)){
                            if(node.kind()==BpmnOperationContract.Kind.AGENT&&Set.of("timeout","length","budget").contains(scenario)){
                                status=scenario.toUpperCase(Locale.ROOT);break;
                            }
                            if(scenario.equals("reject")&&op.startsWith("human.")){status="REJECT";break;}
                            if(scenario.equals("fail")&&op.equals("artifact.validate"))failed=true;
                        }
                    }
                    for(var entry:node.outputs().entrySet()){
                        String port=entry.getKey(),value="stub";
                        if(ports.contains(port)){
                            if(previous!=null){
                                if(!(previous.result().get(port) instanceof String code)||!code.matches("[A-Z][A-Z_0-9]{0,39}")){
                                    if(!port.equals("outcome"))return new Trace("DIVERGED",replay,repairs,List.copyOf(path),Workflow.hash(source.xml()));
                                }else value=code;
                            }else switch(port){
                                case "decision"->value="APPROVE";
                                case "verdict"->value=failed?"FAIL":"PASS";
                                case "route"->value="REVIEW";
                                case "reviewAction"->{
                                    if(scenario.equals("repair")&&type.equals(stage)&&repairs<rounds){value="INTEGRATE";repairs++;approved.clear();}
                                    else value="HUMAN";
                                }
                                case "nextRole"->value=Arrays.stream(ApprovalTransition.current(node,source.nodes().values()).settings().getOrDefault("roleScopes","").split(";"))
                                    .map(s->s.split("=",2)[0]).filter(r->!r.isBlank()&&!approved.contains(r))
                                    .map(r->r.toUpperCase(Locale.ROOT)).findFirst().orElse("COMPLETE");
                                default->value="COMPLETED";
                            }
                        }
                        if(port.equals("decision")&&op.startsWith("human.")){
                            if("APPROVE".equals(value))approved.add(node.role());else approved.clear();
                        }
                        vars.put(entry.getValue(),value);
                    }
                    tasks.complete(task.getId(),vars);
                    if(previous!=null)replay++;
                }
                return new Trace(status,replay,repairs,List.copyOf(path),Workflow.hash(source.xml()));
            }finally{engine.close();}
        }finally{capacity.release();}
    }
}
