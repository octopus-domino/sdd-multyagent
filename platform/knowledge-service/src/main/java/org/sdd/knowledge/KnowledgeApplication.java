package org.sdd.knowledge;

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

/** Запуск сервиса знаний. Хранилище создаётся отдельно доверенным оператором. */
@SpringBootApplication
@EnableConfigurationProperties({KnowledgeSettings.class, Access.Settings.class})
@Import(ApiErrors.class)
public class KnowledgeApplication {
    /** Запускает локальное приложение. */
    public static void main(String[] args) { SpringApplication.run(KnowledgeApplication.class, args); }
    /** Определяет доверенные учётные записи. */
    @Bean Access access(Access.Settings settings) { return new Access(settings); }
    /** Регистрирует журнал обращений без содержимого. */
    @Bean RequestAudit requestAudit() { return new RequestAudit(); }
    /** Создаёт клиент внутреннего шлюза моделей. */
    @Bean LocalJsonClient localJsonClient(ObjectMapper mapper) { return new LocalJsonClient(mapper); }
}
