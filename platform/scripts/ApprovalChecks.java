import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.sdd.orchestrator.ApprovalPolicy;
import org.sdd.orchestrator.ApprovalGraph;
import org.sdd.orchestrator.ApprovalState;
import org.sdd.orchestrator.Workflow;

/** Чистые проверки политики, графа и XML. Flowable и БД здесь не запускаются. */
public final class ApprovalChecks {
    private static int checks;
    private static void check(boolean value){if(!value)throw new AssertionError("check "+checks);checks++;}
    private static void rejects(Runnable action){try{action.run();throw new AssertionError("expected rejection");}catch(IllegalArgumentException expected){checks++;}}
    private static ApprovalPolicy.Rule changed(ApprovalPolicy.Rule r,List<String> reviewers,String mode,int due,int reminder,boolean arch,boolean security) {
        return new ApprovalPolicy.Rule(r.owner(),reviewers,arch,r.externalReviewer(),security,mode,due,reminder,r.escalationHours(),r.escalationRole(),r.delegation());
    }
    private static ApprovalGraph.Unit unit(String key,String text,String route,int attempt,String... deps) {
        return new ApprovalGraph.Unit(key,"TEST",key,attempt,Workflow.hash(text),Workflow.hash(route),List.of(deps));
    }
    private static org.w3c.dom.Document xml(String text) throws Exception {
        DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    public static void main(String[] args) throws Exception {
        var defaults=ApprovalPolicy.defaults();
        Map<String,String> assignees=new LinkedHashMap<>();
        Map<String,Set<String>> directory=new LinkedHashMap<>();
        for(String role:ApprovalPolicy.ROLES){assignees.put(role,role+"-human");directory.put(role+"-human",Set.of(role));}
        var config=new ApprovalPolicy.Config(defaults,assignees);
        ApprovalPolicy.validate(config,directory);check(defaults.size()==17);
        var code=defaults.get("CODE");
        check(code.owner().equals("lead"));
        check(code.reviewers().containsAll(List.of("peer","qa")));
        check(!ApprovalPolicy.route("CODE",code,false,false,false).reviewers().contains("architect"));
        check(ApprovalPolicy.route("CODE",code,true,false,false).reviewers().contains("architect"));
        check(ApprovalPolicy.route("CODE",code,false,false,true).reviewers().contains("security"));
        check(!ApprovalPolicy.route("CODE",code,false,false,false).reviewers().contains("security"));
        check(ApprovalPolicy.route("API",defaults.get("API"),true,true,true).externalEvidence());
        check(ApprovalPolicy.route("ARCHITECTURE_MODEL",defaults.get("ARCHITECTURE_MODEL"),true,true,true).externalEvidence());
        Map<String,ApprovalPolicy.Rule> bad=new LinkedHashMap<>(defaults);
        bad.put("CODE",changed(code,List.of("peer"),"PARALLEL",24,60,true,true));
        rejects(()->ApprovalPolicy.validate(new ApprovalPolicy.Config(bad,assignees),directory));
        bad.put("CODE",changed(code,code.reviewers(),"PARALLEL",24,60,false,true));
        rejects(()->ApprovalPolicy.validate(new ApprovalPolicy.Config(bad,assignees),directory));
        bad.put("CODE",changed(code,code.reviewers(),"PARALLEL",24,60,true,false));
        rejects(()->ApprovalPolicy.validate(new ApprovalPolicy.Config(bad,assignees),directory));
        bad.put("CODE",changed(code,code.reviewers(),"PARALLEL",1,61,true,true));
        rejects(()->ApprovalPolicy.validate(new ApprovalPolicy.Config(bad,assignees),directory));
        bad.put("CODE",changed(code,List.of("qa","peer"),"SEQUENTIAL",1,60,true,true));
        ApprovalPolicy.validate(new ApprovalPolicy.Config(bad,assignees),directory);
        check(ApprovalPolicy.route("CODE",bad.get("CODE"),true,false,true).reviewers().getFirst().equals("qa"));
        Map<String,String> wrong=new LinkedHashMap<>(assignees);
        wrong.put("peer","developer-human");directory.put("developer-human",Set.of("developer","peer"));
        rejects(()->ApprovalPolicy.validate(new ApprovalPolicy.Config(defaults,wrong),directory));
        wrong.put("peer","qa-human");directory.put("qa-human",Set.of("qa","peer"));
        rejects(()->ApprovalPolicy.validate(new ApprovalPolicy.Config(defaults,wrong),directory));
        UUID policy=UUID.fromString("00000000-0000-4000-8000-000000000001");
        var dmn=xml(ApprovalPolicy.dmn(policy,config));
        check(dmn.getElementsByTagNameNS("*","rule").getLength()==17*8);
        check(dmn.getElementsByTagNameNS("*","input").getLength()==4);
        check(dmn.getElementsByTagNameNS("*","output").getLength()==10);
        check(xml(ApprovalPolicy.bpmn(policy,false)).getElementsByTagNameNS("*","multiInstanceLoopCharacteristics").item(0).getAttributes().getNamedItem("isSequential").getNodeValue().equals("false"));
        check(xml(ApprovalPolicy.bpmn(policy,true)).getElementsByTagNameNS("*","multiInstanceLoopCharacteristics").item(0).getAttributes().getNamedItem("isSequential").getNodeValue().equals("true"));
        check(xml(ApprovalPolicy.bpmn(policy,true)).getElementsByTagNameNS("*","BPMNShape").getLength()==4);
        var a=unit("a","A","route",1);var b=unit("b","B","route",2,"a");var c=unit("c","C","route",3,"b");var d=unit("d","D","route",4);
        var before=ApprovalGraph.revisions(List.of(a,b,c,d),"policy");
        check(ApprovalGraph.affected(before,ApprovalGraph.revisions(List.of(d,c,b,a),"policy")).isEmpty());
        check(ApprovalGraph.affected(before,ApprovalGraph.revisions(List.of(unit("a","A2","route",5),b,c,d),"policy")).equals(List.of("a","b","c")));
        check(ApprovalGraph.affected(before,ApprovalGraph.revisions(List.of(a,unit("b","B","new-route",5,"a"),c,d),"policy")).equals(List.of("b","c")));
        check(ApprovalGraph.affected(before,ApprovalGraph.revisions(List.of(unit("a","A","route",9),b,c,d),"policy")).isEmpty());
        check(ApprovalGraph.affected(before,ApprovalGraph.revisions(List.of(a,b,c,d),"new-policy")).size()==4);
        rejects(()->ApprovalGraph.revisions(List.of(a,a),"policy"));
        rejects(()->ApprovalGraph.revisions(List.of(b),"policy"));
        rejects(()->ApprovalGraph.revisions(List.of(unit("a","A","route",1,"b"),b),"policy"));
        var slot=new ApprovalState.Slot("qa","qa-human","qa-human",null,"WAITING",null,false,false);
        var due=Instant.parse("2026-01-01T12:00:00Z");
        var task=slot.withTask("task",due);
        check(task.status().equals("PENDING")&&task.dueAt().equals(due.toString()));
        var delegated=task.notified(true,true).delegated("qa-other");
        check(delegated.role().equals("qa")&&delegated.original().equals("qa-human")&&delegated.dueAt().equals(task.dueAt()));
        check(!delegated.reminded()&&delegated.escalated());
        check(delegated.decided("REJECT").status().equals("REJECT"));
        System.out.println("PASS: "+checks+" approval assertions");
    }
}
