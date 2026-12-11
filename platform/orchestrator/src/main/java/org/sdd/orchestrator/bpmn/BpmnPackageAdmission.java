package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnPackageCompiler.Source;

/** Snapshot-level check; check and deploy use the identical saved package, not the current browser XML. */
public final class BpmnPackageAdmission {
    private BpmnPackageAdmission(){}
    public record Issue(UUID draftId,String activity,String message){}
    public record Check(boolean ready,List<Issue> issues,Map<UUID,Integer> versions,List<String> requiredInputs){}
    public record Candidate(Check check,BpmnPackageCompiler.Expanded expanded){}
    public static Candidate prepare(UUID root,List<ProcessDraftStore.Draft> drafts){
        return prepare(root,drafts,Map.of());
    }
    public static Candidate prepare(UUID root,List<ProcessDraftStore.Draft> drafts,Map<String,String> productAssignments){
        Map<UUID,Integer> versions=new LinkedHashMap<>();
        List<Source> sources=new ArrayList<>();
        List<Issue> issues=new ArrayList<>();
        Source main=null;
        for(var d:drafts){
            versions.put(d.id(),d.version());
            if(!Workflow.hash(d.xml()).equals(d.sha256()))throw new IllegalStateException("Source revision digest mismatch");
            var s=new Source(d.id(),d.templateId()==null?"custom_"+d.id().toString().replace("-",""):d.templateId(),d.version(),d.sha256(),d.xml());
            if(d.id().equals(root))main=s;
            sources.add(s);
        }
        if(main==null)throw new IllegalArgumentException("Package root missing");
        BpmnPackageCompiler.Expanded expanded;
        try{expanded=new BpmnPackageCompiler().expand(main,sources);}
        catch(RuntimeException invalid){
            // Report missing mappings or unsupported operations from every member; never silently drop a child.
            for(var d:drafts)for(var problem:RuntimeAdmission.check(d.xml()).issues())
                issues.add(new Issue(d.id(),problem.activity(),problem.message()));
            issues.add(new Issue(root,"","Пакет не скомпилирован: проверьте связи подпроцессов, их входы, выходы и результаты завершения."));
            return new Candidate(new Check(false,List.copyOf(issues),Map.copyOf(versions),List.of()),null);
        }
        RuntimeAdmission.Check actual=RuntimeAdmission.check(expanded.xml());
        if(!actual.ready()&&!productAssignments.isEmpty())actual=BpmnProductRuntimeSupport.check(expanded.xml(),productAssignments);
        for(var item:actual.issues()){
            var origin=expanded.origins().get(item.activity());
            issues.add(new Issue(origin==null?root:origin.draftId(),origin==null?item.activity():origin.activityId(),item.message()));
        }
        return new Candidate(new Check(actual.ready(),List.copyOf(issues),Map.copyOf(versions),actual.requiredInputs()),expanded);
    }
}
