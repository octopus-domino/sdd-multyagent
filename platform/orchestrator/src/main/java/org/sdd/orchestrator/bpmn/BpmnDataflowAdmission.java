package org.sdd.orchestrator.bpmn;

import java.io.StringReader;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.Node;

/** Definite assignment on all reachable paths of the admitted sequential, exclusive and structured parallel BPMN subset. */
public final class BpmnDataflowAdmission {
    private static final String B=DraftProcessCompiler.BPMN;
    private BpmnDataflowAdmission(){}
    public record Problem(String activity,String message){}
    public static List<Problem> check(DraftProcessCompiler.Compiled compiled,Set<String> initial){
        try{
            var factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            var document=factory.newDocumentBuilder().parse(new InputSource(new StringReader(compiled.xml())));
            var process=(Element)document.getElementsByTagNameNS(B,"process").item(0);
            Map<String,Element> activities=new LinkedHashMap<>();
            Map<String,List<String>> incoming=new HashMap<>();
            List<Element> flows=new ArrayList<>();
            String start=null;
            for(var item=process.getFirstChild();item!=null;item=item.getNextSibling())if(item instanceof Element e){
                String type=e.getLocalName(),id=e.getAttribute("id");
                if("sequenceFlow".equals(type)){flows.add(e);incoming.computeIfAbsent(e.getAttribute("targetRef"),k->new ArrayList<>()).add(e.getAttribute("sourceRef"));}
                else{
                    activities.put(id,e);
                    if("startEvent".equals(type))start=id;
                }
            }
            if(start==null)return List.of(new Problem("","Missing start event"));
            var joins=new HashSet<String>();
            var problemsInForks=ParallelWork.check(activities,incoming,flows,compiled.nodes(),joins);
            if(!problemsInForks.isEmpty())return problemsInForks;
            Set<String> universe=new HashSet<>(initial);compiled.nodes().values().forEach(n->universe.addAll(n.outputs().values()));
            Map<String,Set<String>> in=new HashMap<>(),out=new HashMap<>();
            for(String id:activities.keySet()){in.put(id,new HashSet<>(universe));out.put(id,new HashSet<>(universe));}
            in.put(start,new HashSet<>(initial));out.put(start,new HashSet<>(initial));
            boolean changed;
            // Greatest fixed point for definite assignment; intersection at every exclusive merge.
            do{
                changed=false;
                for(String id:activities.keySet()){
                    Set<String> before=new HashSet<>(universe);
                    if(id.equals(start))before=new HashSet<>(initial);
                    else{
                        List<String> predecessors=incoming.getOrDefault(id,List.of());
                        if(predecessors.isEmpty())return List.of(new Problem(id,"Missing predecessor"));
                        if(joins.contains(id)){
                            // AND waits for every arrival, so all distinct outputs are available.
                            before.clear();
                            for(String predecessor:predecessors)before.addAll(out.get(predecessor));
                        }else for(String predecessor:predecessors)before.retainAll(out.get(predecessor));
                    }
                    Set<String> after=new HashSet<>(before);
                    Node work=compiled.nodes().get(id);if(work!=null)after.addAll(work.outputs().values());
                    changed|=!before.equals(in.put(id,before));changed|=!after.equals(out.put(id,after));
                }
            }while(changed);
            List<Problem> problems=new ArrayList<>();
            for(Node node:compiled.nodes().values()){
                for(var entry:node.inputs().entrySet())if(!in.get(node.activityId()).contains(entry.getValue()))
                    problems.add(new Problem(node.activityId(),"Input "+entry.getKey()+" is not produced on every incoming path"));
            }
            for(Element flow:flows){
                var conditions=flow.getElementsByTagNameNS(B,"conditionExpression");
                if(conditions.getLength()==0)continue;
                String expression=conditions.item(0).getTextContent();
                var match=java.util.regex.Pattern.compile("^\\$\\{(sddv_[a-f0-9]+) (?:==|!=) '[A-Z][A-Z0-9_]{0,39}'\\}$").matcher(expression);
                if(!match.matches()||!out.get(flow.getAttribute("sourceRef")).contains(match.group(1)))
                    problems.add(new Problem(flow.getAttribute("id"),"Gateway condition reads a value not produced on every incoming path"));
            }
            if(compiled.nodes().values().stream().anyMatch(n->Set.of("stage.register","stage.receive").contains(n.operationKey())))
                verifyDecisionRoutes(compiled.nodes(),activities,flows,incoming,problems);
            return List.copyOf(problems);
        }catch(Exception invalid){return List.of(new Problem("","Invalid executable dataflow"));}
    }

    /** Reject disconnected receipts and a FINAL edge accidentally wired back to an agent. */
    private static void verifyDecisionRoutes(Map<String,Node> nodes,Map<String,Element> activities,List<Element> flows,
                                              Map<String,List<String>> incoming,List<Problem> problems){
        Map<String,List<Element>> out=new HashMap<>();
        for(Element f:flows)out.computeIfAbsent(f.getAttribute("sourceRef"),k->new ArrayList<>()).add(f);
        for(String type:BpmnProductOperations.artifactTypes()){
            var stage=nodes.values().stream().filter(n->type.equals(n.settings().get("artifactType"))).toList();
            Map<String,Node> steps=new HashMap<>();
            for(String key:List.of("stage.receive","stage.register","agent.execute","approval.plan","artifact.validate")){
                var matches=stage.stream().filter(n->key.equals(n.operationKey())).toList();
                if(matches.size()==1)steps.put(key,matches.getFirst());
            }
            if(steps.size()!=5){
                problems.add(new Problem(type,"Этапу нужны получение замечаний, подготовка, проверка, регистрация решения и план согласования"));
                continue;
            }
            Node register=steps.get("stage.register"),receive=steps.get("stage.receive"),produce=steps.get("agent.execute"),plan=steps.get("approval.plan");
            if(!List.of(receive.activityId()).equals(incoming.get(produce.activityId()))||
                !receive.inputs().get("task").equals(produce.inputs().get("task")))
                problems.add(new Problem(receive.activityId(),"Перед созданием документа необходимо получить поручения по этой задаче"));
            var validate=steps.get("artifact.validate");
            if(Set.of("code","automated-tests").contains(type)){
                boolean required=validate.settings().containsKey("developerTests");
                if(nodes.values().stream().filter(n->Set.of("code","automated-tests").contains(n.settings().getOrDefault("artifactType",""))
                    &&Set.of("agent.execute","agent.rework","collective.integrate","artifact.validate").contains(n.operationKey()))
                    .anyMatch(n->n.settings().containsKey("developerTests")!=required))
                    problems.add(new Problem(validate.activityId(),"Для кода и автотестов нужен единый режим модульных тестов разработчика"));
            }
            var validOut=out.getOrDefault(validate.activityId(),List.of());
            String validGate=validOut.size()==1?validOut.getFirst().getAttribute("targetRef"):"";
            var pass=out.getOrDefault(validGate,List.of()).stream().filter(f->register.activityId().equals(f.getAttribute("targetRef"))&&
                ("$"+"{"+validate.outputs().get("verdict")+" == 'PASS'}").equals(f.getTextContent().strip())).count();
            if(pass!=1||!List.of(validGate).equals(incoming.get(register.activityId()))||!validate.inputs().equals(plan.inputs()))
                problems.add(new Problem(register.activityId(),"Регистрация решения допускается только после PASS этой редакции"));
            String policy=BpmnCollectiveReview.policyOf(plan);
            if(policy.isBlank()||!policy.equals(BpmnCollectiveReview.policyOf(register))||!register.inputs().equals(plan.inputs())){
                problems.add(new Problem(register.activityId(),"Регистрация и согласование должны использовать один документ и одну команду"));
                continue;
            }
            String reviewer=BpmnCollectiveReview.policy(policy).reviewers().getFirst();
            var routes=out.getOrDefault(register.activityId(),List.of());
            if(routes.size()!=1){problems.add(new Problem(register.activityId(),"После регистрации нужен шлюз решения"));continue;}
            String gate=routes.getFirst().getAttribute("targetRef");
            var branch=activities.get(gate);
            Set<String> valid=new HashSet<>();
            for(Element edge:out.getOrDefault(gate,List.of())){
                String target=edge.getAttribute("targetRef");
                if(edge.getAttribute("id").equals(branch.getAttribute("default"))&&"endEvent".equals(activities.get(target).getLocalName()))valid.add("STOP");
                var condition=edge.getElementsByTagNameNS(B,"conditionExpression");
                if(condition.getLength()!=1)continue;
                String expr=condition.item(0).getTextContent();
                String prefix="$"+"{"+register.outputs().get("route")+" == '";
                if(expr.equals(prefix+"FINAL'}")&&plan.activityId().equals(target))valid.add("FINAL");
                if(expr.equals(prefix+"REVIEW'}")&&stage.stream().anyMatch(n->n.activityId().equals(target)&&
                    "collective.review".equals(n.operationKey())&&reviewer.equals(n.role())))valid.add("REVIEW");
            }
            if(!"exclusiveGateway".equals(branch.getLocalName())||!List.of(register.activityId()).equals(incoming.get(gate))||
                valid.size()!=3||out.get(gate).size()!=3)
                problems.add(new Problem(gate,"FINAL должен вести к согласованиям, REVIEW к первому рецензенту, прочие исходы к остановке"));
        }
    }
}
