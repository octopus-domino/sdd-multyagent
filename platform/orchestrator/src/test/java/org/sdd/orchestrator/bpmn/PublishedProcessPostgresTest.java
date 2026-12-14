package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Use an isolated authoring database with migration 005 and the restricted app role. */
@EnabledIfEnvironmentVariable(named="SDD_BPMN_TEST_JDBC",matches="jdbc:postgresql:.*")
class PublishedProcessPostgresTest {
    @Test void archivedPublicationRemainsReadableAndOnlyAnEditorCanForkItsExactPackage()throws Exception{
        var ds=new DriverManagerDataSource(System.getenv("SDD_BPMN_TEST_JDBC"),System.getenv("SDD_BPMN_TEST_USER"),System.getenv("SDD_BPMN_TEST_PASSWORD"));
        var tx=new DataSourceTransactionManager(ds);
        var store=new ProcessDraftStore(new JdbcTemplate(ds),tx,new TemplateCatalog(new ObjectMapper()));
        var reader=new Access.Identity("lead-reviewer","demo",Set.of("read","approve:lead"));
        var editor=new Access.Identity("operator","demo",Set.of("read","process:edit"));
        String team=UUID.randomUUID().toString();
        new TransactionTemplate(tx).executeWithoutResult(status->{
            status.setRollbackOnly();
            var root=store.clonePackage(editor,team,UUID.randomUUID(),"SDD_Pilot_Decisions_Overview",5);
            var drafts=store.packageSnapshot(editor,team,root.id());
            var members=drafts.stream().map(d->new BpmnProcessRuntime.SourceMember(d.id(),d.version(),d.sha256(),d.templateId())).toList();
            var pub=new BpmnProcessRuntime.Publication(UUID.randomUUID(),root.id(),0,root.sha256(),"test","hash","test","operator","now",members);
            var changed=store.save(editor,team,root.id(),0,"Changed",root.xml().replace("SDLC v5","New draft"));
            assertNotEquals(root.sha256(),changed.sha256());
            var versions=store.packageSnapshot(editor,team,root.id()).stream().collect(Collectors.toMap(ProcessDraftStore.Draft::id,ProcessDraftStore.Draft::version));
            store.archive(editor,team,root.id(),versions);
            var rows=store.published(reader,team,pub);
            assertEquals(18,rows.size());
            assertEquals(root.xml(),rows.stream().filter(d->d.id().equals(root.id())).findFirst().orElseThrow().xml());
            UUID request=UUID.randomUUID();
            assertThrows(ApiError.class,()->store.fork(reader,team,pub,request));
            var copy=store.fork(editor,team,pub,request);
            assertNotEquals(root.id(),copy.id());
            assertEquals(copy.id(),store.fork(editor,team,pub,request).id());
            var fork=store.packageSnapshot(editor,team,copy.id());
            assertEquals(18,store.list(reader,team).size());
            assertEquals(drafts.stream().collect(Collectors.toMap(ProcessDraftStore.Draft::templateId,ProcessDraftStore.Draft::sha256)),
                fork.stream().collect(Collectors.toMap(ProcessDraftStore.Draft::templateId,ProcessDraftStore.Draft::sha256)));
            assertThrows(ApiError.class,()->store.published(reader,"other-team",pub));
        });
    }
}
