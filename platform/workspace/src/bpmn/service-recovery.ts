import type {Work} from "./runtime-api";

export type Effect={operation:string;phase:string;reference:string;actor:string;at:string};
export function effectsOf(w:Work):Effect[]{
 const effects=(w.result?._sdd as {effects?:Effect[]}|undefined)?.effects;
 return Array.isArray(effects)?effects:[];
}
export function validationProblem(code:string){
 if(code==="bpmn-validation-running")return "Шлюз ещё выполняет проверку. Сверьте результат позже.";
 if(code==="bpmn-validation-missing")return "Для этой редакции квитанция пока не найдена. Повтор использует прежний ключ запроса.";
 if(code==="bpmn-artifact-size")return "Пакет проверки превышает допустимый размер. До валидатора он не дошёл.";
 if(code==="bpmn-validation-storage")return "Не удалось сохранить результат проверки. Сверьте квитанцию.";
 if(code==="bpmn-validation-executor-error")return "Среда проверки завершилась без отчёта. Проверьте Sandbox перед повтором.";
 if(code.startsWith("bpmn-validation-dependency"))return "Не удалось подтвердить предыдущую редакцию или политику проверки.";
 if(code.startsWith("bpmn-receipt-"))return "Квитанция не прошла проверку целостности или полноты. Этап не завершён.";
 if(code.startsWith("bpmn-validation-read-"))return "Не удалось прочитать квитанцию Tool Gateway. Проверьте доступность шлюза и выполните сверку.";
 if(code.startsWith("bpmn-validation-submit-"))return "Шлюз не подтвердил отправку. Сначала сверьте квитанцию.";
 return "Результат проверки пока не подтверждён. Сначала сверьте квитанцию.";
}
export function recoveryState(w:Work){
 const events=effectsOf(w);
 const validation=w.operation==="artifact.validate";
 const cards=["kaneo.task.create","kaneo.task.createMany"].includes(w.operation);
 const code=w.failureCode??"";
 const canValidate=validation&&w.state==="UNKNOWN"&&code!=="bpmn-validation-running"&&!code.startsWith("bpmn-validation-dependency");
 const canResume=cards&&w.state==="UNKNOWN"&&events.some(e=>e.phase==="START");
 const linked=new Set(events.filter(e=>e.phase==="LINKED").map(e=>e.operation)).size;
 return {validation,cards,canValidate,canResume,linked,events};
}
