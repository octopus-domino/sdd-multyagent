# Product runtime P0 candidate — not admitted

The provider registry from main ae80393 is connected to the existing persistent Flowable work orders. The diagnostic profile remains the default. The product profile is OFF. No live side effects, model calls, migrations or restarts were performed by this change.

- Exact product profile digest is pinned at publication; execution checks the team, scope and digest.
- Explicit operator dispatch only. A durable CLAIMED work order precedes provider IO. Unknown outcomes are not replayed. PR polling may return PENDING only when the provider explicitly returns WAITING.
- The server writes evidence to the reserved _sdd field, separate from Flowable output variables; human decisions require the assigned identity and its role permission.
- UI shows role work, actual inputs, results, approvals, feedback and evidence. Completing a process is not proof of product readiness or release.

## Remaining blockers
The separate SDD_Pilot_Overview package (18 BPMN models) implements the typed synthetic calculator route. Original authoring templates are retained. The candidate must pass the actual package compiler and Flowable tests before admission. Structural and orthogonal-edge checks were performed during generation, not a JVM build.

The Windows sidecar deployment script still supplies read-only credentials and two identities. Product configuration, dedicated Kaneo project and GitHub repository, separately granted reviewer identities and local validator/model/sandbox readiness must be explicitly admitted. No automatic dispatch has been approved. Do not reuse the working project or main repository for synthetic implementation.

Build-only command on the candidate branch: `.\local-pilot\bpmn\deploy-bpmn-pilot.ps1 -BuildOnly`. This does not start the product or enable write operations.

Mandatory local checks before merge: offline Maven reactor test, npm typecheck/build/test, exact package compilation, Flowable/PostgreSQL transition tests including stale approvals, scope denial, unknown operations, lost responses and PR wait/rework; then E01–E16 of BPMN-DEPLOYMENT-AND-ACCEPTANCE.md on isolated resources. No tests were run in this connector-only environment. Status NO-GO.


## Инкремент устранения P0 — 11 декабря 2026

Статус: **NO-GO для запуска продуктового режима до фактической приёмки**. Изменения находятся в draft PR #10; main не изменён. Ни одна миграция, внешний вызов записи или развёртывание в локальной среде владельца не выполнялись.

- Автоматический диспетчер: долговечная очередь, аренда задания, fencing, ограниченный повтор чтений, UNKNOWN для неоднозначной записи, ожидание PR без блокировки HTTP.
- Reconciliation: независимое подтверждение уже выполненных операций Kaneo/GitHub, подтверждённые квитанции валидатора/Sandbox; отсутствующий или неоднозначный результат не приводит к автоматической повторной записи.
- Допуск BPMN: проверка обязательных входов на всех путях последовательного/exclusive графа и обязательных ролевых контролей; parallel gateway в продуктовом режиме пока запрещён.
- Политика артефактов: версионируемые зависимости, обязательные роли, точные редакции, независимые подтверждения; журнал append-only с RLS, STALE/SUPERSEDED. Новая редакция с тем же SHA не наследует принятие предыдущей.
- Контекст и модели: индивидуальные pins модели для роли, хеш паспортов/политики/сборки, компактные транзитивные зависимости, реальные результаты проверок.
- UI: автообновление, ошибки/попытки, сверка результата, редакции артефактов, привязки подпроцессов и условия переходов.
- Развёртывание: отдельный явно разрешённый синтетический профиль с манифестом, проверкой модели и выделенных ресурсов; отдельный допуск образа валидатора v3.

### Доказательства и порядок приёмки

Независимый статический анализ 18 authored BPMN: 309 раскрытых узлов, 429 переходов, отсутствующих обязательных входов не найдено. Fixture traversal: 205 рабочих заданий с возвратами ТЗ и PR, два коммита, SUCCESS; отклонение ТЗ — STOPPED после пяти заданий, без коммита. Это не выполнение Flowable или внешних адаптеров. Добавлены JUnit-тесты фактического Flowable-графа, политик, диспетчера, журнала и регрессий доказательств, но Maven/JUnit, TypeScript, PostgreSQL, WSL и живые интеграции в этой среде не запускались.

Первый шаг на локальной машине — только сборка:

```powershell
git switch candidate/bpmn-product-runtime-p0
git pull --ff-only
.\local-pilot\bpmn\deploy-bpmn-pilot.ps1 -BuildOnly
````

После успешной сборки требуется контролируемая проверка миграций 008/009, RLS и транзакций Flowable/PostgreSQL; затем допуск отдельного валидатора v3, манифест выделенного тестового проекта и репозитория, ролевые идентичности и локальные токены. Только после этого допустим явно разрешённый synthetic product запуск. Полное восстановление частично выполненных составных записей, безопасное повторение неизвестного модельного вызова, parallel gateway, редактируемая общая политика команды, полноценные браузерные и интеграционные тесты, промышленная безопасность и нагрузочная приёмка остаются открытыми. Слепой повтор записи и переключение рабочего контура запрещены.
