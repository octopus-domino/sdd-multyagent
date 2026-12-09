package org.sdd.approvalbootstrap;

import java.sql.DriverManager;
import java.util.Map;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;

/** Одноразовая инициализация пустой отдельной схемы тестового Flowable. Не запускает оркестратор. */
@Configuration
@EnableAutoConfiguration
public class FlowableSchemaBootstrap {
    /** Не принимает параметры командной строки и не выполняет upgrade существующей схемы. */
    public static void main(String[] args) throws Exception {
        if(args.length!=0||!"EMPTY_TEST_SCHEMA".equals(System.getenv("SDD_FLOWABLE_BOOTSTRAP_CONFIRM")))
            throw new IllegalStateException("Explicit empty test schema confirmation required");
        String url=required("SDD_FLOWABLE_BOOTSTRAP_JDBC_URL"),user=required("SDD_FLOWABLE_BOOTSTRAP_DB_USER"),password=required("SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD");
        if(!url.matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]{1,5}/[A-Za-z0-9_]+\\?currentSchema=flowable"))
            throw new IllegalArgumentException("Bootstrap requires a local PostgreSQL test DB and flowable schema");
        try(var connection=DriverManager.getConnection(url,user,password);
            var statement=connection.createStatement();
            var check=statement.executeQuery("SELECT current_schema()='flowable' AND NOT EXISTS(SELECT 1 FROM pg_tables WHERE schemaname='flowable')")) {
            if(!check.next()||!check.getBoolean(1))throw new IllegalStateException("Flowable schema is not empty");
        }
        // Загружается только отдельная конфигурация bootstrap, не application.yml оркестратора.
        try(var context=new SpringApplicationBuilder(FlowableSchemaBootstrap.class).web(WebApplicationType.NONE)
                .properties(Map.of("spring.config.location","optional:classpath:/approval-bootstrap.yml",
                    "spring.datasource.url",url,"spring.datasource.username",user,"spring.datasource.password",password,
                    "flowable.database-schema-update","true","flowable.async-executor-activate","false",
                    "flowable.idm.enabled","false","flowable.eventregistry.enabled","false","spring.liquibase.enabled","false"))
                .run()) {
            context.getBean(org.flowable.engine.ProcessEngine.class);
            context.getBean(org.flowable.dmn.engine.DmnEngine.class);
            System.out.println("Flowable schema initialization completed; grant runtime privileges separately.");
        }
    }
    private static String required(String name) {
        String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException("Missing "+name);return value;
    }
}
