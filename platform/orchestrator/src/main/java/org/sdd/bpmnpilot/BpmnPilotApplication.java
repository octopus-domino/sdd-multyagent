package org.sdd.bpmnpilot;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.sdd.common.Access;
import org.sdd.common.ApiErrors;
import org.sdd.common.LocalJsonClient;
import org.sdd.common.RequestAudit;
import org.sdd.orchestrator.OrchestratorSettings;
import org.sdd.orchestrator.KnowledgeWorkspaceController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.sdd.orchestrator.WorkspaceHeaders;
import org.sdd.orchestrator.bpmn.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Separate local BPMN integration runtime. No component scan of the legacy workflow or worker. */
@Configuration
@EnableAutoConfiguration
@EnableScheduling
@EnableConfigurationProperties({Access.Settings.class,OrchestratorSettings.class})
@Import({org.sdd.orchestrator.KeycloakAccess.class,ApiErrors.class,WorkspaceHeaders.class,TemplateCatalog.class,KaneoTeamDirectory.class,
    ProcessDraftStore.class,ProcessAuthoringController.class,KaneoStoryProvider.class,
    BpmnProcessRuntime.class,BpmnRuntimeController.class,BpmnProductService.class,BpmnWorkDispatcher.class,BpmnRoleController.class})
public class BpmnPilotApplication {
    public static void main(String[] args) {
        if(args.length!=1||!"--spring.config.location=classpath:/bpmn-pilot.yml".equals(args[0]))
            throw new IllegalStateException("Explicit BPMN pilot configuration required");
        SpringApplication.run(BpmnPilotApplication.class,args);
    }
    @Bean Access access(Access.Settings settings, org.sdd.orchestrator.KeycloakAccess auth) {
        return auth.create(settings);
    }
    @Bean LocalJsonClient localJsonClient(ObjectMapper mapper){return new LocalJsonClient(mapper);}
    @Bean RequestAudit requestAudit(){return new RequestAudit();}
    /** Reuse the existing scoped knowledge facade, without importing legacy workflow/worker controllers. */
    @Bean
    @ConditionalOnProperty(name="sdd.bpmn.product.enabled",havingValue="true")
    KnowledgeWorkspaceController bpmnKnowledgeWorkspaceController(Access access,OrchestratorSettings settings,
        LocalJsonClient client,ObjectMapper mapper,@Value("${SDD_KNOWLEDGE_WRITE_TOKEN:}") String editor,
        @Value("${SDD_KNOWLEDGE_APPROVE_TOKEN:}") String approver){
        return new KnowledgeWorkspaceController(access,settings,client,mapper,editor,approver);
    }
}
