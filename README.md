# SDD Multiagent

Проект управляемой мультиагентной разработки на основании спецификаций в закрытом контуре. Статус: **DRAFT — проект на согласование**.

## Начало работы
1. [Концепция](docs/concept.md) и [план первого этапа](roadmap/stage1.md).
2. [Правила командной работы](standards/team-contract.md), [паспорта восьми ролей](agents/README.md).
3. [Архитектура платформы](architecture/platform.md), [модели и оборудование](infrastructure/models.md), [база знаний](knowledge/README.md).
4. [Жизненный цикл артефактов](workflows/artifact-lifecycle.md), [шаблоны](templates/README.md), [сквозной пример](examples/US-DEMO-001/README.md).
5. [Таблицы PKI](knowledge/pki/README.md), [оценка качества](evaluation/README.md), [технологический план](roadmap/implementation.md).

## Границы публикации
Это публичный учебный каркас, не промышленная платформа и не корпоративная база знаний. Все примеры синтетические. Запрещено помещать реальные корпоративные документы, адреса, закрытые ключи, секреты, персональные данные, внутренние схемы и отчёты. Рабочие материалы ведутся в разрешённой Сфере Код. Сфера Документы и Сфера Архитектура недоступны из разработки; обмен только по утверждённому регламенту через человека. Доступность Сферы Знания требует обследования.

Не запускать промышленное подписание, развёртывание или обучение моделей на основании этих примеров. Никаких фактических согласований и испытаний не заявлено.

## Программная реализация платформенных компонентов

[Сервис знаний и шлюз моделей: запуск и ограничения](platform/README.md) · [архитектурное решение](architecture/ADR-platform-001.md) · [контракты API](contracts/) · [приёмочные проверки](evaluation/platform-acceptance.md). Первая версия предназначена для локальных испытаний, не допущена к промышленной эксплуатации.

## Оркестратор и цифровые роли

[Запуск и устройство](platform/orchestrator/README.md) · [процесс](workflows/agent-pilot.md) · [API](contracts/orchestrator-api.yaml) · [приёмка](evaluation/orchestrator-acceptance.md). Все компоненты остаются в закрытом контуре; выводы моделей — проекты на человеческое согласование.

## Шлюз инструментов и изолированное исполнение

[Tool Gateway и Sandbox](platform/execution/README.md) · [API](contracts/tool-gateway-api.yaml) · [ADR](architecture/ADR-platform-003.md) · [приёмка](evaluation/execution-acceptance.md). Пилот на синтетических данных. ИТ-лид владеет ревью PR, QA независимо подтверждает проверки; архитектор подключается по применимости.

## Team Workspace

[Рабочее пространство людей и агентов](platform/workspace/README.md) · [API](contracts/workspace-api.yaml) · [ADR](architecture/ADR-platform-004.md) · [приёмка](evaluation/workspace-acceptance.md). React / TypeScript / assistant-ui, реальный локальный API, просмотр редакций и замечаний, решения QA и ИТ-лида. Требуется сборка и интеграционная проверка.

## Artifact Validation

[Форматы, адаптеры и офлайн-запуск](platform/artifact-validation/README.md) · [ADR](architecture/ADR-platform-005.md) · [учебный пакет](examples/US-DEMO-001/typed/) · [приёмка](evaluation/artifact-validation-acceptance.md). Типизированные JSON-артефакты, обязательная проверка каждого шага и привязка тестов к исходникам. Внешние валидаторы и полный стенд требуют интеграционной приёмки.


## Artifact Approval

[Настройки и запуск P0/P1](platform/orchestrator/APPROVALS.md) · [ADR](architecture/ADR-platform-006.md) · [API](contracts/artifact-approval-api.yaml) · [приёмка](evaluation/approval-acceptance.md). Flowable BPMN/DMN, согласования 17 типов артефактов, сроки, уведомления, эскалация, делегирование, версия политики, настройки и просмотр в Workspace. Состояние PARTIAL / NOT ACCEPTED.

## Совместная работа агентов в BPMN v4

[Общая память, контекст по ролям и проверка исправлений в Team Workspace](architecture/STORY-CONTEXT.md)
