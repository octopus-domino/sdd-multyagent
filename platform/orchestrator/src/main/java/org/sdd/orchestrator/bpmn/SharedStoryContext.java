package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.Work;

/** A run-local read model. The ordered work ledger and the original artifacts remain authoritative. */
record SharedStoryContext(Policy policy, String revision, Map<String,Object> board,
        @com.fasterxml.jackson.annotation.JsonIgnore ProductContext product) {
    SharedStoryContext(Policy policy,String revision,Map<String,Object> board){
        this(policy,revision,board,ProductContext.EMPTY);
    }
    // Reference data is deliberately outside modelBoard, checkpoint bindings and request serialization.
    Map<String,Object> modelBoard(){
        if(!"COMPACT".equals(policy.mode()))return board;
        var copy=new TreeMap<>(board);
        copy.remove("currentProducer");
        return copy;
    }
    // Preserve the full audit revision. Reuse additionally requires exact content, conversation,
    // policy, dependency revisions, execution facts, context package, role and model pins.
    String opinionKey(ObjectMapper mapper){
        // Accounting ceilings do not change the material, output budget or the reviewer contract.
        if(!"COMPACT".equals(policy.mode()))return revision;
        var reviewPolicy=List.of(policy.mode(),policy.reviewTokens(),policy.verify(),policy.targeted(),
            "SHADOW".equals(policy.strategy())?"ROLE":policy.strategy(),policy.expand());
        return Workflow.hash("compact-v3|"+(policy.mcpReads()>0?"mcp"+policy.mcpReads():"")+reviewPolicy+"|"+mapper.valueToTree(modelBoard()));
    }
    record Policy(String mode, int inputBytes, int reviewTokens, boolean verify, boolean targeted,String strategy,int tokenBudget,boolean reuse,
                  int stageBudget,int storyBudget,boolean expand,int mcpReads,int batchNodes) {
        Policy(String mode,int bytes,int tokens,boolean verify,boolean targeted,String strategy,int budget,boolean reuse,
               int stage,int story,boolean expand,int reads){
            this(mode,bytes,tokens,verify,targeted,strategy,budget,reuse,stage,story,expand,reads,8);
        }
        Policy(String mode,int bytes,int tokens,boolean verify,boolean targeted,String strategy,int budget,boolean reuse,
               int stage,int story,boolean expand){
            this(mode,bytes,tokens,verify,targeted,strategy,budget,reuse,stage,story,expand,0);
        }
        Policy(String mode,int bytes,int tokens,boolean verify,boolean targeted,String strategy,int budget,boolean reuse){
            this(mode,bytes,tokens,verify,targeted,strategy,budget,reuse,0,0,false);
        }
        Policy(String mode,int bytes,int tokens,boolean verify,boolean targeted){
            this(mode,bytes,tokens,verify,targeted,"ROLE",0,true);
        }
        static final Set<String> KEYS = Set.of("contextMode","inputBytes","reviewTokens","verifyChanges","targetedReview","fullStages","strategy","tokenBudget","reuse","stageBudget","storyBudget","expand","mcpReads","batchNodes","sandboxResource","buildModules","idleSeconds","stageTimeouts","adaptive","stageReserves","dispatchReserve","operationBudget","freshBudget","cacheBudget","outputBudget");
        static Policy read(Map<String,String> s) {
            // A run-only checkpoint, never accepted in a publication or in project defaults.
            if(s.containsKey("modelPin")){
                if(!"OBJECT".equals(s.get("strategy"))||!"launch".equals(s.get("modelPin"))&&!s.get("modelPin").matches("(0|[1-9][0-9]{0,8}):[a-f0-9]{64}"))
                    throw new IllegalArgumentException("modelPin");
                var copy=new TreeMap<>(s);copy.remove("modelPin");
                return read(copy);
            }
            AgentTiming.read(s,"");
            limit(s,"operationBudget");
            limit(s,"dispatchReserve");
            TokenLedger.earmarks(s);
            for(String key:TokenLedger.KEYS)limit(s,key);
            if(s.containsKey("adaptive")&&flag(s,"adaptive")&&!"COMPACT".equals(s.get("contextMode")))
                throw new IllegalArgumentException("adaptive");
            BuildModules.parse(s.get("buildModules"));
            if(!SnapshotTransfer.CAPACITY.containsKey(s.getOrDefault("sandboxResource","standard")))throw new IllegalArgumentException("sandboxResource");
            String mode = s.getOrDefault("contextMode","LEGACY");
            if (!Set.of("LEGACY","FULL","COMPACT").contains(mode) || !KEYS.containsAll(s.keySet()))
                throw new IllegalArgumentException("contextMode");
            if ("LEGACY".equals(mode) && s.keySet().stream().anyMatch(k -> !"contextMode".equals(k)))
                throw new IllegalArgumentException("contextMode");
            if (s.containsKey("fullStages")) {
                var stages=List.of(s.get("fullStages").split(",",-1));
                if (!"COMPACT".equals(mode) || !BpmnProductOperations.artifactTypes().containsAll(stages)
                    || new HashSet<>(stages).size()!=stages.size()) throw new IllegalArgumentException("fullStages");
            }
            String strategy=s.getOrDefault("strategy","ROLE");
            if(!Set.of("ROLE","GRAPH","SHADOW","OBJECT").contains(strategy)||!"COMPACT".equals(mode)&&!"ROLE".equals(strategy))
                throw new IllegalArgumentException("strategy");
            int reads=0;
            if(s.containsKey("mcpReads")){
                if(!Set.of("4","8","16","32").contains(s.get("mcpReads"))||s.containsKey("expand")&&flag(s,"expand"))
                    throw new IllegalArgumentException("mcpReads");
                reads=Integer.parseInt(s.get("mcpReads"));
            }
            if("OBJECT".equals(strategy)&&s.containsKey("fullStages"))throw new IllegalArgumentException("fullStages");
            if("OBJECT".equals(strategy)&&reads==0)throw new IllegalArgumentException("mcpReads");
            return new Policy(mode, number(s,"inputBytes",240000,16000,240000),
                number(s,"reviewTokens",2048,512,8192), flag(s,"verifyChanges"), flag(s,"targetedReview"),strategy,
                s.containsKey("tokenBudget")?number(s,"tokenBudget",64000,1000,240000):0,flag(s,"reuse"),
                limit(s,"stageBudget"),limit(s,"storyBudget"),s.containsKey("expand")&&flag(s,"expand"),reads,number(s,"batchNodes",8,1,8));
        }
        private static int limit(Map<String,String> s,String key){
            if(!s.containsKey(key))return 0;
            if(!s.get(key).matches("[1-9][0-9]{2,8}"))throw new IllegalArgumentException(key);
            return Integer.parseInt(s.get(key));
        }
        private static boolean flag(Map<String,String> s,String key) {
            return switch (s.getOrDefault(key,"true")) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException(key);
            };
        }
        private static int number(Map<String,String> s,String key,int fallback,int low,int high) {
            String raw=s.getOrDefault(key,Integer.toString(fallback));
            if (!raw.matches("batchNodes".equals(key)?"[1-8]":"[1-9][0-9]{2,5}")) throw new IllegalArgumentException(key);
            int value=Integer.parseInt(raw);
            if(value<low || value>high) throw new IllegalArgumentException(key);
            return value;
        }
    }
    static SharedStoryContext snapshot(ObjectMapper mapper, BpmnProductEvidence evidence, List<Work> history,
                                       UUID context, String type) {
        return snapshot(mapper,evidence,history,context,type,null);
    }
    static SharedStoryContext snapshot(ObjectMapper mapper,BpmnProductEvidence evidence,List<Work> history,
                                       UUID context,String type,RunPassport.Activation activation){
        Work pin=history.stream().filter(w -> "COMPLETE".equals(w.state()) && "knowledge.pin".equals(w.operation())
            && context.toString().equals(w.result().get("contextPackage"))).reduce((a,b)->b).orElseThrow(()->ApiError.invalid("bpmn-story-context-not-pinned"));
        JsonNode config=evidence.meta(pin).path("storySettings");
        if(activation!=null&&activation.contextId().equals(context))
            config=mapper.valueToTree(activation.policy());
        if(config.isMissingNode()) return null; // Existing publications retain the previous wire contract.
        Map<String,String> settings=new TreeMap<>();
        config.fields().forEachRemaining(e -> settings.put(e.getKey(),e.getValue().asText()));
        Policy policy=Policy.read(settings);
        if("LEGACY".equals(policy.mode())) return null;
        if (Arrays.asList(settings.getOrDefault("fullStages","").split(",")).contains(type)) {
            policy=new Policy("FULL",policy.inputBytes(),policy.reviewTokens(),policy.verify(),policy.targeted(),"ROLE",policy.tokenBudget(),policy.reuse(),policy.stageBudget(),policy.storyBudget(),false,policy.mcpReads(),policy.batchNodes());
        }
        var board=new TreeMap<String,Object>();
        var dependencies=evidence.dependencies(history,type);
        var inherited=HumanDecisionLedger.inherited(history,dependencies);
        if(!inherited.isEmpty())board.put("priorDecisions",inherited);
        board.put("stage",type);
        if(settings.containsKey("modelPin"))board.put("modelPin",settings.get("modelPin"));
        board.put("acceptedRevisions",new TreeMap<>(evidence.revisions(dependencies)));
        var decisions=new TreeMap<String,String>();
        var progress=new TreeMap<String,String>();
        for(Work w:history) {
            if(!"COMPLETE".equals(w.state())) continue;
            if("kaneo.story.read".equals(w.operation())) board.put("storyRevision",Objects.toString(w.result().get("revision"),""));
            String artifact=evidence.type(w);
            if(!BpmnProductOperations.artifactType(artifact)) continue;
            // Publish progress, never the contents of unrelated or superseded drafts.
            switch(w.operation()) {
                case "agent.execute","agent.rework","human.produce","human.rework","human.review","collective.integrate" -> {
                    progress.put(artifact,"DRAFT");
                    for(String later:new ArrayList<>(progress.keySet())) {
                        if(BpmnArtifactPolicy.current().dependencies(later).contains(artifact)) progress.put(later,"STALE");
                    }
                }
                case "artifact.accept" -> progress.put(artifact,"ACCEPTED");
                case "collective.plan" -> progress.put(artifact,"HUMAN".equals(w.result().get("reviewAction"))?"REVIEW":"REVISING");
                case "human.decide" -> {
                    if(!"APPROVE".equals(w.result().get("decision"))) progress.put(artifact,"RETURNED");
                }
                default -> { }
            }
            if(!type.equals(artifact)) continue;
            switch(w.operation()) {
                case "agent.execute","agent.rework","human.produce","human.rework","human.review","collective.integrate" -> {
                    decisions.clear();
                    board.remove("openDecisions");
                    board.put("currentProducer",w.taskId());
                }
                case "human.decide" -> decisions.put(evidence.meta(w).path("role").asText(),String.valueOf(w.result().get("decision")));
                case "collective.plan" -> {
                    JsonNode pending=evidence.meta(w).path("decisions");
                    if(pending.isArray() && !pending.isEmpty()) board.put("openDecisions",pending);
                }
                default -> { }
            }
        }
        board.put("progress",progress);
        if(!decisions.isEmpty()) board.put("humanDecisions",decisions);
        String revision=Workflow.hash(context+"|"+settings+"|"+mapper.valueToTree(board));
        var product=policy.mcpReads()>0?ProductContext.select(mapper,evidence,history,type):ProductContext.EMPTY;
        return new SharedStoryContext(policy,revision,Collections.unmodifiableMap(board),product);
    }
}
