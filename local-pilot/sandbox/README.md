# LOCAL-PILOT — Java/Maven Sandbox

10.12.2026 пользователь подтвердил Ubuntu 24.04, systemd, cgroup2fs, rootless Podman 4.9.3 с контроллерами cpu/memory/pids, успешный Alpine smoke (128 MiB / 32 PID / 1 CPU). Seccomp и точная команда Sandbox отдельно проверяются новым smoke. WSL не считается полноценной границей промышленной безопасности. Только синтетика, без корпоративных секретов.

Из прежней сессии Windows PowerShell:
```powershell
cd C:\sandpr\sdd-multyagent
git pull --ff-only
& .\local-pilot\sandbox\build-java.ps1
```
Передача только выбранных закоммиченных файлов через tar/stdin, без подключения C:, без Maven settings.xml и токенов. Сборка доверенного публичного базового образа с сетью, затем финального образа без сети; все исполнения используют исходную неизменённую sandbox.command. Фиксируется действительный image ID, версия Maven и Java. Тег источника плавающий: это домашний кандидат, не воспроизводимый промышленный образ. Транзитивные зависимости и пакеты ещё не зафиксированы SBOM/lock. Maven кеш прогревается доверенным POM Spring Boot 3.5.8. Проверки Java (UID, seccomp, caps, no-new-privileges, read-only, сеть, CPU/RAM/PID), отрицательный Java, реальный Maven offline/JUnit, отрицательный JUnit. Не ослаблять ограничения ради прохождения.

Статус: скрипты подготовлены, ещё не выполнены на стенде. Успех не означает допуск произвольных данных. Artifact Validation image, HTTP Sandbox/Tool Gateway, интеграции и отдельная учебная политика всё ещё не готовы. Worker должен оставаться выключенным.

## Повторное испытание после исправления Maven Resolver

На стенде подтверждены проверки rootless, seccomp, cgroups, Java isolation и отрицательный Java. Maven остановился на попытке открыть файл .locks в read-only репозитории. Исправление переносит только lock-файлы Resolver в ограниченный tmpfs `/tmp/sdd-maven-locks`; кеш, режим offline, отсутствие сети и ограничения контейнера остаются неизменными. Отрицательный JUnit smoke теперь требует подтверждения фактического assertion failure, а не только exit code 1. Для повторной проверки без скачивания базового образа: `& .\local-pilot\sandbox\build-java.ps1 -ReuseBase`. Новый образ и исправление ещё не испытаны.

### Второе исправление Maven Resolver

Пользователь подтвердил, что абсолютный путь к lock-файлам был перенесён в /tmp, но ошибка открытия канала повторилась на junit-platform-engine. Точная причина второго сбоя не установлена: возможны исчерпание файловых дескрипторов или особенности реализации файловых блокировок. Не увеличиваем лимит nofile и не меняем read-only. Для единственного Maven JVM в отдельном контейнере с неизменяемым кешем применяем `aether.syncContext.named.factory=rwlock-local` и `aether.syncContext.named.nameMapper=gav`, сохраняя блокировки между потоками. См. https://maven.apache.org/resolver/maven-resolver-named-locks/. Добавлен `-e` для диагностики следующего прогона. Повторить `build-java.ps1 -ReuseBase`. До успешных положительной и отрицательной проверок Maven/JUnit профиль не принят. Исправление не испытано на реальном стенде.
