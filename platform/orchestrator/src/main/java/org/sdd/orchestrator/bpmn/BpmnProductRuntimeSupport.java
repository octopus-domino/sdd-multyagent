package org.sdd.orchestrator.bpmn;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;

/** Capability admission and immutable execution evidence for the opt-in synthetic product profile. */
public final class BpmnProductRuntimeSupport {
    private BpmnProductRuntimeSupport(){}
    // Heap guards for materialization. Model calls and execution snapshots have separate budgets.
    static final int ARTIFACT_LIMIT=16<<20;
    static final int MAX_NODES=100_000,MAX_FILES=8192;
    public static final List<String> START_INPUTS=List.of("storyId","team","query","baseSha","reqTitle","planTitle");
    public static RuntimeAdmission.Check check(String xml,Map<String,String> assignments){
        try{
            var compiled=new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(xml,"ProductAdmission",assignments);
            Set<String> initial=new HashSet<>();START_INPUTS.forEach(x->initial.add(DraftProcessCompiler.variable(x)));
            Set<String> available=new HashSet<>(initial),required=new HashSet<>();
            Set<String> operations=new HashSet<>();
            for(Node node:compiled.nodes().values()){
                operations.add(node.operationKey());
                if("human.work".equals(node.operationKey())||node.outputs().values().stream().anyMatch(initial::contains))
                    throw new IllegalArgumentException("Unadmitted work or overwritten initial input");
                available.addAll(node.outputs().values());required.addAll(node.inputs().values());
            }
            if(!available.containsAll(required)||!operations.containsAll(Set.of("kaneo.story.read","product.ready")))
                throw new IllegalArgumentException("Missing input or product readiness gate");
            var pins=compiled.nodes().values().stream().filter(n->"knowledge.pin".equals(n.operationKey())).toList();
            boolean shared=pins.stream().anyMatch(n->!"LEGACY".equals(n.settings().getOrDefault("contextMode","LEGACY")));
            if(shared && (pins.size()!=1 || !operations.contains("collective.plan"))) {
                return new RuntimeAdmission.Check(false,List.of(new RuntimeAdmission.Issue("",
                    "Общая память требует одного шага закрепления знаний и коллективного процесса v4")),List.of());
            }
            var dataflow=BpmnDataflowAdmission.check(compiled,initial);
            if(!dataflow.isEmpty())return new RuntimeAdmission.Check(false,dataflow.stream()
                .map(problem->new RuntimeAdmission.Issue(problem.activity(),problem.message())).toList(),List.of());
            // Mandatory controls are independent of the team's chosen route.
            for(String type:BpmnProductOperations.artifactTypes()){
                Set<String> present=new HashSet<>();
                var plans=compiled.nodes().values().stream().filter(n->"approval.plan".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))).toList();
                if(plans.size()>1)throw new IllegalArgumentException("duplicate approval plan");
                if(plans.isEmpty()){
                    if(compiled.nodes().values().stream().anyMatch(n->type.equals(n.settings().get("artifactType"))&&BpmnCollectiveReview.OPERATIONS.contains(n.operationKey())))throw new IllegalArgumentException("collective approval plan missing");
                    for(Node node:compiled.nodes().values())if(type.equals(node.settings().get("artifactType"))){
                        if(!node.settings().getOrDefault("approvalScope","").isBlank())throw new IllegalArgumentException("scope requires an approval plan");
                        if("human.decide".equals(node.operationKey()))present.add(node.role());
                    }
                }else{
                    Node approval=plans.getFirst();
                    BpmnCollectiveReview.verifyGraph(compiled.nodes().values(),type,approval);
                    var scopes=BpmnReviewPlan.scopes(approval.settings().get("roleScopes"),type);
                    if("REQUIRED".equals(approval.settings().get("teamReview"))){
                        String material=approval.inputs().get("artifact");
                        var reviews=compiled.nodes().values().stream().filter(n->"agent.review".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))&&material.equals(n.inputs().get("artifact"))).toList();
                        if(reviews.size()!=2||!reviews.stream().map(Node::role).collect(java.util.stream.Collectors.toSet()).equals(BpmnPeerReview.ROLES)||
                            compiled.nodes().values().stream().filter(n->"review.plan".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))&&material.equals(n.inputs().get("artifact"))).count()!=1||
                            compiled.nodes().values().stream().filter(n->"agent.integrate".equals(n.operationKey())&&type.equals(n.settings().get("artifactType"))&&material.equals(n.inputs().get("artifact"))&&material.equals(n.outputs().get("artifact"))).count()!=1)
                            throw new IllegalArgumentException("missing independent team review controls");
                    }
                    for(Node node:compiled.nodes().values())if(type.equals(node.settings().get("artifactType"))&&Set.of("human.review","human.decide").contains(node.operationKey())){
                        String scope=node.settings().getOrDefault("approvalScope","");
                        if(scope.isBlank())continue; // e.g. an independent sandbox-failure decision, not a reusable approval
                        if(!scope.equals(scopes.get(node.role()))||!present.add(node.role()))
                            throw new IllegalArgumentException("approval plan and role scope disagree");
                    }
                    if(!present.equals(scopes.keySet()))throw new IllegalArgumentException("missing scoped human action");
                }
                if(!present.containsAll(BpmnProductEvidence.requiredRoles(type)))return new RuntimeAdmission.Check(false,
                    List.of(new RuntimeAdmission.Issue("","Mandatory approval roles missing for "+type)),List.of());
            }
            verifyTerminalGate(compiled.xml(),compiled.nodes());
            return new RuntimeAdmission.Check(true,List.of(),START_INPUTS);
        }catch(RuntimeException invalid){
            return new RuntimeAdmission.Check(false,List.of(new RuntimeAdmission.Issue("","Product package: invalid operation, assignment, mapping or missing readiness gate")),List.of());
        }
    }
    /** Every successful end must pass exactly one readiness gate; only terminal events may follow it. */
    private static void verifyTerminalGate(String xml,Map<String,Node> nodes){
        try{
            var gates=nodes.entrySet().stream().filter(e->"product.ready".equals(e.getValue().operationKey())).map(Map.Entry::getKey).toList();
            if(gates.size()!=1)throw new IllegalArgumentException("Expected one readiness gate");
            String gate=gates.getFirst();
            var factory=javax.xml.parsers.DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD,"");
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var document=factory.newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
            String ns="http://www.omg.org/spec/BPMN/20100524/MODEL";
            var flows=document.getElementsByTagNameNS(ns,"sequenceFlow");
            Map<String,List<String>> next=new HashMap<>();
            for(int i=0;i<flows.getLength();i++){
                var f=(org.w3c.dom.Element)flows.item(i);
                next.computeIfAbsent(f.getAttribute("sourceRef"),k->new ArrayList<>()).add(f.getAttribute("targetRef"));
            }
            Set<String> success=new HashSet<>();
            var ends=document.getElementsByTagNameNS(ns,"endEvent");
            for(int i=0;i<ends.getLength();i++){
                var end=(org.w3c.dom.Element)ends.item(i);
                if(end.getElementsByTagNameNS(ns,"terminateEventDefinition").getLength()==0)success.add(end.getAttribute("id"));
            }
            var starts=document.getElementsByTagNameNS(ns,"startEvent");
            if(starts.getLength()!=1||success.isEmpty())throw new IllegalArgumentException("Invalid product terminals");
            String start=((org.w3c.dom.Element)starts.item(0)).getAttribute("id");
            Set<String> seen=new HashSet<>();ArrayDeque<String> queue=new ArrayDeque<>();queue.add(start);
            while(!queue.isEmpty()){
                String id=queue.removeFirst();if(id.equals(gate)||!seen.add(id))continue;
                if(success.contains(id))throw new IllegalArgumentException("Readiness gate bypass");
                queue.addAll(next.getOrDefault(id,List.of()));
            }
            List<String> after=next.getOrDefault(gate,List.of());
            if(after.isEmpty()||!success.containsAll(after))throw new IllegalArgumentException("Readiness gate must be terminal");
        }catch(Exception e){throw new IllegalArgumentException("Invalid product terminal gate",e);}
    }
    public static UUID operationId(UUID run,String taskId){
        return UUID.nameUUIDFromBytes((run+"|"+taskId).getBytes(StandardCharsets.UTF_8));
    }
    public static Map<String,Object> storedResult(Map<String,Object> outputs,Map<String,Object> evidence){
        if(outputs.containsKey("_sdd"))throw new IllegalArgumentException("Reserved evidence field");
        Map<String,Object> result=new LinkedHashMap<>(outputs);result.put("_sdd",Map.copyOf(evidence));return result;
    }
}
