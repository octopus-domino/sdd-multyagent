package org.sdd.approvalbootstrap;

import java.util.UUID;
import org.flowable.engine.ProcessEngine;
import org.flowable.dmn.engine.DmnEngine;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Регрессия: запускает ту же Spring Boot автоконфигурацию, что и bootstrap, на отдельной H2. */
class FlowableAutoConfigurationTest {
    /** Проверяет совместное создание BPMN и DMN, а не только отдельные standalone движки. */
    @Test
    void startsBothEnginesTogether() {
        String url = "jdbc:h2:mem:combined-" + UUID.randomUUID();
        try (var context = new SpringApplicationBuilder(FlowableSchemaBootstrap.class)
                .web(WebApplicationType.NONE)
                .run("--spring.config.location=classpath:/approval-bootstrap.yml",
                     "--spring.datasource.url=" + url,
                     "--spring.datasource.username=sa",
                     "--spring.datasource.password=",
                     "--spring.datasource.driver-class-name=org.h2.Driver",
                     "--flowable.database-schema-update=true",
                     "--flowable.async-executor-activate=false",
                     "--flowable.idm.enabled=false",
                     "--flowable.eventregistry.enabled=false",
                     "--spring.liquibase.enabled=false")) {
            assertNotNull(context.getBean(ProcessEngine.class).getRepositoryService());
            assertNotNull(context.getBean(DmnEngine.class).getDmnDecisionService());
        }
    }
}
