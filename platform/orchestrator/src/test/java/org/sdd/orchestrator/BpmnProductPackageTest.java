package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.sdd.orchestrator.bpmn.*;
import static org.junit.jupiter.api.Assertions.*;

class BpmnProductPackageTest {
    @Test void exactProductPackageCompilesWithPinnedRoleAssignments()throws Exception{
        var catalog=new TemplateCatalog(new ObjectMapper());
        var members=catalog.packageFor("SDD_Pilot_Overview");
        var sources=members.stream().map(t->new BpmnPackageCompiler.Source(UUID.randomUUID(),t.id(),t.revision(),Workflow.hash(catalog.xml(t.id())),catalog.xml(t.id()))).toList();
        var expanded=new BpmnPackageCompiler().expand(sources.getFirst(),sources);
        var assignments=new HashMap<String,String>();
        for(String role:List.of("product","analyst","architect","lead","developer","peer","qa","sdet","devops","operations","security"))assignments.put(role,role+"-reviewer");
        var admission=BpmnProductRuntimeSupport.check(expanded.xml(),assignments);
        assertTrue(admission.ready(),()->admission.issues().toString());
        assertFalse(RuntimeAdmission.check(expanded.xml()).ready());
        var compiled=new DraftProcessCompiler(BpmnProductOperations.definitions()).compileProduct(expanded.xml(),"CalculatorProduct",assignments);
        var operations=compiled.nodes().values().stream().map(n->n.operationKey()).collect(java.util.stream.Collectors.toSet());
        assertTrue(operations.containsAll(Set.of("agent.execute","agent.rework","human.review","human.decide","artifact.validate","approval.plan","artifact.accept","git.commit","git.pr.await","sandbox.test","kaneo.task.completePr","product.ready")));
        assertEquals(16,compiled.nodes().values().stream().filter(n->"approval.plan".equals(n.operationKey())).count());
        for(var n:compiled.nodes().values())if("approval.plan".equals(n.operationKey()))
            assertTrue(BpmnReviewPlan.scopes(n.settings().get("roleScopes"),n.settings().get("artifactType")).keySet()
                .containsAll(BpmnProductEvidence.requiredRoles(n.settings().get("artifactType"))));
        assertFalse(compiled.xml().contains("delegateExpression"));
    }
}
