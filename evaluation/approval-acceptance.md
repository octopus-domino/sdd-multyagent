# Приёмка Artifact Approval P0/P1

**PARTIAL / NOT ACCEPTED**. Проверен код независимых функций, не развёрнутый Flowable и не промышленный процесс.

| Проверка | Статус |
|---|---|
| ApprovalChecks: обязательные роли, независимость, условия архитектора/ИБ, 136 DMN правил, XML BPMN обоих режимов, транзитивный граф и сохранение тождественных редакций | PASS — 34 assertions, JDK 21 |
| ApprovalTimingChecks: пороги напоминания/эскалации, дедупликация, завершённые задачи, срок при делегировании | PASS — 8 assertions, JDK 21 |
| approval-model.test.ts: предпросмотр маршрута, внешнее основание, устаревшие/неполные/отрицательные решения | PASS — 7 tests, Node 22.16 |
| Реальное развёртывание DMN/BPMN на H2 (ApprovalFlowableTest) | NOT_RUN |
| Полная Maven-сборка и React/TypeScript build | NOT_RUN |
| Bootstrap Flowable в PostgreSQL, миграции, RLS, отсутствие DDL у runtime | NOT_RUN |
| Синтетический HTTP: политика, неавторизованный доступ, делегирование, актуальность редакций, этапы, квитанции | NOT_RUN |
| Браузер: настройки, версии, граф, очередь, уведомления, решения | NOT_RUN |
| Интеграция планировщика после рестарта и фактическая доставка эскалаций | NOT_RUN |
| Ревью отрицательного решения, смена политики, аннулирование и сохранение независимого решения в реальной БД | NOT_RUN |
| Конкурентное завершение, rollback задач/реестра и межобластная изоляция | NOT_RUN |
| Адаптеры Сфера Код/Сфера Задачи, IAM | OUT_OF_SCOPE |

Локальные команды: javac --release 21 -encoding UTF-8 (чистые классы), java ApprovalChecks, java ApprovalTimingChecks; node --experimental-strip-types --test tests/approval-model.test.ts. Сравнены Git blob SHA исходников с репозиторием:
- ApprovalChecks.java ceede2ccae38a3be880d108c234db05c0b44bfd0
- ApprovalGraph.java a63655cef369dd51b6d353e8662b3adf4adb0a4b
- ApprovalPolicy.java 7fdb14b03675f05d52c96d6fe351d03ce5ab7522
- ApprovalState.java a687c8c8997ffc5b9b7e6c7827f5f17732bdfd17
- Workflow.java 408528d80b09703c5b003c39954d1b568c5c72a8
- ApprovalTiming.java 9567cd46d965a536d1927420c6d5d90ef015b4f9
- ApprovalTimingChecks.java a69725e6a6235a45cdddd8cab9af4a8c8a46804d
- approval-model.ts 57429cf245992737370f5f74af54e58fb661caf2
- approval-model.test.ts 18e40c4128812c6799697051d9fff9ec571a644d

В текущей среде отсутствуют Maven, PostgreSQL, Podman, Flowable jars и подготовленный npm-кеш. Чистые проверки не используют движок, не подтверждают совместимость XML с runtime и не заменяют HTTP/UI испытания. Для выпуска обязательны все NOT_RUN выше, лицензии/SBOM, проверка закрытого контура и человеческое утверждение результатов. Инструкция: [APPROVALS](../platform/orchestrator/APPROVALS.md).
