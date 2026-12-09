# Приёмка Team Workspace
Статус PARTIAL / NOT ACCEPTED до полного локального запуска.

| ID | Проверка | Как выполнить | Статус |
|---|---|---|---|
| UI01 | Логика разрешённых действий, независимость QA, ИТ-лид | Node tests/view-model.test.ts | NOT_RUN |
| UI02 | Сравнение версий, отображение реального исполнителя | Node tests/view-model.test.ts | NOT_RUN |
| UI03 | AG-UI подмножество: привязка событий, неполные ответы | Node tests/consult-events.test.ts | NOT_RUN |
| UI04 | Полная npm/TypeScript/Vite сборка и статические ресурсы | npm ci, npm run build, Maven workspace-ui | NOT_RUN |
| UI05 | API/миграция/изоляция областей/RLS | Maven verify, PostgreSQL, workspace-smoke.py | NOT_RUN |
| UI06 | Хранение замечаний и отказ при смене редакции | workspace-smoke.py | NOT_RUN |
| UI07 | Реальные квитанции и решение ИТ-лида | Tool Gateway/Sandbox + orchestrator-smoke.py | NOT_RUN |
| UI08 | Консультации, отказ доступа, отзыв знаний | workspace-smoke.py, реальные модели | NOT_RUN |
| UI09 | Desktop/mobile, доступность, ошибки, визуальное ревью | Браузер на локальном стенде | NOT_RUN |
| UI10 | Отсутствие внешних вызовов, лицензии, SBOM, токены, XSS | Независимые сетевые и security-тесты | NOT_RUN |

Ни один сценарий не считать успешным до фактического запуска. Полный интерфейс не является подтверждением работоспособности всей платформы.
