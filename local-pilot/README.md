# LOCAL-PILOT — Calculator

Цель: домашний синтетический эксперимент Windows, GitHub, локальный Kaneo и авторизованный через ChatGPT Codex CLI. Облачные вызовы исключают использование реальных банковских материалов.

| Компонент | Решение | Состояние |
|---|---|---|
| Модель | Codex CLI 0.170.0 | Ручной вызов пользователя и разбор JSON подтверждены |
| Codex Adapter | Python, loopback HTTP | Код добавлен, реальный HTTP ещё не испытан |
| Трекер | Kaneo 2.50.0 | Compose и read-only probe добавлены; запуск не проверен |
| Сфера Код | GitHub | Адаптер предстоит |
| Team Workspace | Существующий React UI | Требуется сборка |
| Оркестратор/Approval | Java/Spring/Flowable | Требуется интеграционная приёмка |
| Knowledge Service | PostgreSQL, lexical search | Без embedding для пилота |
| Sandbox/Validation | Существующие профили Podman | Требуется запуск в отдельной Linux VM |
| Калькулятор | Java 21, API First, тесты | Предстоит разработка агентами |

[Codex Adapter](codex-adapter/README.md) · [Kaneo](kaneo/README.md). Не ослаблять действующие контрольные точки. Один оператор может симулировать роли только в явно обозначенном учебном режиме; это не подтверждает независимость ревью. Режим симуляции ещё не реализован.
