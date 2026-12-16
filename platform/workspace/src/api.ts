import {gitError} from "./git-errors.ts";
/** Один same-origin транспорт; токен находится только в памяти, не в URL или хранилищах браузера. */
export class ApiFailure extends Error {
  constructor(public readonly status: number, public readonly code: string) { super(code); }
}
const labels: Record<string,string> = {
  "model-example-mismatch":"Ожидаемый результат контрольного примера расходится с правилом.",
  "model-language":"Выберите Java или JavaScript.",
  "model-domain":"Укажите разные значения для каждого поля. Допускается от 1 до 8 полей.",
  "model-duplicate":"Повторяется условие, поле или связь.",
  "model-size":"Сократите таблицу до 1024 комбинаций и 32 000 символов.",
  "model-format":"Проверьте формат таблицы.",
  "model-value":"Укажите непустое значение из допустимого набора.",
  "model-initial":"Выберите начальное состояние.",
  "model-target":"Проверьте конечное состояние.",
  "model-row":"Количество значений в строке не совпадает с числом полей.",
  "model-gap":"Заполните все комбинации.",
  "model-unreachable":"Есть недостижимое состояние. Проверьте переходы.",
  "model-examples":"Нужен хотя бы один контрольный пример.",
  "model-kind":"Нельзя менять тип существующего элемента.",
  "model-version":"Основа изменилась. Обновите модель.",
  "model-stale":"Сначала актуализируйте зависимости.",
  "model-coverage":"Укажите объект проверки.",
  "external-keys-required":"Для публикации нужны два разных открытых ключа Ed25519 для CI и внешнего согласующего.",
  "external-approval-required":"Нет действительной внешней подписи для этой редакции. Проверьте номер решения и срок действия.",
  "external-unexpected":"В этом шаге внешнее согласование не предусмотрено. Загрузите квитанцию CI без внешней подписи.",
  "handoff-key-missing":"Для передачи в Git администратор должен настроить открытый ключ CI.",
  "handoff-required":"Для этого решения требуется подписанный результат CI. Откройте раздел передачи в Git.",
  "handoff-invalid-proof":"Сервер отклонил квитанцию. Проверьте редакцию и запросите в CI новую подпись для этого задания.",
  "bpmn-module-graph":"Укажите уникальные модули, непересекающиеся Java-пакеты и зависимости без циклов.",
  "bpmn-module-project":"Проверьте ID и версию связанного проекта этой команды. Основной репозиторий уже включён в сборку.",
  "snapshot-capacity":"Для этого снимка требуется больший профиль Sandbox. Проверьте настройки проекта.",
  "snapshot-stage-unconfirmed":"Передача блока в Sandbox не подтверждена. Проверьте подключение исполнителя.",
  "bpmn-publication-source-mismatch":"Не удалось подтвердить исходную редакцию публикации. Просмотр и копирование остановлены.",
  "project-version-conflict":"Паспорт уже изменён. Обновите список проектов и проверьте последнюю версию.",
  "bpmn-project-skills":"Проверьте навыки проекта. Укажите непустой текст и уникальную пару роли и этапа для каждой проверки.",
  "bpmn-kaneo-project":"Проект архивирован или недоступен выбранной команде.",
  "kaneo-board-invalid":"Kaneo не подтвердил состав доски и признаки финальных колонок.",
  "project-invalid":"Сервер отклонил паспорт без указания поля. Проверьте версию сервера.",
  "project-model-changed":"Профиль модели изменился. Сохраните новую версию паспорта с действующей моделью.",
  "bpmn-git-request-unconfirmed":"GitHub не подтвердил запрос. Проверьте владельца, репозиторий, ветку и права подключения.",
  "bpmn-git-base-not-empty":"Для пилота нужна отдельная ветка без src, pom.xml, .github и openspec.",
  "bpmn-git-repository-not-admitted":"Нужен выделенный закрытый репозиторий, доступный стенду.",
  "bpmn-kaneo-columns":"Проверьте slug колонок Kaneo и признак финальной колонки.",
  "bpmn-kaneo-task-outside-project":"История не относится к проекту из паспорта.",
  "legacy-route-disabled":"Старый маршрут отключён. Откройте задачи и согласования в BPMN.",
  "bpmn-admission-blocked":"Модель не допущена к исполнению. Проверьте незавершённые интеграции.",
  "bpmn-task-assignee":"Войдите под ролью, которой назначено задание.",
  "bpmn-task-not-pending":"Задание уже не ожидает решения. Проверьте историю перед повторной отправкой.",
  "bpmn-task-input-changed":"Редакция изменилась. Сверьте ответы с актуальным документом.",
  "bpmn-run-not-active":"Процесс уже не активен. Проверьте его состояние.",
  "bpmn-engine-task-mismatch":"Текущее задание BPMN не совпадает с заданием в карточке. Нужна сверка процесса оператором.",
  "bpmn-publication-profile-mismatch":"Профиль публикации BPMN не совпадает с разрешёнными профилями стенда. Оператору нужно проверить совместимость обновления.",
  "bpmn-project-profile-mismatch":"Профиль сохранённого паспорта запуска не допущен на стенде. Оператору нужно сверить паспорт и версию стенда.",
  "bpmn-unresolved-work":"В процессе есть выполняющееся задание или неподтверждённый результат. Проверьте текущие операции.",
  "bpmn-runtime-conflict":"Состояние задания или редакция изменились. Обновите данные.",
  "bpmn-story-outside-team":"История не относится к выбранной области Kaneo.",
  "bpmn-operation-unknown":"Внешний результат не подтверждён. Повторный запуск автоматически не выполняется.",
  "bpmn-draft-conflict":"Черновик изменён другим пользователем. Экспортируйте несохранённую схему или откройте текущую серверную редакцию.",
  "bpmn-template-changed":"Редакция шаблона изменилась. Обновите интерфейс.",
  "bpmn-team-forbidden":"Нет доступа к этой области Kaneo.",
  "bpmn-draft-not-found":"Черновик не найден или архивирован.",
  "bpmn-draft-size":"Схема превышает допустимый размер.",
  "bpmn-draft-invalid":"Схема не является допустимым BPMN-черновиком.",
  unauthorized:"Неверный или отозванный токен.", forbidden:"Недостаточно полномочий.",
  "version-conflict":"Версия истории изменилась. Обновите материалы и повторите решение.",
  "gate-transition-rejected":"Переход запрещён: проверьте полномочия, оценку QA, квитанцию и основания согласования.",
  "tool-verification-not-passed":"Успешная квитанция для этого снимка не подтверждена.",
  "runtime-rejected":"Внутренний сервис отклонил запрос. Возможно, пакет знаний устарел или квитанция не найдена.",
  "workflow-version-changed":"Редакция процесса изменилась. Старый процесс нельзя продолжить.",
  "context-missing-or-invalid":"Не найден пригодный пакет знаний. Уточните вопрос или индекс источников.",
  "consultation-busy":"Исполнитель консультаций занят. Повторите вручную.",
  "runtime-busy":"Локальный сервис ограничил частоту запросов (429). Источник не уточнён.",
  "kaneo-upstream-http-429":"Kaneo ограничил частоту запросов (429). Подождите перед повторной попыткой.",
  "knowledge-busy":"Сервис знаний временно ограничил запросы.",
  "consultation-history-limit":"Лимит диалога исчерпан. Решение можно передать прямо из карточки вопроса.",
  "bpmn-decision-required":"Сначала передайте решения владельцу для подготовки новой редакции.",
  "approval-policy-required":"Сначала опубликуйте матрицу согласований.",
  "approval-policy-invalid":"Матрица неполна: проверьте назначения, независимость, обязательные роли и сроки.",
  "approval-policy-conflict":"Политика изменилась. Обновите настройки.",
  "artifact-approvals-required":"Не все обязательные артефакты утверждены.",
  "approval-sync-required":"Снимок изменился или задачи ещё не созданы. Актуализируйте согласования.",
  "approval-self-review":"Автор не может заменить независимого согласующего. Проверьте назначения.",
  "approval-task-not-current":"Задача больше не относится к актуальной редакции.",
  "approval-revision-conflict":"Редакция изменилась. Откройте текущие материалы.",
  "approval-external-evidence-required":"Необходимо зарегистрировать подтверждение внешнего согласования.",
  "artifact-rework-rejected":"Доработка недоступна: проверьте актуальную редакцию, этап, состояние и бюджет попыток.",
  "knowledge-request-rejected":"База знаний отклонила запрос. Проверьте права, уникальность редакции и актуальность выбранного документа.",
  "requirements-review-conflict":"Первичное ревью недоступно: обновите актуальную редакцию постановки.",
  "requirements-rework-conflict":"Доработка недоступна: проверьте состояние и оставшийся бюджет попыток.",
  "requirements-action-invalid":"Недопустимое действие с постановкой.",
  "story-product-owner-required":"Историю создаёт назначенный владелец продукта.",
  "requirements-editor-forbidden":"Редактировать ТЗ может только назначенный человек-аналитик.",
  "requirements-edit-state":"Редактирование доступно в остановленном процессе проектирования.",
  "requirements-edit-too-large":"ТЗ превышает текущий лимит 6000 символов в JSON. Сократите текст или разделите историю.",
  "requirements-existing-id-required":"Существующие идентификаторы нельзя удалять. Измените текст или добавьте новый пункт.",
  "requirements-node-id-or-kind":"Проверьте уникальность ID и неизменность типа существующего пункта.",
  "requirements-links":"Проверьте связи критериев с требованиями.",
  "requirements-no-change":"Содержимое ТЗ не изменилось.",
  "requirements-edit-conflict":"Редакция ТЗ или состояние процесса изменились.",
  "draft-changed":"Черновик изменился. Откройте актуальную редакцию.",
};
export function errorText(error: unknown): string {
  if(error instanceof ApiFailure) return gitError(error.code) ?? labels[error.code] ?? "Запрос отклонён ("+error.status+": "+error.code+").";
  return error instanceof Error && error.name==="AbortError" ? "Запрос отменён." : "Не удалось получить ответ локального сервиса.";
}
/** Запрещены произвольные адреса и переадресации; браузер никогда не обращается к модели напрямую. */
let refreshBearer:((token:string)=>Promise<string>)|undefined;
export function setBearerResolver(resolve?: (token:string)=>Promise<string>){refreshBearer=resolve;}
export async function request(token:string,path:string,options:RequestInit={}):Promise<Response> {
  if(!path.startsWith("/v1/") || path.startsWith("//")) throw new Error("Invalid API path");
  const headers=new Headers(options.headers);
  headers.set("Authorization","Bearer "+(refreshBearer?await refreshBearer(token):token));
  if(options.body) headers.set("Content-Type","application/json");
  const response=await fetch(path,{...options,headers,cache:"no-store",credentials:"omit",redirect:"error"});
  if(!response.ok) {
    let code="http-error";
    try {const payload=await response.json(); if(typeof payload.code==="string" && /^[a-zA-Z0-9_-]{1,100}$/.test(payload.code)) code=payload.code;} catch { /* No trusted error body. */ }
    throw new ApiFailure(response.status,code);
  }
  return response;
}
export async function api<T>(token:string,path:string,body?:unknown,signal?:AbortSignal):Promise<T> {
  const response=await request(token,path,{method:body===undefined?"GET":"POST",body:body===undefined?undefined:JSON.stringify(body),signal,headers:{Accept:"application/json"}});
  return await response.json() as T;
}
