import {exitGuidance} from "./retry-guidance.ts";
import {gitError} from "../git-errors.ts";
import {subject} from "./decision-consolidation.ts";
import type {Reply,Work,Consultation} from "./runtime-api.ts";

export type Issue={id:string;sourceTaskId:string;from:string;to:string;target:string;severity:string;observation:string;recommendation:string;topic?:string};
export type Group={key:string;target:string;items:Issue[]};
export function priorAnswer(replies:Reply[],type:string,target:string,topic?:string){
 if(!topic)return;
 for(let i=replies.length-1;i>=0;i--){
  const r=replies[i];
  if(r.type!==type)continue;
  const match=r.decisions?.find(d=>d.target===target&&d.topic===topic);
  if(match)return {actor:r.actor,taskId:r.taskId,answer:match.answer};
 }
}
export function decisionModel(work:Work[],raw:string,type:string,policy:string){
 const meta=(w:Work)=>w.result._sdd as Record<string,unknown>|undefined;
 const plan=work.filter(w=>w.operation==="collective.plan"&&w.state==="COMPLETE"&&w.inputs.artifact===raw&&
  meta(w)?.artifactType===type&&meta(w)?.collectivePolicy===policy).at(-1);
 const data=plan?.result.reviewAction==="HUMAN"?meta(plan):undefined;
 const issues:Issue[]=Array.isArray(data?.issues)?data.issues:[];
 // Historical v4 plans have no decisions array. Keep their blockers and questions actionable.
 const decisions:Issue[]=Array.isArray(data?.decisions)?data.decisions:issues.filter(i=>["BLOCKER","QUESTION"].includes(i.severity));
 const groups=new Map<string,Group>();
 for(const i of decisions){
  const key=JSON.stringify([plan?.taskId,i.target,...subject(i)]);
  if(!groups.has(key))groups.set(key,{key,target:i.target,items:[]});
  groups.get(key)!.items.push(i);
 }
 const technical=issues.filter(i=>!decisions.some(d=>d.id===i.id&&d.sourceTaskId===i.sourceTaskId));
 return {planId:plan?.taskId,reason:typeof data?.routingReason==="string"?data.routingReason:"",groups:[...groups.values()],technical,ready:!!data,producer:data?.producerTaskId};
}
export function decisionFeedback(groups:Group[],answers:Record<string,string>){
 if(groups.some(g=>!answers[g.key]?.trim()))return "";
 return ["Решения по текущей редакции. Внеси их в документ и связанные критерии. Остальные технические замечания отработай самостоятельно в пределах принятых требований.",
  ...groups.map(g=>g.target+" ["+[...new Set(g.items.map(i=>i.id))].join(", ")+"] — "+answers[g.key].trim())].join("\n");
}
export function readableAnswer(raw:string){
 const text=raw.trim().replace(/^\x60{3}(?:json)?\s*/i,"").replace(/\x60{3}$/,"").trim();
 if(!/^[{[]/.test(text))return raw;
 try{
  const data=JSON.parse(text);
  const parts=[data?.summary,data?.answer,data?.message];
  if(Array.isArray(data?.findings))for(const f of data.findings){
   if(typeof f?.target==="string"){
    const label=({BLOCKER:"Блокирует приёмку",QUESTION:"Нужно решение",MAJOR:"Существенное замечание",MINOR:"Уточнение"} as Record<string,string>)[f.severity]??"Замечание";
    parts.push("#### "+label+" · "+f.target);
   }
   if(typeof f?.observation==="string")parts.push(f.observation);
   if(typeof f?.recommendation==="string")parts.push("**Предложение** — "+f.recommendation);
  }
  const visible=parts.filter(s=>typeof s==="string"&&s.trim()).join("\n\n");
  if(visible)return visible;
 }catch{/* An incomplete envelope isn't a user-facing answer. */}
 return "Ответ пришёл в служебном формате. Передайте решение через карточку вопроса.";
}
export function nextTurn(rows:Consultation[],roles:string[],question:string){
 for(let count=Math.min(rows.length,roles.length-1);count>0;count--){
  if(rows.slice(-count).every((r,i)=>r.state==="COMPLETE"&&r.role===roles[i]&&r.question===question.trim()&&r.evidence.mode==="TEAM_DISCUSSION"))return count;
 }
 return 0;
}

/** Older discussion receipts embed the owner's JSON inside an immutable text envelope. */
export function readableFeedback(raw:string){
 const start=raw.indexOf('{"schemaVersion":"sdd-collective-opinion-1"');
 const end=raw.lastIndexOf("}");
 if(start<0||end<=start)return raw;
 return raw.slice(0,start)+"\n\n"+readableAnswer(raw.slice(start,end+1))+"\n\n"+raw.slice(end+1);
}
const patchErrors:Record<string,string>={
 "invalid":"Ответ получен, но предложенные правки не прошли проверку. Точная причина в этой попытке не сохранена.",
 "format":"Двойник вернул правки в неверном формате.",
 "json":"Ответ с правками содержит некорректный JSON.",
 "hash":"В ответе указан другой отпечаток исходной редакции.",
 "field":"Двойник попытался изменить общие поля вне области замечания.",
 "node":"Правка пункта отклонена. В этой попытке не сохранено, что именно не прошло проверку — ID, поля или связи.",
 "node-exists":"CREATE использует занятый ID. Для изменения существующего пункта используй его ID и set.",
 "node-missing":"Для обновления указан ID, которого нет в исходной редакции. Сверь ID с previousArtifact.nodes. Для нового пункта используй CREATE.",
 "node-relation":"Неверная операция со связью. Проверь LINK или UNLINK и ID цели, отличной от исходного пункта.",
 "node-link-state":"Связь уже добавлена или уже отсутствует. Сверь links исходной редакции и передай только изменения.",
 "node-set":"Для изменения пункта нужны ID и непустой объект set. Не смешивай set с полями полного пункта.",
 "node-delta":"Изменения не соответствуют исходным полям или связям. Сверь исходные facts и links. Передай только изменённые значения, добавляй только новые связи и удаляй только существующие.",
 "node-facts":"Поля facts не соответствуют типу пункта. Проверь имена, значения и длину по схеме этого типа.",
 "node-value":"В set указано недопустимое поле или значение. Проверь непустой текст и заголовок до 200 символов.",
 "node-duplicate":"Один ID указан в нескольких правках. Объедини изменения пункта в одну операцию.",
 "node-shape":"В полном пункте отсутствуют обязательные поля или неверен их тип. Для существующего пункта передай только изменения через set.",
 "node-empty":"Нельзя удалить все пункты документа.",
 "node-dangling":"Осталась ссылка на удаляемый пункт. Сохрани пункт или исправь разрешённые связи.",
 "kind":"Двойник изменил тип существующего пункта.",
 "partial":"В новой версии пункта потеряны поля исходного документа.",
 "scope":"Правки выходят за пределы замечаний или отсутствует связь с указанным пунктом.",
 "file":"Файл в правках содержит недопустимый путь или содержимое.",
 "capacity":"Превышена ёмкость редактора.",
 "source":"Исходная редакция не соответствует заданию. Проверьте версию документа.",
 "no-change":"Двойник вернул документ без требуемых изменений."
};
const collectiveErrors:Record<string,string>={
 "bpmn-collective-contract":"Проверка командного обсуждения остановлена. По этому коду нельзя установить точную причину. При повторе двойник получит шаблон и подсказки по прошлым попыткам.",
 "bpmn-collective-stored-opinion":"Сохранённое заключение не соответствует редакции или роли. Нужна проверка истории процесса.",
 "bpmn-collective-resolution-unproven":"Двойник отметил замечание как исправленное, но соответствующий пункт не изменился.",
 "bpmn-collective-reply-count":"Число решений не совпало с числом замечаний. Нужен отдельный ответ на каждое замечание.",
 "bpmn-collective-reply-id":"В списке решений пропущен, повторён или подменён идентификатор замечания.",
 "bpmn-collective-reply-rationale":"Обоснование решения отсутствует или превышает 240 символов.",
 "bpmn-collective-reply-status":"Статус решения или состав его полей не прошёл проверку.",
 "bpmn-collective-reply-question":"Двойник попытался закрыть вопрос, требующий решения человека.",
 "bpmn-collective-reply-binding":"Заключение не соответствует роли, типу документа или его редакции.",
 "bpmn-collective-reply-findings":"Проверьте структуру замечаний, ссылки на пункты и количество замечаний в заключении.",
 "bpmn-collective-reply-length":"Текст заключения или замечания пуст либо превышает ограничение длины.",
 "bpmn-collective-reply-format":"Заключение двойника не соответствует ожидаемой структуре.",
 "bpmn-collective-reply-checks-shape":"В checks нужен массив проверок.",
 "bpmn-collective-reply-checks-id":"В проверке отсутствует строковый id замечания.",
 "bpmn-collective-reply-checks-duplicate":"В checks повторяется id замечания.",
 "bpmn-collective-reply-checks-unknown":"В checks указан чужой или неизвестный id.",
 "bpmn-collective-reply-checks-status":"В поле status проверки допустимы только VERIFIED и OPEN.",
 "bpmn-collective-reply-checks-reason":"В проверке отсутствует непустая строка reason.",
 "bpmn-collective-reply-checks-length":"Поле reason в проверке превышает 240 символов.",
 "bpmn-collective-reply-checks-fields":"Строка checks допускает только id, status и reason.",
 "bpmn-collective-reply-checks":"Ответ по ранее внесённым правкам отклонён. В этой попытке подробная причина ошибки checks не сохранена."
};
export function patchRejected(code?:string|null){
 return !!code&&code!=="bpmn-agent-patch-source"&&(code.startsWith("bpmn-collective-reply-")||code==="bpmn-collective-resolution-unproven"||code.startsWith("bpmn-agent-patch-")||code==="bpmn-agent-protected-human-content"||code==="bpmn-agent-assembled-artifact-limit");
}
export function failureMessage(code:string){
 const advice=exitGuidance(code);if(advice)return advice;
 if(code.endsWith("-codex-idle-timeout"))return "Codex остановлен из-за отсутствия событий. Проверьте время ожидания в паспорте проекта.";
 if(code.endsWith("-codex-timeout"))return "Истекло время вызова Codex. Настройки доступны в паспорте проекта. Сохранённые части остаются в черновике.";
 if(code==="bpmn-agent-plan-invalid")return "План отклонён. У каждой работы должны быть уникальный ID, название, описание и допустимая пара роли и этапа приёмки.";
 if(code==="bpmn-decomposition-task-role")return "Исполнитель не соответствует выбранному этапу приёмки.";
 if(code==="bpmn-approved-review-mismatch")return "Не удалось подтвердить заключения по согласованной редакции. Повторное ревью остановлено. Требуется проверка оператора.";
 const git=gitError(code);if(git)return git;
 if(Object.hasOwn(collectiveErrors,code))return collectiveErrors[code];
 if(code.startsWith("bpmn-agent-patch-"))return patchErrors[code.slice("bpmn-agent-patch-".length)]??"Правки не прошли проверку.";
 if(code==="bpmn-agent-protected-human-content")return "Двойник попытался изменить защищённую правку человека.";
 if(code.startsWith("bpmn-assembly-")&&code!=="bpmn-assembly-invalid"){
  const reason:Record<string,string>={
   "structure":"В структуре документа неверны тип, состав разделов или связи пунктов.",
   "structure-json":"Первый ответ не удалось разобрать как один JSON-объект.",
   "checkpoint-json":"Не удалось прочитать сохранённую часть. Требуется проверка оператора.",
   "placeholder":"Сборщик отклонил задание на часть документа. В этой попытке точная причина не записана.",
   "placeholder-shape":"Агент передал неверный формат задания на часть документа.",
   "placeholder-empty":"Агент оставил пустым задание на часть документа.",
   "placeholder-position":"Задание на часть документа попало за пределы текста пункта или файла.",
   "placeholder-length":"Текст задания на часть длиннее допустимого размера самого пункта или файла.",
   "node-id":"Обнаружены повторяющиеся или недопустимые идентификаторы пунктов.",
   "part-json":"Ответ на запрос части не удалось разобрать как один JSON-объект.",
   "object-conflict":"Объект с таким ключом уже сохранён с другим содержимым. Исходная версия сохранена.",
   "object-fields":"В порции обнаружено неизвестное поле или неверный тип раздела.",
   "object-end":"В ответе отсутствует логический признак завершения done.",
   "object-open":"Остался незакрытый фрагмент файла. Ожидается продолжение с last=true.",
   "object-incomplete":"Для готового документа нужны заголовок, описание, apiChange и хотя бы один пункт.",
   "object-anchor":"Фрагмент исходника не найден, встречается несколько раз или пересекается с другой правкой. Исходная редакция сохранена.",
   "object-stalled":"Присланная порция не добавила новых объектов. Автоматический цикл остановлен.",
   "object-facts":"Поля модели не соответствуют типу объекта. Повторите с указанием обязательных полей facts. Для конечных правил проверьте все комбинации и примеры.",
   "object-node":"Проверьте ID, текст и связи пункта или структуру правки.",
   "object-format":"Структура файла или порции не соответствует объектному формату.",
   "part-keys":"В ответе на запрос части пропущены, повторены или добавлены пункты.",
   "part-text":"Вместо текста пункта получено пустое значение или объект.",
   "part-length":"При сборке превышен действовавший на момент попытки предел размера части. Проверьте сохранённый прогресс.",
   "part-count":"Исчерпан лимит запросов на сборку документа."
  };
  if(code.startsWith("bpmn-assembly-object-missing-")){
   const fields:Record<string,string>={title:"заголовок",summary:"описание",apichange:"тип изменения API",nodes:"пункты документа"};
   const missing=code.slice("bpmn-assembly-object-missing-".length).split("-").map(k=>fields[k]).filter(Boolean);
   if(missing.length)return "После дозапроса по-прежнему отсутствуют "+missing.join(", ")+". Черновик сохранён.";
  }
  return reason[code.slice("bpmn-assembly-".length)]??"Сборка остановлена до проверки.";
 }
 if(code==="bpmn-assembly-invalid")return "Состав или формат частей не совпал с заданием. Неполная редакция не отправлена на проверку.";
 if(code==="bpmn-agent-assembled-artifact-limit")return "После применения правок документ превысил лимит сборки. Предыдущая редакция сохранена.";
 if(code.endsWith("invalid-codex-answer"))return "Адаптер отклонил ответ. В старой версии возможны превышение размера, пустой ответ, неверная кодировка или защита от секретов.";
 if(code.endsWith("codex-answer-too-long"))return "Ответ превысил лимит передачи. Новая редакция не принята. При повторе доработки агент получит указание разделить изменения.";
 if(code.endsWith("codex-answer-empty"))return "Адаптер не получил итоговый текст.";
 if(code.endsWith("codex-answer-invalid-utf8"))return "Не удалось прочитать ответ в кодировке UTF-8.";
 if(code.endsWith("codex-answer-key-material"))return "Ответ отклонён из-за возможного ключевого материала.";
 if(code==="context-budget-exceeded"||code.endsWith("input-limit"))return "Материалы не поместились в запрос модели.";
 if(code.startsWith("model-gateway-http-429"))return "Шлюз моделей временно ограничил запросы.";
 if(code==="kaneo-upstream-http-429")return "Kaneo временно ограничил запросы.";
 return "Операция не завершена.";
}

// Keep all source keys for the server and audit. Generic advice needs matching facts too.
export function technicalGroups(issues:Issue[]):Issue[][]{
 const groups=new Map<string,Issue[]>();
 for(const i of issues){
  const action=i.recommendation.normalize("NFC").trim().replace(/\s+/gu," ");
  const key=JSON.stringify([i.target,i.to,i.severity,action,action.length<35?i.observation:""]);
  const items=groups.get(key)??[];
  items.push(i);
  groups.set(key,items);
 }
 return [...groups.values()];
}
