# LOCAL-PILOT — Knowledge Service

Не изменяет БД Kaneo и CoDoc. Отдельный контейнер PostgreSQL 16 с pgvector на 127.0.0.1:55432. Расширение нужно текущей схеме, даже если используется только лексический поиск. Схема создаётся отдельной ролью-владельцем; приложение получает ограниченный login knowledge_app. Инициализация только при первом создании volume. Пароли сохраняются локально в local-pilot/database/.env (игнорируется Git); ограничьте доступ к каталогу своим тестовым пользователем. Не удалять .env или volume, не выполнять down -v. Не копировать секреты в чат.

В том же PowerShell, где запущен Model Gateway:
```powershell
cd C:\sandpr\sdd-multyagent
git pull --ff-only
& .\local-pilot\database\start.ps1
docker compose -p sdd-pilot-db --env-file .\local-pilot\database\.env -f .\local-pilot\database\compose.yaml ps
```
Дождаться healthy. При ошибке посмотреть логи только этого проекта. Не выводить docker inspect с окружением. На следующем этапе в этом же PostgreSQL можно создать отдельную БД оркестратора и отдельные роли.

```powershell
mvn.cmd -f platform/pom.xml -pl knowledge-service -am package
& .\local-pilot\knowledge\start.ps1
Invoke-RestMethod http://127.0.0.1:8187/actuator/health
```
Проверка health — после запуска. Затем прочитать три файла documents; они задают только учебные ограничения, инженерные стандарты и правила тестирования, не готовое ТЗ калькулятора. Для импорта:
```powershell
python .\local-pilot\knowledge\seed.py
```
После просмотра точных документов и хешей оператор может явно активировать их:
```powershell
python .\local-pilot\knowledge\seed.py --activate
```
Ввести ACTIVATE CALCULATOR, если содержание принято для учебного эксперимента. Это имитация разделения ролей одним человеком, не независимое согласование. Источник — точный Git blob. Импорт повторяемый; не заменяет отличающуюся активную редакцию. Поиск `calculatorpilot`, service `calculator`, mode lexical. Скрипт проверяет создание и повторное чтение пакета, отсутствие межобластного доступа. GPT и embedding не вызываются.

Статус: скрипты подготовлены, Docker/Maven/HTTP ещё не испытаны. Применимость нового API калькулятора в правилах Artifact Validation и адаптация паспортов ролей — отдельный следующий шаг до запуска полноценного процесса. Никаких изменений промышленной политики.
