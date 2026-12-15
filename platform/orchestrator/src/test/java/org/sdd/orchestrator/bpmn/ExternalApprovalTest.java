package org.sdd.orchestrator.bpmn;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.sdd.orchestrator.bpmn.BpmnOperationContract.*;
import org.sdd.orchestrator.bpmn.BpmnProcessRuntime.*;

class ExternalApprovalTest {
    private static Node node(String operation,String mode) {
        return new Node("a",Kind.HUMAN,"analyst",operation,1,Map.of(),Map.of(),"",
            Map.of("artifactType","requirements","externalApproval",mode),"EXISTING");
    }

    @Test void onlyReviewAndDecisionMayRequireExternalEvidence(){
        for(String op:List.of("human.review","human.decide")){
            BpmnProductOperations.validateSettings(node(op,"REQUIRED"));
            assertThrows(IllegalArgumentException.class,()->BpmnProductOperations.validateSettings(node(op,"off")));
        }
        assertThrows(IllegalArgumentException.class,()->BpmnProductOperations.validateSettings(node("human.produce","REQUIRED")));
    }

    private static String sign(KeyPair key,String... fields) throws Exception {
        var signer=Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(String.join("\n",fields).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signer.sign());
    }

    @Test void gateRequiresBothSignaturesBeforeFinish() throws Exception {
        var gen=KeyPairGenerator.getInstance("Ed25519");
        var ci=gen.generateKeyPair();
        var external=gen.generateKeyPair();
        var store=mock(RunStore.class);
        var transitions=mock(RunTransitions.class);
        var executions=mock(RunExecutionFactory.class);
        var product=mock(BpmnProductService.class);
        var service=new RunHumanActions(store,transitions,executions,null,product,null,null,
            Base64.getEncoder().encodeToString(ci.getPublic().getEncoded()),"",
            Base64.getEncoder().encodeToString(external.getPublic().getEncoded()));
        var actor=new Access.Identity("analyst","demo",Set.of("approve:analyst"));
        var run=UUID.randomUUID();
        var pub=UUID.randomUUID();
        var row=new Instance(run,pub,"engine","story","owner","ACTIVE","");
        var bound=new Bound(null,Map.of("a",node("human.review","REQUIRED")));
        String hash="a".repeat(64),challenge="b".repeat(64),base="1".repeat(40),head="2".repeat(40),artifact="{}";
        var work=new Work("t","a","human.review","HUMAN","analyst","PENDING",Map.of("artifact",artifact),
            hash,Map.of("handoff",Map.of("actor","analyst","challenge",challenge)),"");
        when(store.scoped(eq(actor),eq("team"),any())).thenAnswer(call->((Supplier<?>)call.getArgument(2)).get());
        when(store.instance("demo","team",run)).thenReturn(row);
        when(store.bound("demo","team",pub)).thenReturn(bound);
        when(store.work("demo","team",run,"t")).thenReturn(work);
        when(transitions.productProfile(actor,"team",null)).thenReturn(true);
        when(executions.execution(actor,"team",run,null,null)).thenReturn(product);
        when(product.human(null,actor,artifact,"APPROVE","",Map.of())).thenReturn(
            new BpmnProductService.Result(Map.of("decision","APPROVE"),Map.of(),false));
        long now=Instant.now().getEpochSecond();
        String digest=HandoffProof.digest(artifact);
        String pass=sign(ci,"sdd-ci-v1",challenge,base,head,digest,""+now,"PASS");
        String approval=sign(external,"sdd-external-v1",challenge,base,head,digest,"DOC-1",""+now,"APPROVE");
        assertThrows(ApiError.class,()->service.human(actor,"team",run,"t",hash,artifact,"APPROVE","",null));
        assertThrows(ApiError.class,()->service.human(actor,"team",run,"t",hash,artifact,"APPROVE","",
            new SignedReturn(base,head,now,pass)));
        assertThrows(ApiError.class,()->service.human(actor,"team",run,"t",hash,artifact,"APPROVE","",
            new SignedReturn(base,head,now,pass,"DOC-2",now,approval)));
        verifyNoInteractions(executions);
        service.human(actor,"team",run,"t",hash,artifact,"APPROVE","",
            new SignedReturn(base,head,now,pass,"DOC-1",now,approval));
        verify(transitions).finish(eq(actor),eq("team"),eq(row),eq(bound),eq(work),anyMap(),
            argThat(meta->meta.containsKey("externalApproval")&&meta.containsKey("ciAttestation")),eq("PENDING"));
    }
}
