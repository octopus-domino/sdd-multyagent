# Полный план развёртывания и сквозной приёмки BPMN-конвейера

Статус: кандидат разработки. Не является разрешением на запуск реальных агентов, запись в рабочий Kaneo/GitHub или замену действующего v3. Принцип владельца: проверять весь конвейер, а не только отдельный UI/согласование. Jenkins и Solar — будущие адаптеры. Точные процессы ролей, событие акцепта PR и поставка требуют утверждения.

## 1. Три уровня испытаний и единая точка входа

A. Изолированная инженерная приёмка: настоящий Flowable 7.2 и H2 в памяти; компилятор ограниченного профиля, универсальная операция, synthetic providers. Воспроизводимая story → подготовка ТЗ → ручная редакция → REWORK → повторное ревью → два согласующих → утверждение → итоговое ТЗ → отдельная декомпозиция → задачи ролей → проектирование → реализация → PR/CI/scan → отказ → доработка → повторные проверки → акцепт → подготовка выпуска и runbook. Поддержка двух моделей с разным типом исполнителя; негативные случаи. Это проверка маршрутизации, не реальных внешних API, тестирования кода, полноценного production compiler или security audit. Предварительный набор задач остальных ролей — fixture, не решение владельца.

B. Сквозная интеграционная приёмка на выделенной команде Kaneo и выделенном тестовом репозитории GitHub: реальный новый BPMN runtime, реальные адаптеры, синтетические данные; фактический Sandbox/validator, агент или детерминированный тестовый backend; реальные задачи и PR. Отдельно smoke всех сервисов. Предполагается запуск в контролируемой среде без влияния на старые процессы.

C. Допуск рабочей команды: проверка прав/изоляции/секретов, эксплуатационная готовность, резервное копирование/восстановление, нагрузка, наблюдаемость, человек принимает решения. Новая командная BPMN опубликована в Flowable. Действующие экземпляры закреплены за старой версией либо явно отменяются/мигрируют с аудитом. Ни один предыдущий checkpoint не подменяет следующий.

Сейчас реализован кандидат A и визуальный preview M1. B/C не реализованы. Отсутствие работающего API считается NOT_IMPLEMENTED/NO_GO, а не PASS. Не применять старые scripts start-calculator-v3/cutover-v3 для новой модели.

## 2. Запуск кандидата A

Из существующего repo (Windows PowerShell):
```powershell
cd C:\sandpr\sdd-multyagent
git switch main
cmd.exe /d /c "git pull --ff-only origin main 2>&1"
.\local-pilot\bpmn\deploy-conveyor.ps1 -InstallDependencies
```

Кандидат слит в main по решению владельца. Слияние не означает допуск рабочего развёртывания. Не сбрасывать чужие изменения. -InstallDependencies явно разрешает npm install только в разрешённой интернет-среде, без lifecycle scripts, с pinned direct dependency. После первого успешного разрешения зафиксировать и проверить lockfile. Повторный запуск без этого флага использует существующие пакеты. -NoPreview завершает автоматические тесты без HTTP-сервера. Скрипт выполняет проверку семи схем, npm tests и TypeScript build отдельного preview, Maven offline test (в том числе BpmnConveyorTest), проверку свежего Surefire XML и формирует evidence JSON в %LOCALAPPDATA%\SDD-LocalPilot\bpmn-evidence. Открыть http://127.0.0.1:5174/bpmn-preview.html для пользовательской проверки, остановить Ctrl+C. Действующие dist/JAR, PostgreSQL, WSL, Podman, 8086–8095 и все старые runs не заменяются. Не расходуются токены модели.

Read-only проверка каталога областей установленного Kaneo: python.exe -B local-pilot/bpmn/read-kaneo-areas.py (при необходимости ввод ключа скрыто; не отправлять его в чат). Никаких записей. M1 localStorage — только учебные черновики, не совместное хранение. Preview не запускает процессы; интеграционный тест исполняет отдельную тестовую BPMN, а не экспорт пользователя из UI. Импорт всех семи схем и round-trip реальным bpmn-js — обязательная браузерная приёмка. 

## 3. Порядок реализации и полного развёртывания B

| Шаг | Реализация / зависимость | Развёртывание / обязательный контроль |
|---|---|---|
| D00 | M0: зависимости, API Kaneo workspace/project/task/relation, GitHub scopes, Flowable async/transactions | Зафиксировать версии, lockfile, локальные пакеты; исключить сетевой доступ к корпоративным данным |
| D01 | M1: editor bpmn-js, palette, metadata, import/export, простая панель | Build отдельно, пользовательская проверка drag/drop, arrows, branches, templates; технический PASS недостаточен |
| D02 | M2: server catalog, versioned template/team process, RLS, CAS, audit, connection registry | Отдельная миграция PostgreSQL владельцем схемы, не runtime user; резервная копия, restore drill, cross-team tests, без изменения старых строк |
| D03 | M3: compiler, safe profile, Flowable deploy/start/read/cancel, exact definition/version, child definitions, live graph | Новые endpoints с выключенным worker, deploy двух разных схем без пересборки, negative import, authorization, old-instance version pin |
| D04 | M4: durable work orders, async execution/outbox/inbox, artifact/evidence, typed mappings, human task actions, agent runtime | Проверить recovery, idempotency, protected edits, stale/duplicate events; один synthetic provider и один реальный локальный sandbox |
| D05 | M5: Kaneo adapter read/write, workspace authorization, all role tasks, result links, readback | Выделенная test area и отдельная API-identity; не перезаписывать рабочие задачи; реальная синхронизация и negative cases |
| D06 | M6: editable template P01/P02/P05, requirements/decomposition lifecycle | Реальный запуск на test story с явным допуском модели. Human edit, rework, approval, final TЗ in task, decomposition, role tasks; без auto approvals |
| D07 | M7: GitHub adapter, checkout/commit/PR/review events/readback | Выделенный тестовый repo, branch protections, allowlist, limited credentials; отказ PR с комментариями, тот же task, новая SHA, акцепт по утверждённому правилу |
| D08 | M8: approved other role templates, build/test/scan evidence, release prep | Фактический Sandbox/validator; Jenkins/Solar опциональны и не выдаются за реализованные. Полноценные тесты, ревью и результаты артефактов. Нет production deploy без отдельного допуска |
| D09 | M9: controlled cutover | Проверить все B checkpoints, backup/rollback, stop only verified runtime, switch new entry point to BPMN, no Workflow.STEPS in active path; old history and receipts readback |
| D10 | Unified startup / acceptance | Один deployment script с режимами Plan/Prepare/Deploy/Status/Verify/Rollback, который использует тот же versioned manifest, pin images, policy, source, migrations и artifact hashes. Повторный запуск не создаёт дубликатов. Не реализован в текущем кандидате |

D02–D10 ещё требуют реализации. Не выкатывать на действующий стенд частичный compiler или fixture delegate. Существующий WIP v4 не является основой нового исполнения: снять жёсткую маршрутизацию, не добавлять второй такой же автомат.

## 4. Проект будущего deployment script B

Контракт entry point: `deploy-bpmn-live.ps1 -Manifest <approved-local-manifest> -Mode Plan|Prepare|Deploy|Verify|Status|Rollback`. Это имя и интерфейс планируемого скрипта, не существующая команда. Не создавать «успешный» stub.

Manifest генерируется из проверенных результатов, включает source commit, dependency lock hash, frontend/JAR SHA, migration manifest, DB identity/backup ID, Flowable schema revision, accepted validator image/policy, permitted Kaneo workspace/project, GitHub repository ID, allowed provider profiles и evidence предыдущих проверок. Credentials только из защищённой локальной конфигурации, не manifest и не process XML. Отсутствующая/непринятая возможность запрещает запуск модели, использующей её.

- Plan: read-only проверка disk, versions, processes, ports, DB/volume IDs, access, schema, old runs, candidate completeness, required providers.
- Prepare: сборка в отдельный output; npm ci from approved cache, Maven offline, unit/contract/API/Flowable and browser tests. Не заменять работающие артефакты. Сохранить rollback pointers; DB backup and verified restore into separate DB. Повтор не скачивает образы и не пересобирает без изменения хеша.
- Deploy: только с подтверждёнными preconditions; миграция под владельцем схемы с проверкой RLS; worker disabled; старт новой версии и same-origin Workspace, проверка HTTP и старого history. Отдельная проверка API/durable outbox; старый процесс не возобновлять по изменённому hash.
- Verify: выполнить read-only startup checks; fixture test isolated; live synthetic B сценарий на выделенной области и repo по разрешённому плану; подтвердить actual human tasks, actual artifacts and receipts, explicit positive/negative transitions. Не включать Worker, если публикация/подключения не готовы. Скрипт не выдаёт approvals за человека.
- Rollback: выключить admission, остановить подтверждённые процессы без потери внешних эффектов, зафиксировать pending operations, вернуть проверенные артефакты/схему только по совместимому rollback plan. Не откатывать БД поверх новых рабочих задач вслепую. Никаких delete volume/prune или force reset.

## 5. Матрица сквозной приёмки B

| ID | Проверка | Реальное доказательство |
|---|---|---|
| E01 | Две области и две модели из одного шаблона | ID Kaneo, template/revision hashes, independent copies, no cross-scope access |
| E02 | Публикация изменённой схемы через UI | Flowable deployment/definition ID, running version fixed; без изменения JAR |
| E03 | Story от владельца продукта | Реальная story в Kaneo, создана связанная задача ТЗ; нет предварительного самосогласования |
| E04 | Агентское задание | Work order с exact inputs, model/role/knowledge refs, output; реальный вызов только по допуску |
| E05 | Аналитик дополняет и возвращает | Human revision, feedback, new agent result сохраняет защищённые поля, FAIL не затирает версию |
| E06 | Согласование и итог ТЗ | Реальные задачи назначенным людям, negative attempts, exact approval, итоговый документ доступен из задачи Kaneo |
| E07 | Декомпозиция | Отдельная задача только после E06; тимлид принимает список, Kaneo readback всех созданных ID и связей |
| E08 | Проектные работы | Задачи необходимых ролей, ADR/model/API/tests, проверенные входы/выходы и применимые реальные проверки |
| E09 | Реализация | Изолированный GitHub checkout, commit SHA, PR и связь с task; точные исходники |
| E10 | Исполнение тестов | Actual Sandbox/CI receipt по SHA, положительные/отрицательные тесты, QA не подставляет PASS |
| E11 | Отказ PR | Реальный changes requested/comments, та же задача Kaneo в доработке, комментарии доставлены |
| E12 | Акцепт PR | Новый SHA, актуальные проверки и независимое решение, принятая задача; merge policy отдельно |
| E13 | Выпуск/сопровождение | Версионированный комплект и runbook, доказательства готовности, не ложная поставка |
| E14 | Отказоустойчивость | Simulated lost response/restart, no duplicate task/PR/build; exact event correlation and reconciliation |
| E15 | Независимость модели от кода | С тем же бинарником новая модель меняет исполнителя и маршрут; новый процесс действительно исполняется |
| E16 | Сохранность старой среды | Все старые runs, notes, matrix, четыре historical receipts доступны, no unauthorized writes |
| E17 | Будущие Jenkins/Solar | Реальные API/build/scan evidence по commit digest, stale/duplicate/cancel. DEFERRED пока не допущены |

Каждый E-кейс: expected, actual, status PASS/FAIL/PARTIAL/NOT_RUN/DEFERRED, source SHA, process revision, evidence refs, affected resource IDs. Общий PASS B только при всех обязательных E01–E16 PASS; deferred будущие integrations явно отдельно. Полная реальная приёмка пока NO_GO. Наличие synthetic test не означает наличие real adapters.

## 6. Фактический статус кандидата

Код preview, ограниченного DraftProcessCompiler, BpmnOperationDelegate и BpmnConveyorTest добавлен в candidate/bpmn-modeler-m1. Fixture uses shared SDD metadata, flat subset of BPMN (start/end/tasks/exclusive/parallel). Нет server publication, полноценной проверки потока данных/политик, вложенных/async процессов, долговечных work orders, реального human authorization layer или подключения реальных адаптеров. Компилятор и делегат не зарегистрированы в рабочем Spring runtime. Fixture provider synchronous and in-memory; проверка всех восьми ролей — имитация предметных результатов, не реальные вызовы агентов. Jenkins/Solar simulated only. В текущей среде Node 22.16 и Java 21 доступны, npm registry DNS EAI_AGAIN, Maven/Flowable dependencies отсутствуют. Все семь draft diagrams проверены на уникальность ID и существование ссылок; fixture также проверена на достижимость узлов. Реальные npm/Maven/браузерные тесты ещё не запускались. Не выдавать их за пройденные. Сначала выполнить deploy-conveyor.ps1 на Windows и разобрать результат.

## Интеграционный инкремент: реальные сохранённые модели и чтение Kaneo

Добавлен кандидат отдельного серверного BPMN runtime с версиями, публикациями, native wait states, work orders, read-only адаптером и UI. [Инструкция запуска и границы приёмки](BPMN-RUNTIME-PILOT.md). Это не полный B/E01–E16: продуктовый конвейер заблокирован до реализации и допуска остальных операций. Сборка и интеграционная приёмка нового кандидата OPEN.
