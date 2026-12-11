# Паспорта восьми цифровых двойников — 0.4

Кандидат для согласования и сквозной синтетической приёмки CALC. Реальные владельцы и независимые проверяющие не назначены; не промышленный допуск.

| Роль | Результаты |
|---|---|
| [Системный / бизнес-аналитик](analyst.md) | requirements |
| [ИТ-лид](lead.md) | implementation-plan, pr-review, release-review |
| [Архитектор](architect.md) | architecture, architecture-model, api, architecture-review |
| [Разработчик Java](developer.md) | code, developer-review |
| [Тестировщик / QA](qa.md) | test-plan, quality-review |
| [Автотестировщик / SDET](sdet.md) | contract-tests, automated-tests |
| [DevOps-инженер](devops.md) | deployment |
| [Инженер сопровождения / SRE](operations.md) | runbook |

[Общий контракт](../standards/team-contract.md) · [Человеческие контрольные роли](human-approvals.md).

Runtime использует точные копии из platform/orchestrator/src/main/resources/roles; RoleRegistry вычисляет SHA каждого паспорта и общий digest. Публикация BPMN закрепляет профиль и редакции. Изменение требует нового запуска кандидата и новой публикации; история не переписывается. Паспорта не предоставляют авторизацию. Машинный контракт: schemas/typed-artifact.schema.json, ArtifactValidation.instructionForType, BpmnProductOperations; обязательные зависимости и роли: bpmn-product/artifact-controls.json.
