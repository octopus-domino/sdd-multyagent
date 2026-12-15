package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.flowable.engine.RepositoryService;
import org.sdd.orchestrator.Workflow;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;

/** Checks the versioned template package and the exact deployed BPMN bytes. */
record MigrationProvenance(TemplateCatalog templates, RepositoryService repository) {
    Map<String,String> exactV2Members(){
        var pack=templates.packageFor("SDD_Pilot_Overview");
        if(pack.size()!=18||pack.stream().anyMatch(t->t.revision()!=2))
            throw BpmnMigrationCheckpoint.blocked("library-not-v2");
        Map<String,String> members=new TreeMap<>();
        for(var t:pack)members.put(t.id(),Workflow.hash(templates.xml(t.id())));
        return Collections.unmodifiableMap(members);
    }
    int migrationVersion(Bound source){
        if(source.nodes().values().stream().anyMatch(n->"stage.register".equals(n.operationKey())))throw BpmnMigrationCheckpoint.blocked("already-v5");
        if(source.nodes().values().stream().anyMatch(n->"collective.review".equals(n.operationKey())))return 5;
        if(source.nodes().values().stream().anyMatch(n->"agent.review".equals(n.operationKey())))return 4;
        return source.nodes().values().stream().anyMatch(n->"approval.plan".equals(n.operationKey()))?3:2;
    }
    String migrationRoot(int version){
        return switch(version){case 2->"SDD_Pilot_Overview";case 3->"SDD_Pilot_Team_Overview";case 4->"SDD_Pilot_Collective_Overview";case 5->"SDD_Pilot_Decisions_Overview";default->throw BpmnMigrationCheckpoint.blocked("target-version");};
    }
    Map<String,String> migrationMembers(int version){
        if(version==2)return exactV2Members();if(version==3)return exactV3Members();
        var pack=templates.packageFor(migrationRoot(version));
        if(pack.size()!=18||pack.stream().anyMatch(t->t.revision()!=version))throw BpmnMigrationCheckpoint.blocked("library-not-v"+version);
        Map<String,String> members=new TreeMap<>();
        for(var t:pack)members.put(t.id(),Workflow.hash(templates.xml(t.id())));
        return Collections.unmodifiableMap(members);
    }
    Map<String,String> exactV3Members(){
        var pack=templates.packageFor("SDD_Pilot_Team_Overview");
        if(pack.size()!=18)throw BpmnMigrationCheckpoint.blocked("library-not-v3");
        Map<String,String> members=new TreeMap<>();
        for(var t:pack)members.put(t.id(),Workflow.hash(templates.xml(t.id())));
        return Collections.unmodifiableMap(members);
    }
    Map<String,String> memberHashes(Publication publication){
        Map<String,String> out=new TreeMap<>();
        for(var member:publication.sourceMembers())if(out.putIfAbsent(member.key(),member.sha256())!=null)
            throw BpmnMigrationCheckpoint.blocked("package-members");
        if(!publication.sourceMembers().stream().anyMatch(m->m.draftId().equals(publication.draftId())&&Set.of("SDD_Pilot_Overview","SDD_Pilot_Team_Overview","SDD_Pilot_Collective_Overview","SDD_Pilot_Decisions_Overview").contains(m.key())))
            throw BpmnMigrationCheckpoint.blocked("package-root");
        return out;
    }
    void verifyDeployed(Publication pub){
        try(var in=repository.getProcessModel(pub.definitionId())){
            if(in==null)throw BpmnMigrationCheckpoint.blocked("definition-missing");
            byte[] raw=in.readNBytes(2_000_001);
            if(raw.length>2_000_000||!Workflow.hash(new String(raw,java.nio.charset.StandardCharsets.UTF_8)).equals(pub.compiledSha256()))
                throw BpmnMigrationCheckpoint.blocked("definition-hash");
        }catch(java.io.IOException ex){throw BpmnMigrationCheckpoint.blocked("definition-read");}
    }

    @Override public String toString(){return "MigrationProvenance";}
}
