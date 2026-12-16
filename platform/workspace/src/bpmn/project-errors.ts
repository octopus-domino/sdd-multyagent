import {roleNames} from "../view-model.ts";

const titles:Record<string,string>={
  name:"Название проекта",service:"Код сервиса в базе знаний",projectId:"Проект Kaneo",
  publicationId:"Опубликованный процесс",query:"Запрос к базе знаний",purpose:"Продукт и границы проекта",
  technology:"Технологии и ограничения",repository:"GitHub · владелец/репозиторий",branch:"Базовая ветка",
  reviewers:"Ревьюеры GitHub",synthetic:"Подтверждение учебного проекта",
  openStatus:"Открыто · slug",reworkStatus:"Доработка · slug",doneStatus:"Готово · slug",
  assignees:"Исполнитель Kaneo",profiles:"Профиль модели",focus:"Специализация",extras:"Навыки команды",
  memory:"Общая память проекта",contextMode:"Контекст всей истории",strategy:"Стратегия подготовки запроса",
  mcpReads:"Доступ через MCP",reviewTokens:"Ответ на ревью",inputBytes:"Лимит запроса",
  idleSeconds:"Время без активности",stageTimeouts:"Время работы Codex по этапам",fullStages:"Всегда полный контекст",
  tokenBudget:"Порог предупреждения",adaptive:"Адаптивная память",operationBudget:"Лимит на задание",stageBudget:"Лимит на этап",storyBudget:"Лимит на запуск",
  buildModules:"Модули и связанные репозитории",sandboxResource:"Снимок Sandbox",batchNodes:"Пунктов за запрос",
  reuse:"Повторное использование заключений",targetedReview:"Адресное ревью",verifyChanges:"Подтверждение исправлений",
  expand:"Расширение контекста",form:"Паспорт проекта",runtime:"Конфигурация стенда",github:"Подключение GitHub"
};
const limits:Record<string,number>={name:120,service:63,query:500,purpose:1200,technology:600,repository:201,
  branch:81,reviewers:410,focus:600,buildModules:4096};
const reasons:Record<string,string>={
  required:"Заполните поле.",identifier:"Нужен ID или slug от 1 до 128 символов. Начните с латинской буквы или цифры. Допустимы также точка, дефис и подчёркивание.",
  "service-format":"Начните со строчной латинской буквы. Затем допустимы строчные латинские буквы, цифры и дефис.",
  "service-bound":"Для репозитория стенда сохраните код сервиса из активного манифеста.",
  "projectId-bound":"Доска этого паспорта отличается от доски активного манифеста. Для нового калькулятора запустите New-Calculator.ps1 с новым ключом. Старый паспорт менять не нужно.",
  "repository-format":"Укажите владельца и имя через / без URL и двух точек подряд. Каждая часть до 100 символов.",
  "repository-platform":"Нельзя публиковать код продукта в репозиторий самой платформы.",
  "branch-format":"Начните с латинской буквы или цифры. Допустимы точка, дефис и подчёркивание. Исключите / и две точки подряд.",
  "reviewers-format":"Укажите от 1 до 10 логинов через запятую. В логине до 39 латинских букв, цифр или дефисов.",
  "synthetic-required":"Подтвердите, что проект учебный и содержит только синтетические данные.",
  "publicationId-required":"Выберите опубликованный процесс. Если список пуст, опубликуйте схему для текущего профиля стенда.",
  "projectId-required":"Выберите доступную доску команды.",absent:"Колонка с таким slug отсутствует на выбранной доске.",
  final:"Выберите финальную колонку Kaneo.",active:"Выберите нефинальную колонку Kaneo.",
  open:"Колонка совпадает с «Открыто». Выберите отдельную финальную колонку.",
  rework:"Колонка совпадает с «Доработка». Выберите отдельную финальную колонку.",
  structure:"Структура данных не соответствует текущей версии формы. Обновите страницу и откройте паспорт заново.",
  unknown:"Сохранённые настройки содержат параметр или роль, которых нет в текущей конфигурации стенда.",
  missing:"Для этой роли нет настройки в старом паспорте. Используйте паспорт текущего стенда.",
  unavailable:"Модель недоступна на стенде. Выберите профиль из списка.",
  type:"Ожидается текстовое значение. Выберите настройку заново.",
  "mcpReads-policy":"Для объектной сборки выберите 4, 8, 16 или 32 обращения. Отключите дополнительное расширение контекста.",
  "fullStages-policy":"Проверьте список этапов. Объектная сборка несовместима с полным контекстом отдельных этапов.",
  "contextMode-inactive":"Удалите переопределения памяти либо выберите активный режим.",
  "inputBytes-policy":"Допустимо от 16 000 до 240 000 байт.", "reviewTokens-policy":"Допустимо от 512 до 8192 токенов.",
  "tokenBudget-policy":"Допустимо от 1000 до 240 000 токенов.", "batchNodes-policy":"Выберите от 1 до 8 пунктов.",
  "runtime-config":"Стенд не смог создать исполнителей. Проверьте конфигурацию ролей и подключений на сервере.",
  "github-config":"Не удалось создать клиент репозитория. Проверьте подключение GitHub на стенде.",
  policy:"Значение недопустимо для выбранного режима. Выберите доступный вариант."
};
export type ProjectIssue={field:string;message:string};
export function projectIssue(code:string,fallback:string):ProjectIssue{
  const [,key,reason,role]=/^passport-([a-zA-Z]+)-([a-z]+)(?:-([a-zA-Z]+))?$/.exec(code)??[];
  if(key && Object.hasOwn(titles,key)){
    const who=role?(Object.hasOwn(roleNames,role)?roleNames[role]:role):"";
    const hint=reason==="length"?"Максимум "+(limits[key]??128)+" символов.":
      reasons[key+"-"+reason]??(Object.hasOwn(reasons,reason)?reasons[reason]:fallback);
    return {field:key+(role?"."+role:""),message:titles[key]+(who?" · "+who:"")+" — "+hint};
  }
  const external:Record<string,string>={
    "bpmn-module-graph":"buildModules","bpmn-project-skills":"extras","bpmn-kaneo-project":"projectId",
    "kaneo-board-invalid":"projectId","bpmn-publication-profile-mismatch":"publicationId",
    "bpmn-git-base-not-empty":"branch","bpmn-git-base-changed":"branch","bpmn-git-ref":"branch",
    "bpmn-git-repository-not-admitted":"repository"
  };
  const field=Object.hasOwn(external,code)?external[code]:code.startsWith("bpmn-git-api-")?"repository":"";
  return {field,message:field?titles[field]+" — "+fallback:fallback};
}
