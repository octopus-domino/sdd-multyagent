# Приёмка Team Workspace
Статус PARTIAL / NOT ACCEPTED до полного локального запуска.

| ID | Проверка | Как выполнить | Статус |
|---|---|---|---|
| UI01 | Логика разрешённых действий, независимость QA, ИТ-лид | Node tests/view-model.test.ts | PASS: логика интерфейса |
| UI02 | Сравнение версий, отображение реального исполнителя | Node tests/view-model.test.ts | PASS: чистые функции |
| UI03 | AG-UI подмножество: привязка событий, неполные ответы | Node tests/consult-events.test.ts | PASS: разбор событий |
| UI04 | Полная npm/TypeScript/Vite сборка и статические ресурсы | npm ci, npm run build, Maven workspace-ui | NOT_RUN |
| UI05 | API/миграция/изоляция областей/RLS | Maven verify, PostgreSQL, workspace-smoke.py | NOT_RUN |
| UI06 | Хранение замечаний и отказ при смене редакции | workspace-smoke.py | NOT_RUN |
| UI07 | Реальные квитанции и решение ИТ-лида | Tool Gateway/Sandbox + orchestrator-smoke.py | NOT_RUN |
| UI08 | Консультации, отказ доступа, отзыв знаний | workspace-smoke.py, реальные модели | NOT_RUN |
| UI09 | Desktop/mobile, доступность, ошибки, визуальное ревью | Браузер на локальном стенде | NOT_RUN |
| UI10 | Отсутствие внешних вызовов, лицензии, SBOM, токены, XSS | Независимые сетевые и security-тесты | NOT_RUN |

Ни один сценарий не считать успешным до фактического запуска. Полный интерфейс не является подтверждением работоспособности всей платформы.

## Фактические результаты

Проверены локальные копии файлов коммита 0cd9023c96d223ffce5d514c81d75446173c0795; все Git blob SHA совпали с репозиторием:

| Файл | Git blob SHA |
|---|---|
| src/types.ts | 34550614127256e7ec8c0c3a38a7c3fca69b6d02 |
| src/view-model.ts | 5f458282d4e97310f5edd6b54ef217f6de535fe2 |
| src/consult-events.ts | c697adbefb43e74ecba1faef077b728f8f0a2d14 |
| tests/view-model.test.ts | 177aa854a915141827421254e8e9e01abbf274ca |
| tests/consult-events.test.ts | dc10f0624592f18b90015b3e9f9591ce410d3084 |
| package.json | 07e1dc0130a722ab7876c8e2466e71582672db7b |

- Node.js 22.16.0: node --experimental-strip-types --test tests/*.test.ts — 12 тестов, 12 PASS, 0 FAIL.
- TypeScript 5.8.3 (доступная локальная версия): tsc --strict --noEmit --target es2022 --module esnext --moduleResolution bundler --allowImportingTsExtensions src/*.ts — код выхода 0 для трёх проверенных модулей types, view-model, consult-events. Это не проверка всей React-сборки и не испытание закреплённой версии TypeScript 5.9.3.
- npm install --package-lock-only --offline --ignore-scripts --no-audit --no-fund — код выхода 1, ENOTCACHED: пакет @assistant-ui/react отсутствует в локальном кеше. Lockfile не сгенерирован.

Полная сборка React/assistant-ui/Vite, Maven, миграция PostgreSQL, HTTP-испытания, браузерный запуск и независимая оценка безопасности не выполнялись. Общий статус PARTIAL / NOT ACCEPTED. Утверждение возможности промышленного использования запрещено до прохождения оставшихся проверок.
