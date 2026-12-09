# Приёмка Tool Gateway и Sandbox

Общий статус PARTIAL / NOT ACCEPTED до полного испытания. Ранее выполненные проверки прежнего автомата не подтверждают изменения.

| ID | Проверка | Как выполнить | Статус |
|---|---|---|---|
| X01 | Протокол: пути, поля, лимиты, ключи | test_execution.py | PASS |
| X02 | Неизменяемость квитанций, конфликт ID, перезапуск | test_execution.py | PASS |
| X03 | Формирование параметров запуска | test_execution.py | PASS (параметры, не реальная изоляция) |
| X04 | Реальный запуск Java, положительный и отрицательный исход | smoke.py на допущенном стенде | NOT_RUN |
| X05 | Реальный Maven с локальным кешем | Отдельный проект с проходящими/падающими тестами | NOT_RUN |
| X06 | Сеть, права, host mounts, секреты | Независимая проверка на выделенной VM | NOT_RUN |
| X07 | CPU/RAM/PID/таймаут/вывод/очистка | Испытания ресурсных ограничений и сбоя | NOT_RUN |
| X08 | G-IMPLEMENT: QA и ИТ-лид, тот же снимок и квитанция | verify-workflow.sh, orchestrator-smoke.py | PARTIAL: чистый автомат PASS, HTTP NOT_RUN |
| X09 | Ревью PR: условный архитектор, ИТ-лид, запрет отрицательного QA | verify-workflow.sh, HTTP | PARTIAL: чистый автомат PASS, HTTP NOT_RUN |
| X10 | Сборка всего Java-проекта, OpenAPI и совместимость | Maven verify, контрактные испытания | NOT_RUN |

Успех команды не подтверждает корректность всех требований. Квитанция не является доказательством промышленной готовности. Не заменять результаты тестов фиктивными статусами.

## Фактически выполнено

Проверены локальные копии исходников коммита 3abd7a1d3f0b72c916cf8e52d7e9ab6e8cd24eff. Контрольные суммы Git blob совпали с репозиторием (git hash-object):

| Файл | Git blob SHA |
|---|---|
| Workflow.java | 3ed2906672884f3769f4a813c411946035e9184d |
| WorkflowChecks.java | c7ecb7b4fc08158c4183ab6d91adff4cd590ad7f |
| protocol.py | a46302366ab7a0e3f0f7e986c7dc022662cb899b |
| sandbox.py | 7ebe02f79eca75e3908d772c4cd9090ca6e55b0c |
| tool_gateway.py | 22f6c2bd4ef814eb84687e58984006850f4b7d6b |
| test_execution.py | 94e0ee4844ad39feb057f23e1eaf912a27ee829a |

- OpenJDK 21.0.12.1: javac --release 21 -encoding UTF-8 -d classes Workflow.java WorkflowChecks.java; java -cp classes WorkflowChecks. Код выхода 0; PASS: 119 workflow assertions.
- Python: python3 -m unittest -v test_execution. Код выхода 0; Ran 8 tests; OK (6 тестов протокола, 1 квитанций, 1 формирования параметров запуска). SQLite использовалась фактически, Podman не запускался.

В среде отсутствуют Maven, PostgreSQL и Podman; прямой Git-доступ из терминала не работает из-за DNS. Не выполнялись сборка Spring Boot, HTTP-испытания, создание образа, Java/Maven внутри контейнера, проверки реальной изоляции и фактических лимитов. Статус PARTIAL / NOT ACCEPTED. Предыдущие PR #1–#3 объединены с main по указанию владельца, это не отменяет блокирующие проверки.
