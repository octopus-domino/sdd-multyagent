/** Draft-only capability catalog. Never dispatch operations from the browser. */
export type Kind="HUMAN"|"AGENT"|"SERVICE";
export type Field={key:string;label:string;type:"text"|"select"|"integer";required?:boolean;options?:string[]};
export type Operation={key:string;version:1;title:string;provider:string;kinds:Kind[];inputs:string[];outputs:string[];fields:Field[];availability:"PLANNED"|"EXISTING_COMPONENT"};
const field=(key:string,label:string,required=true):Field=>({key,label,type:"text",required});
const artifactField=field("artifactType","Тип артефакта");
const collectiveField=field("collectivePolicy","Команда: владелец;участник1,участник2;раунды",false);
const op=(key:string,title:string,provider:string,kinds:Kind[],inputs:string[],outputs:string[],fields:Field[]=[],availability:Operation["availability"]="PLANNED"):Operation=>({key,version:1,title,provider,kinds,inputs,outputs,fields,availability});
export const catalog:Operation[]=[
 op("human.work","Выполнить работу","Человек",["HUMAN"],["task","inputs"],["artifact"],[field("assignment","Назначение",false)]),
 op("human.produce","Подготовить результат","Человек",["HUMAN"],["task","context","inputs"],["artifact","outcome"],[artifactField]),
 op("human.rework","Доработать результат","Человек",["HUMAN"],["task","previousRevision","feedback","context"],["artifact","outcome"],[artifactField]),
 op("human.review","Ревью / ручная правка","Человек",["HUMAN"],["artifact"],["artifact","decision","feedback"],[artifactField,field("approvalScope","Область согласования: ALL или KINDS:...",false),collectiveField]),
 op("human.decide","Согласовать / утвердить","Человек",["HUMAN"],["artifact"],["decision","feedback"],[artifactField,field("approvalScope","Область согласования: ALL или KINDS:...",false),collectiveField]),
 op("agent.execute","Выдать задание агенту","Агенты",["AGENT"],["task","context","inputs"],["artifact","outcome"],[artifactField,field("developerTests","Тесты разработчика (code и automated-tests) · REQUIRED",false),field("profile","Профиль модели",false),field("maxOutputTokens","Бюджет ответа (токены)",false)],"EXISTING_COMPONENT"),
 op("agent.review","Заключение цифрового специалиста","Агенты",["AGENT"],["artifact"],["opinion"],[artifactField],"EXISTING_COMPONENT"),
 op("agent.integrate","Учесть замечания коллег","Агенты",["AGENT"],["artifact"],["artifact","outcome"],[artifactField],"EXISTING_COMPONENT"),
 op("review.plan","Определить необходимость доработки","Артефакты",["SERVICE"],["artifact"],["reviewAction"],[artifactField],"EXISTING_COMPONENT"),
 op("collective.review","Коллективное ревью","Агенты",["AGENT"],["artifact"],["opinion"],[artifactField,{...collectiveField,required:true}],"EXISTING_COMPONENT"),
 op("collective.plan","Оценить раунд обсуждения","Артефакты",["SERVICE"],["artifact"],["reviewAction"],[artifactField,{...collectiveField,required:true}],"EXISTING_COMPONENT"),
 op("stage.register","Проверить решение и зарегистрировать поручения","Артефакты",["SERVICE"],["artifact"],["route"],[artifactField,{...collectiveField,required:true}],"EXISTING_COMPONENT"),
 op("stage.receive","Получить замечания предыдущих этапов","Артефакты",["SERVICE"],["task"],["count"],[artifactField],"EXISTING_COMPONENT"),
 op("collective.integrate","Консолидировать редакцию","Агенты",["AGENT"],["artifact"],["artifact","outcome"],[artifactField,field("developerTests","Тесты разработчика (code и automated-tests) · REQUIRED",false),{...collectiveField,required:true},field("maxOutputTokens","Бюджет PATCH (токены)",false)],"EXISTING_COMPONENT"),
 op("agent.rework","Доработать с замечаниями","Агенты",["AGENT"],["task","previousRevision","feedback","context"],["artifact","outcome"],[artifactField,field("developerTests","Тесты разработчика (code и automated-tests) · REQUIRED",false),field("maxOutputTokens","Бюджет PATCH (токены)",false)],"EXISTING_COMPONENT"),
 op("kaneo.story.read","Прочитать историю","Kaneo",["SERVICE"],["storyId"],["story","revision"]),
 op("kaneo.task.create","Создать связанную задачу","Kaneo",["SERVICE"],["story","title"],["taskId"],[artifactField,field("role","Роль исполнителя"),field("title","Название задачи",false)]),
 op("kaneo.task.pick","Выбрать связанную задачу роли","Kaneo",["SERVICE"],["taskIds"],["taskId"],[artifactField]),
 op("kaneo.task.createMany","Создать задачи по декомпозиции","Kaneo",["SERVICE"],["story","decomposition"],["taskIds"]),
 op("kaneo.task.rework","Вернуть задачу с замечаниями","Kaneo",["SERVICE"],["taskId","feedback","revision"],["taskRevision"]),
 op("kaneo.task.assign","Назначить исполнителя","Kaneo",["SERVICE"],["taskId","assignment"],["taskRevision"]),
 op("kaneo.task.update","Изменить статус задачи","Kaneo",["SERVICE"],["taskId","status"],["taskRevision"],[field("statusRef","Статус Kaneo")]),
 op("kaneo.task.publish","Сохранить результат в задаче","Kaneo",["SERVICE"],["taskId","artifact"],["taskRevision","resultRef"],[artifactField]),
 op("kaneo.task.completePr","Завершить задачу по принятому PR","Kaneo",["SERVICE"],["taskId","prRef","headSha"],["taskRevision","resultRef"]),
 op("knowledge.pin","Получить и закрепить знания","База знаний",["SERVICE"],["query","team"],["contextPackage"],[],"EXISTING_COMPONENT"),
 op("artifact.validate","Проверить артефакт","Sandbox",["SERVICE"],["artifact"],["receipt","verdict"],[artifactField,field("developerTests","Тесты разработчика (code и automated-tests) · REQUIRED",false),field("profile","Профиль проверки",false)],"EXISTING_COMPONENT"),
 op("approval.plan","Определить необходимые согласования","Артефакты",["SERVICE"],["artifact"],["nextRole"],[artifactField,field("roleScopes","Роли и области: analyst=ALL;architect=ALL"),field("teamReview","Заключения двойников: REQUIRED",false),collectiveField],"EXISTING_COMPONENT"),
 op("artifact.accept","Принять проверенную редакцию","Артефакты",["SERVICE"],["artifact"],["artifactRevision"],[artifactField,collectiveField]),
 op("product.ready","Проверить готовность комплекта","Артефакты",["SERVICE"],[],["package","verdict"]),
 op("artifact.publish","Сохранить редакцию","Артефакты",["SERVICE"],["artifact","receipt"],["artifactRevision"]),
 op("git.checkout","Подготовить рабочую ветку","GitHub",["SERVICE"],["task","baseSha"],["repoRef","branch","headSha"]),
 op("git.commit","Зафиксировать изменения","GitHub",["SERVICE"],["changes","tests","branch","baseSha"],["headSha"]),
 op("git.pr.upsert","Создать или обновить PR","GitHub",["SERVICE"],["taskId","branch","headSha"],["prRef","headSha"],[field("checkedCommit","Только проверенный коммит: REQUIRED",false)]),
 op("git.pr.await","Получить решение по PR","GitHub",["SERVICE"],["prRef","headSha"],["decision","feedback"]),
 op("build.run","Запустить сборку и тесты","Jenkins",["SERVICE"],["headSha"],["buildRef","report","verdict"],[field("jobRef","Задание Jenkins")]),
 op("scan.run","Запустить проверку","Solar",["SERVICE"],["headSha"],["scanRef","report","verdict"],[field("scanProfile","Профиль проверки")]),
 op("sandbox.test","Выполнить локальные тесты","Sandbox",["SERVICE"],["artifact"],["receipt","verdict"],[field("profile","Профиль тестирования",false),field("commitFirst","Проверить коммит до PR: REQUIRED",false)],"EXISTING_COMPONENT")
];
export const roles=[["product","Владелец продукта"],["analyst","Аналитик"],["architect","Архитектор"],["lead","Тимлид / ИТ-лид"],["developer","Разработчик"],["peer","Независимый разработчик"],["qa","QA"],["sdet","SDET"],["devops","DevOps"],["operations","Сопровождение"],["security","ИБ"]] as const;
export const supportedRoles=(kind:Kind)=>roles.filter(([key])=>kind!=="AGENT"||!["product","peer","security"].includes(key));
export const defaultOperation=(kind:Kind)=>kind==="HUMAN"?"human.work":kind==="AGENT"?"agent.execute":"";
export const getOperation=(key:string)=>catalog.find(o=>o.key===key);
export type Mapping={port:string;source:string};
export type Condition={field:string;operator:"eq"|"neq"|"exists";value:string};
export function readMappings(raw:string):Mapping[]{if(!raw)return [];const v:unknown=JSON.parse(raw);if(!Array.isArray(v)||v.length>32||v.some(x=>!x||typeof x.port!=="string"||typeof x.source!=="string"))throw Error("Некорректное сопоставление входов.");return v;}
export function readCondition(raw:string):Condition|null{if(!raw)return null;const v=JSON.parse(raw);if(!v||typeof v.field!=="string"||!["eq","neq","exists"].includes(v.operator)||typeof v.value!=="string")throw Error("Некорректное условие.");return v;}
/** These are draft diagnostics, NOT server publication or security validation. */
export function taskIssues(kind:string,role:string,key:string,inputs:string,output:string):string[]{
 const issues:string[]=[];
 if(!["HUMAN","AGENT","SERVICE"].includes(kind))return ["Выберите тип исполнителя."];
 if(kind!=="SERVICE"&&!supportedRoles(kind as Kind).some(([r])=>r===role))issues.push("Укажите допустимую роль.");
 const operation=getOperation(key);
 if(!operation||!operation.kinds.includes(kind as Kind))issues.push("Выберите допустимое действие.");
 if(!output.trim())issues.push("Укажите ожидаемый результат.");
 try{const mappings=readMappings(inputs);if(new Set(mappings.map(m=>m.port)).size!==mappings.length)issues.push("Повторяющийся вход.");}catch{issues.push("Некорректное сопоставление входов.");}
 return issues;
}

/** Preserve the output contract when changing the executor of the same production task. */
export function operationForKind(key:string,kind:Kind):string|null{
 if(getOperation(key)?.kinds.includes(kind))return key;
 const pairs:Record<string,string>={"agent.execute":"human.produce","human.produce":"agent.execute","agent.rework":"human.rework","human.rework":"agent.rework"};
 const candidate=pairs[key];if(candidate&&getOperation(candidate)?.kinds.includes(kind))return candidate;
 // An independent human decision cannot become an agent's approval by toggling the executor.
 if(key==="human.decide"||key==="human.review")return null;
 return defaultOperation(kind);
}
