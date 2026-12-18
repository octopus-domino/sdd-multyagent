package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.common.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** Binds a pinned product execution to its claim, progress, effects and cost ledger. */
record RunExecutionFactory(RunStore runStore, JdbcTemplate jdbc, ObjectMapper mapper,
                           ProjectRegistry projects, RunMemoryStore memory, BpmnProductService product) {
    static void appendEffects(JdbcTemplate jdbc,Access.Identity actor,String team,UUID id,String task,UUID claim,String entry){
        if(jdbc.update("""
            UPDATE orchestration.bpmn_work_order SET
              result_data=coalesce(result_data,'{}'::jsonb) || jsonb_build_object('_sdd',
                coalesce(result_data->'_sdd','{}'::jsonb) || jsonb_build_object('effects',
                coalesce(result_data#>'{_sdd,effects}','[]'::jsonb) || CAST(? AS jsonb))),
              lease_until=now()+interval '30 minutes'
            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
            AND claim_token=? AND lease_until>now()
            """,entry,actor.scope(),team,id,task,claim)!=1)throw RunStore.conflict();
    }
    /** Release the team transaction before any HTTP call. Probe the same pins as the worker. */
    void preflight(Access.Identity actor,String team,UUID id){
        var receipt=runStore.scoped(actor,team,()->projects.receipt(actor.scope(),team,id));
        if(receipt!=null&&!product.matches(team,receipt.snapshot().profile()))
            throw new ApiError(HttpStatus.CONFLICT,"bpmn-project-profile-mismatch");
        product.integrations().preflight(receipt==null?projects.defaults(null):product.runSettings(receipt.snapshot()));
    }
    BpmnProductService execution(Access.Identity actor,String team,UUID id,String task,UUID claim){
        var receipt=runStore.scoped(actor,team,()->projects.receipt(actor.scope(),team,id));
        if(receipt!=null&&!product.matches(team,receipt.snapshot().profile()))throw new ApiError(HttpStatus.CONFLICT,"bpmn-project-profile-mismatch");
        var activation=runStore.scoped(actor,team,()->memory.read(actor.scope(),team,id));
        var settings=receipt==null?projects.defaults(null):product.runSettings(receipt.snapshot());
        // A prepared passport may predate the runtime defaults. Never infer v7 from a project name.
        boolean focused=receipt!=null&&settings.publicationId()!=null&&runStore.scoped(actor,team,()->
            FocusedPolicy.matches(runStore.bound(actor.scope(),team,settings.publicationId())));
        var limits=FocusedPolicy.limits(activation==null?settings.memory():activation.policy(),focused&&activation==null);
        var guidance=runStore.scoped(actor,team,()->{
            var store=runStore.practice(actor,team);
            return store.get(store.binding(id).effective(task));
        });
        // Resolve once per claimed operation. An edit elsewhere cannot mutate the in-flight model.
        var modelPin=activation==null?null:activation.policy().get("modelPin");
        var bound=modelPin==null||modelPin.equals("launch")?null:runStore.scoped(actor,team,()->
            new ProductGraphStore(jdbc,mapper,actor.scope(),team,receipt.snapshot().projectId()).bind(modelPin,false));
        return product.forRun(settings,activation,new RunPassport.Account(){
            private final ObjectLedger.Claim pinnedObjects=new ObjectLedger(jdbc,mapper,actor.scope(),team,id).new Claim();
            public List<ObjectLedger.Entry> objects(SharedStoryContext context,com.fasterxml.jackson.databind.JsonNode data){
                return runStore.scoped(actor,team,()->{
                    var rows=new ArrayList<>(pinnedObjects.snapshot(context,data));
                    if(bound!=null&&modelPin.equals(context.board().get("modelPin")))rows.addAll(bound);
                    else if(receipt!=null&&receipt.snapshot().projectId()!=null)
                        rows.addAll(ProductGraphStore.pinned(jdbc,mapper,actor.scope(),team,id));
                    return rows;
                });
            }
            public ProjectRegistry.Settings module(UUID project,int version){
                return runStore.scoped(actor,team,()->projects.list(project).stream().filter(r->r.version()==version)
                    .findFirst().orElseThrow(()->ApiError.invalid("bpmn-module-project")).settings());
            }
            public TeamPractice.Revision practice(){return guidance;}
            public EffectJournal effects(){
                if(claim==null)return EffectJournal.NONE;
                return new EffectJournal(){
                    public List<Event> events(){
                        return runStore.scoped(actor,team,()->mapper.convertValue(EffectJournal.rows(runStore.work(actor.scope(),team,id,task).result()),
                            new com.fasterxml.jackson.core.type.TypeReference<List<Event>>(){}));
                    }
                    public void append(UUID operation,String phase,String reference){
                        runStore.scoped(actor,team,()->{
                            String entry=runStore.encode(List.of(EffectJournal.event(operation,phase,reference,actor.id())));
                            appendEffects(jdbc,actor,team,id,task,claim,entry);
                            return null;
                        });
                    }
                };
            }
            public String sessionScope(){
                return org.sdd.orchestrator.Workflow.hash(mapper.valueToTree(List.of(actor.scope(),team,id)).toString());
            }
            public String taskKey(){return org.sdd.orchestrator.Workflow.hash(id+"|"+task);}
            public DocumentAssembly.Store assembly(){
                if(claim==null)return null;
                return new DocumentAssembly.Store(){
                    public void issue(String path,String type,int length){
                        effects().append(BpmnProductRuntimeSupport.operationId(id,task),"ASSEMBLY",
                            path+" · "+type+" · размер "+length);
                    }
                    public String load(){
                        return runStore.scoped(actor,team,()->jdbc.queryForObject("""
                            SELECT coalesce(assembly_body,assembly::text) FROM orchestration.bpmn_work_order
                            WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                            AND claim_token=? AND lease_until>now()
                            """,String.class,actor.scope(),team,id,task,claim));
                    }
                    public void save(String value){
                        runStore.scoped(actor,team,()->{
                            if(jdbc.update("""
                                UPDATE orchestration.bpmn_work_order SET assembly=CAST(? AS jsonb),lease_until=now()+interval '30 minutes'
                                WHERE scope=? AND team_id=? AND instance_id=? AND task_id=? AND state='CLAIMED'
                                AND claim_token=? AND lease_until>now()
                                """,value,actor.scope(),team,id,task,claim)!=1)throw RunStore.conflict();
                            return null;
                        });
                    }
                };
            }
            public List<RunPassport.Usage> totals(){
                return runStore.scoped(actor,team,()->memory.usage(actor.scope(),team,id));
            }
            public void operationBudget(int limit){
                runStore.scoped(actor,team,()->{memory.checkOperation(actor.scope(),team,id,task,limit);return null;});
            }
            public Map<String,String> timingPolicy(){return limits;}
            public UUID dispatchId(String op){
                // The dispatch primary key fences concurrent duplicate sends. Retries have a new claim.
                if(!focused||claim==null||task==null||!"collective.review".equals(op))return UUID.randomUUID();
                return UUID.nameUUIDFromBytes((claim+"|"+task+"|"+op).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            public boolean focused(){return focused;}
            public Runnable startTimer(org.sdd.common.CodexTiming timing){
                return AgentTiming.start(new AgentTiming.Key(actor.scope(),team,id,task),timing);
            }
            public Set<String> checkpointTransports(){
                return product.checkpointTransports();
            }
            public void dispatch(UUID dispatch,String role,String stage,String op,String strategy,int bytes){
                String epoch=(activation==null?"initial":activation.createdAt()+"|"+activation.checkpoint())+"|objects-v2";
                runStore.scoped(actor,team,()->{memory.dispatch(actor.scope(),team,id,task,dispatch,role,stage,op,epoch,strategy,bytes);return null;});
            }
            public void trace(UUID dispatch,RunPassport.Trace trace,String pages){
                runStore.scoped(actor,team,()->{memory.trace(actor.scope(),team,id,dispatch,trace,pages);return null;});
            }
            public void accept(RunPassport.Meter usage){
                runStore.scoped(actor,team,()->{memory.record(actor.scope(),team,id,usage);return null;});
            }
        });
    }

    @Override public String toString(){return "RunExecutionFactory";}
}
