package org.sdd.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.sdd.common.Access;
import org.sdd.common.ApiErrors;
import org.sdd.common.LocalJsonClient;
import org.sdd.common.RequestAudit;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Запуск третьего независимого платформенного сервиса. */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({OrchestratorSettings.class, Access.Settings.class})
@Import(ApiErrors.class)
public class OrchestratorApplication {
    /** Запускает локальное приложение. */
    public static void main(String[] args) { SpringApplication.run(OrchestratorApplication.class,args); }
    /** Создаёт проверяемый реестр идентичностей. */
    @Bean Access access(Access.Settings settings, org.sdd.orchestrator.KeycloakAccess auth) {
        return auth.create(settings);
    }
    /** Ограниченный клиент разрешённых внутренних интерфейсов. */
    @Bean LocalJsonClient localJsonClient(ObjectMapper mapper) { return new LocalJsonClient(mapper); }
    /** Журнал без текстов артефактов и секретов. */
    @Bean RequestAudit requestAudit() { return new RequestAudit(); }
}
