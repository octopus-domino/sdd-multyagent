package org.sdd.orchestrator;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.sdd.common.ApiError;
import org.sdd.common.Input;
import org.sdd.common.LocalJsonClient;
import org.springframework.stereotype.Component;

/** Граница между недоверенным результатом модели и обязательной программной проверкой. */
@Component
public final class ArtifactValidation {
    /** Единственное назначение типов каждого шага. */
    private static final Map<String,String> KINDS=Map.ofEntries(
            Map.entry("requirements","REQUIREMENT, CRITERION"),Map.entry("architecture","ADR, ARCH_MODEL, INTERFACE"),
            Map.entry("test-plan","SCENARIO"),Map.entry("contract-tests","CONTRACT_TEST"),
            Map.entry("implementation-plan","TASK"),Map.entry("code","IMPLEMENTATION"),
            Map.entry("automated-tests","AUTOTEST"),Map.entry("quality-review","REVIEW"),
            Map.entry("developer-review","REVIEW"),Map.entry("architecture-review","REVIEW"),
            Map.entry("pr-review","REVIEW"),Map.entry("deployment","DEPLOYMENT"),
            Map.entry("runbook","RUNBOOK"),Map.entry("release-review","REVIEW"));
    /** Доверенные настройки исполнителя. */
    private final OrchestratorSettings settings;
    /** Ограниченный транспорт. */
    private final LocalJsonClient client;
    /** Строгий разбор JSON. */
    private final ObjectMapper mapper;

    /** Подключает зависимости через конструктор. */
    public ArtifactValidation(OrchestratorSettings settings,LocalJsonClient client,ObjectMapper mapper) {
        this.settings=settings; this.client=client; this.mapper=mapper;
    }

    /** Машинный контракт для роли. Схема и правила исполнения находятся вне модели. */
    public String instruction(Workflow.Step step) {
        return """
            Верни только JSON-объект, без Markdown-ограждений, с полями:
            schemaVersion:"1.0", stepId:"%s", title, summary, nodes, files, apiChange.
            nodes: массив {id,kind,title,statement,links}, дополнительные operationId для INTERFACE,
            file для IMPLEMENTATION/AUTOTEST/DEPLOYMENT. ID: латинские заглавные буквы, цифры и _, уникальны во всей истории.
            links: ID существующих узлов. Типы текущего задания: %s.
            REQUIREMENT: требование; CRITERION: критерий с исходными условиями и ожидаемым результатом, ссылка на REQUIREMENT.
            ADR: ссылка на REQUIREMENT; ARCH_MODEL: ссылка на ADR, file architecture-model.json;
            INTERFACE: operationId и ссылки на ADR, ARCH_MODEL и REQUIREMENT.
            SCENARIO: ссылка на CRITERION; CONTRACT_TEST и AUTOTEST: ссылка на SCENARIO.
            TASK и IMPLEMENTATION: ссылка на REQUIREMENT; REVIEW: ссылки на проверяемые узлы.
            DEPLOYMENT: ссылка на IMPLEMENTATION; RUNBOOK: ссылка на DEPLOYMENT.
            Каждое требование должно иметь критерий, каждый критерий — сценарий, каждое требование — реализацию,
            каждый сценарий — автотест к концу соответствующего задания.
            files: объект путь -> текст, пустой {} для документов.
            Архитектурный шаг обязательно содержит ARCH_MODEL и architecture-model.json:
            schemaVersion 1.0, views [conceptual, system_interfaces, application], systems [{id,name}],
            services [{id,name,system}], interfaces [{id,from,to,name,operationId?}], relationships [{from,to,description}].
            Идентификаторы systems[].id, services[].id, services[].system, interfaces[].id/from/to и relationships[].from/to:
            строго ^[A-Z][A-Z0-9_]{2,63}$ (например SYS_BROWSER, CALC_SERVICE, CALC_HTTP); не lowercase, camelCase, дефисы или UUID.
            operationId отдельно: ^[A-Za-z][A-Za-z0-9_]{0,127}$, например calculate. Совпадает с OpenAPI и INTERFACE.
            Идентификаторы элементов уникальны; service.system ссылается на systems; from/to на systems/services.
            Минимальный пример модели: {"schemaVersion":"1.0","views":["conceptual","system_interfaces","application"],"systems":[{"id":"SYS_CLIENT","name":"Клиент"},{"id":"SYS_CALC","name":"Калькулятор"}],"services":[{"id":"CALC_API","name":"API","system":"SYS_CALC"}],"interfaces":[{"id":"IF_CALC","from":"SYS_CLIENT","to":"CALC_API","name":"HTTP","operationId":"calculate"}],"relationships":[]}.
            Пример показывает только синтаксис модели; используй реальные согласованные операции.
            Операции модели соответствуют INTERFACE. Даже без изменения API описывается модель затронутого сервиса.
            Только архитектура: apiChange NONE/NEW/MODIFIED; при NEW/MODIFIED обязателен openapi.json с operationId,
            соответствующими узлам INTERFACE. Для других шагов apiChange NONE.
            Код: src/main/java/...java; автотесты: src/test/java/...java; поставка: deploy/...sh.
            Ссылайся на уже созданные узлы, не меняй их ID или содержание. Не добавляй статус PASS, правила или базовый API.
            """.formatted(step.id(),KINDS.get(step.id()));
    }

    /** Формирует пакет из ранее принятых результатов и одного нового кандидата. */
    public Workflow.Validation validate(Workflow.Run run,String content) {
        Workflow.Step step=Workflow.STEPS.get(run.step());
        try {
            ObjectNode bundle=mapper.createObjectNode().put("schemaVersion","1.0").put("storyId",run.storyId())
                    .put("service",run.service()).put("expectedStep",step.id())
                    .put("architectureReviewRequired",run.requiresArchitectureReview());
            var artifacts=bundle.putArray("artifacts");
            for(Workflow.Draft previous:run.current()) artifacts.add(parse(previous.content()));
            JsonNode candidate=parse(content);
            if(!step.id().equals(candidate.path("stepId").asText()))
                return failed(run,"ARTIFACT-STEP","Результат не относится к текущему заданию.");
            artifacts.add(candidate);
            String raw=mapper.writeValueAsString(bundle);
            if(Input.utf8Bytes(raw)>160000) return failed(run,"ARTIFACT-SIZE","Пакет превышает лимит.");
            UUID receipt=UUID.randomUUID();
            ObjectNode request=mapper.createObjectNode().put("requestId",receipt.toString())
                    .put("runId",run.id().toString()).put("snapshotSha256",run.snapshotSha256())
                    .put("profile","artifact-verify");
            request.putObject("files").put("bundle.json",raw);
            if(Input.utf8Bytes(request.toString())>Input.MAX_BYTES) return failed(run,"ARTIFACT-SIZE","Запрос превышает лимит.");
            JsonNode response=client.post(settings.toolEndpoint(),"/v1/tools/validate",request,settings.artifactValidateToken(),235).body();
            Workflow.Validation result=verified(run,response,receipt,Workflow.hash(raw));
            return explainArchitecturePatterns(candidate,result);
        } catch(IOException error) {
            return failed(run,"ARTIFACT-JSON","Ответ должен быть одним корректным JSON-объектом без повторных ключей.");
        } catch(ApiError error) {
            return failed(run,"ARTIFACT-DEPENDENCY","Исполнитель проверок недоступен или отверг запрос.");
        }
    }

    /** Дополнительная диагностика оркестратора только после подтверждённого FAIL.
     * Исходная квитанция, её статус и хеши не изменяются; значения недоверенных полей не выводятся. */
    Workflow.Validation explainArchitecturePatterns(JsonNode candidate,Workflow.Validation result) {
        if(!"FAIL".equals(result.status())||result.receiptId()==null||!"architecture".equals(candidate.path("stepId").asText())
                ||result.checks().stream().noneMatch(c->"SCHEMA-pattern".equals(c.ruleId())&&"architecture-model.json".equals(c.location())))
            return result;
        try {
            JsonNode model=parse(candidate.path("files").path("architecture-model.json").asText());
            List<Workflow.ValidationCheck> checks=new ArrayList<>(result.checks());
            for(var entry:Map.of("systems",List.of("id"),"services",List.of("id","system"),
                    "interfaces",List.of("id","from","to","operationId"),"relationships",List.of("from","to")).entrySet()) {
                JsonNode rows=model.path(entry.getKey());
                if(!rows.isArray())continue;
                for(int i=0;i<rows.size();i++)for(String field:entry.getValue()) {
                    JsonNode value=rows.get(i).get(field);
                    if(value==null||!value.isTextual())continue;
                    String pattern="operationId".equals(field)?"^[A-Za-z][A-Za-z0-9_]{0,127}$":"^[A-Z][A-Z0-9_]{2,63}$";
                    if(!value.asText().matches(pattern)&&checks.size()<80)
                        checks.add(new Workflow.ValidationCheck("ARCH-ID-DETAIL","orchestrator","FAIL",
                            "architecture-model.json#/"+entry.getKey()+"/"+i+"/"+field,
                            "Ожидается "+pattern+"; исправьте также все ссылки на идентификатор."));
                }
            }
            return new Workflow.Validation(result.receiptId(),result.snapshotSha256(),result.policySha256(),
                result.bundleSha256(),result.status(),List.copyOf(checks));
        } catch(IOException error) { return result; }
    }

    /** Проверяет обязательный отчёт и точную привязку к пакету и политике. */
    private Workflow.Validation verified(Workflow.Run run,JsonNode response,UUID receipt,String expectedHash) {
        JsonNode result=response.path("result"), report=result.path("validationReport");
        String status=report.path("status").asText();
        if(!receipt.toString().equals(response.path("receiptId").asText())
                || !run.id().toString().equals(response.path("runId").asText())
                || !run.snapshotSha256().equals(response.path("snapshotSha256").asText())
                || !"artifact-verify".equals(response.path("profile").asText())
                || !List.of("PASS","FAIL","ERROR").contains(status)
                || !status.equals(response.path("status").asText()) || !status.equals(result.path("status").asText())
                || !expectedHash.equals(report.path("bundleSha256").asText())
                || !settings.validationPolicySha256().equals(report.path("policySha256").asText())
                || !response.path("inputSha256").asText().matches("[a-f0-9]{64}")
                || !response.path("inputSha256").asText().equals(result.path("inputSha256").asText())
                || !result.path("exitCode").isIntegralNumber()
                || result.path("exitCode").intValue()!=(switch(status){case "PASS"->0;case "FAIL"->1;default->2;})
                || !report.path("checks").isArray() || report.path("checks").isEmpty() || report.path("checks").size()>80)
            return failed(run,"ARTIFACT-RECEIPT","Квитанция проверки не подтверждена.");
        List<Workflow.ValidationCheck> checks=new ArrayList<>();
        for(JsonNode check:report.path("checks")) {
            checks.add(new Workflow.ValidationCheck(check.path("ruleId").asText(),check.path("validator").asText(),
                    check.path("status").asText(),check.path("location").asText(),check.path("message").asText()));
        }
        if("PASS".equals(status) && (checks.stream().anyMatch(c->List.of("FAIL","ERROR","NOT_RUN").contains(c.status()))
                || checks.stream().noneMatch(c->"TRC-SPHINX".equals(c.ruleId()) && "PASS".equals(c.status()))))
            return failed(run,"ARTIFACT-RECEIPT","Обязательные проверки не подтверждены.");
        return new Workflow.Validation(receipt.toString(),run.snapshotSha256(),settings.validationPolicySha256(),
                expectedHash,status,List.copyOf(checks));
    }

    /** Формат проверяет также Jackson: повторные ключи и лишний JSON после объекта запрещены. */
    public ObjectNode parse(String content) throws IOException {
        try(JsonParser parser=mapper.getFactory().createParser(content)) {
            parser.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
            JsonNode node=mapper.readTree(parser);
            if(!(node instanceof ObjectNode object) || parser.nextToken()!=null) throw new IOException("Invalid artifact");
            return object;
        }
    }

    /** Отказ локального адаптера — не квитанция Sandbox. */
    private Workflow.Validation failed(Workflow.Run run,String rule,String message) {
        return new Workflow.Validation(null,run.snapshotSha256(),settings.validationPolicySha256(),null,"ERROR",
                List.of(new Workflow.ValidationCheck(rule,"orchestrator","ERROR","bundle",message)));
    }

    /** Проверяет, что сборка получила ровно проверенные Java-исходники и тесты.
     * POM предоставляет оператор; проверка достаточности тестов и настроек Maven остаётся за QA.
     */
    public void verifyExecutedFiles(Workflow.Run run,JsonNode fileHashes) {
        try {
            Map<String,String> expected=new java.util.TreeMap<>();
            for(Workflow.Draft draft:run.current()) {
                if(!List.of("code","automated-tests").contains(draft.stepId())) continue;
                parse(draft.content()).path("files").fields().forEachRemaining(entry->
                    expected.put(entry.getKey(),Workflow.hash(entry.getValue().asText())));
            }
            if(expected.isEmpty() || !fileHashes.isObject() || fileHashes.size()!=expected.size()+1
                    || !fileHashes.path("pom.xml").asText().matches("[a-f0-9]{64}")
                    || expected.entrySet().stream().anyMatch(e->!e.getValue().equals(fileHashes.path(e.getKey()).asText())))
                throw new ApiError(org.springframework.http.HttpStatus.CONFLICT,"execution-files-mismatch");
        } catch(IOException error) { throw ApiError.unavailable("artifact-json-invalid"); }
    }

    /** При положительном решении все текущие результаты обязаны иметь проверку этой политики. */
    public void requirePassed(Workflow.Run run) {
        if(run.current().isEmpty() || run.current().stream().anyMatch(d->d.validation()==null
                || !"PASS".equals(d.validation().status()) || d.validation().receiptId()==null
                || !settings.validationPolicySha256().equals(d.validation().policySha256()) || !Workflow.hash(d.content()).equals(d.sha256())))
            throw ApiError.unavailable("artifact-validation-required");
        // Последняя квитанция включает полный пакет текущей редакции. Проверяем её через read-only API.
        Workflow.Validation last=run.current().getLast().validation();
        try {
            ObjectNode bundle=mapper.createObjectNode().put("schemaVersion","1.0").put("storyId",run.storyId())
                    .put("service",run.service()).put("expectedStep",run.current().getLast().stepId())
                    .put("architectureReviewRequired",run.current().getLast().stage()==Workflow.Stage.DESIGN || run.requiresArchitectureReview());
            var artifacts=bundle.putArray("artifacts");
            for(Workflow.Draft draft:run.current()) artifacts.add(parse(draft.content()));
            if(!Workflow.hash(mapper.writeValueAsString(bundle)).equals(last.bundleSha256()))
                throw ApiError.unavailable("artifact-bundle-changed");
            ObjectNode query=mapper.createObjectNode().put("receiptId",last.receiptId())
                    .put("runId",run.id().toString()).put("snapshotSha256",last.snapshotSha256());
            JsonNode receipt=client.post(settings.toolEndpoint(),"/v1/tools/evidence",query,settings.toolEvidenceToken(),30).body();
            JsonNode report=receipt.path("result").path("validationReport");
            if(!last.receiptId().equals(receipt.path("receiptId").asText()) || !run.id().toString().equals(receipt.path("runId").asText())
                    || !last.snapshotSha256().equals(receipt.path("snapshotSha256").asText())
                    || !"artifact-verify".equals(receipt.path("profile").asText())
                    || !"PASS".equals(receipt.path("status").asText()) || !"PASS".equals(report.path("status").asText())
                    || !last.policySha256().equals(report.path("policySha256").asText())
                    || !last.bundleSha256().equals(report.path("bundleSha256").asText()))
                throw ApiError.unavailable("artifact-receipt-unconfirmed");
        } catch(IOException error) { throw ApiError.unavailable("artifact-json-invalid"); }
    }
}
