package org.sdd.orchestrator.bpmn;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class CoreArchitectureTest {
    @Test void decisionsAndHistoryHaveNoInfrastructureDependencies() {
        var classes = new ClassFileImporter().importClasses(ProductApprovals.class, ProductHistory.class,
            ProductData.class, ProductHumanDecisions.class, ProductAdmission.class);
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
            "org.flowable..", "org.springframework.jdbc..", "java.sql..", "java.net.http..").check(classes);
        for (Class<?> provider : new Class<?>[]{BpmnGitHubExecutor.class, KaneoTaskExecutor.class,
                BpmnAgentExecutor.class, BpmnSandboxExecutor.class, RunDispatch.class}) {
            noClasses().should().dependOnClassesThat().haveFullyQualifiedName(provider.getName()).check(classes);
        }
    }

    @Test void githubAndAgentAdaptersCannotAdvanceFlowableOrWriteToTheDatabase() {
        var classes = new ClassFileImporter().importClasses(GitHubTransport.class, GitHubRepository.class,
            GitHubPublications.class, GitHubPullRequests.class, BpmnGitHubExecutor.class,
            AgentKnowledge.class, AgentInference.class, AgentPrompts.class, AgentReviews.class,
            BpmnAgentExecutor.class);
        noClasses().should().dependOnClassesThat().resideInAnyPackage(
            "org.flowable..", "org.springframework.jdbc..", "java.sql..").check(classes);
        noClasses().should().dependOnClassesThat().haveFullyQualifiedName(RunTransitions.class.getName()).check(classes);
    }

    @Test void engineOperationsCannotPublishChangesDirectly() {
        var classes = new ClassFileImporter().importClasses(RunLifecycle.class, RunHumanActions.class,
            RunRepairs.class, RunMigrations.class, RunStore.class);
        for (Class<?> adapter : new Class<?>[]{GitHubTransport.class, GitHubPublications.class,
                BpmnGitHubExecutor.class, GitHubRequests.class, KaneoTaskExecutor.class}) {
            noClasses().should().dependOnClassesThat().haveFullyQualifiedName(adapter.getName()).check(classes);
        }
    }
}
