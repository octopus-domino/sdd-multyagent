package org.sdd.gateway;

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

/** Точка запуска независимого шлюза моделей. */
@SpringBootApplication
@EnableConfigurationProperties({GatewaySettings.class, Access.Settings.class})
@Import(ApiErrors.class)
public class GatewayApplication {
    /** Запускает локальный сервер. */
    public static void main(String[] args) { SpringApplication.run(GatewayApplication.class, args); }
    /** Создаёт проверяемый реестр идентичностей. */
    @Bean Access access(Access.Settings settings) { return new Access(settings); }
    /** Регистрирует журнал обращений без содержимого. */
    @Bean RequestAudit requestAudit() { return new RequestAudit(); }
    /** Создаёт ограниченный транспорт к исполнителям. */
    @Bean LocalJsonClient localJsonClient(ObjectMapper mapper) { return new LocalJsonClient(mapper); }
}
