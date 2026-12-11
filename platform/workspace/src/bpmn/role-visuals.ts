/** View-only visual vocabulary. No role, color or geometry changes to the authored BPMN. */
export type VisualKind="AGENT"|"HUMAN"|"SERVICE"|"STAGE"|"CONTROL";
export type RoleVisual={label:string;short:string;path:string};
export const roleVisuals:Record<string,RoleVisual>={
 analyst:{label:"Аналитик",short:"АН",path:"M5 3h10l4 4v14H5z M14 3v5h5 M8 12h8 M8 16h6"},
 architect:{label:"Архитектор",short:"АР",path:"M9 3h6v5H9z M3 16h6v5H3z M15 16h6v5h-6z M12 8v4 M6 16v-4h12v4"},
 lead:{label:"ИТ-лид",short:"ЛИД",path:"M4 20V4 M4 5h14l-3 4 3 4H4 M9 20h8"},
 developer:{label:"Разработчик",short:"DEV",path:"M8 6l-6 6 6 6 M16 6l6 6-6 6 M14 4l-4 16"},
 peer:{label:"Независимый разработчик",short:"REV",path:"M7 6l-5 5 5 5 M15 6l5 5-5 5 M9 19l3 3 7-7"},
 qa:{label:"Тестировщик / QA",short:"QA",path:"M9 3h6l1 3h3v15H5V6h3z M8 13l3 3 5-6"},
 sdet:{label:"Автотестировщик / SDET",short:"SDET",path:"M7 3h10 M10 3v7l-6 9q-1 2 2 2h12q3 0 2-2l-6-9V3 M8 16h8"},
 devops:{label:"DevOps",short:"OPS",path:"M12 3l8 5-8 5-8-5z M4 12l8 5 8-5 M4 16l8 5 8-5"},
 operations:{label:"Сопровождение",short:"СОП",path:"M3 4h18v13H3z M8 21h8 M12 17v4 M5 11h4l2-4 3 7 2-3h3"},
 security:{label:"Безопасность",short:"ИБ",path:"M12 3l8 3v6q0 6-8 9-8-3-8-9V6z M8 12l3 3 5-6"},
 product:{label:"Владелец продукта",short:"ВП",path:"M3 4h18v16H3z M3 9h18 M7 14h4 M13 14h4 M7 17h4"},
 kaneo:{label:"Kaneo / задачи",short:"TASK",path:"M4 4h7v16H4z M14 4h6v8h-6z M14 15h6v5h-6z"},
 git:{label:"Git / репозиторий",short:"GIT",path:"M6 4v16 M6 7c10 0 12 3 12 9 M4 3h4v4H4z M4 17h4v4H4z M16 14h4v4h-4z"},
 validator:{label:"Автоматический валидатор",short:"VAL",path:"M5 3h14v18H5z M8 12l3 3 5-6"},
 sandbox:{label:"Sandbox / выполнение",short:"BOX",path:"M12 3l9 5v8l-9 5-9-5V8z M3 8l9 5 9-5 M12 13v8"},
 knowledge:{label:"База знаний",short:"КБ",path:"M3 4h8v16H3z M13 4h8v16h-8z M6 8h2 M16 8h2 M6 12h2 M16 12h2"},
 runtime:{label:"Оркестратор",short:"AUTO",path:"M9 3h6v5H9z M3 16h6v5H3z M15 16h6v5h-6z M12 8v4 M6 16v-4h12v4"},
 unassigned:{label:"Роль не назначена",short:"?",path:"M9 8a3 3 0 1 1 5 2c-2 2-2 2-2 4 M12 18v1"},
 stage:{label:"Подпроцесс",short:"",path:"M3 4h18v16H3z M7 8h10v8H7z M12 10v4 M10 12h4"},
};
export const kindLabels:Record<VisualKind,string>={AGENT:"Цифровой двойник",HUMAN:"Человек",SERVICE:"Автоматизация",STAGE:"Подпроцесс",CONTROL:"Управление маршрутом"};
export const kindColors:Record<VisualKind,{fill:string;stroke:string;ink:string}> = {
 AGENT:{fill:"#eee9f8",stroke:"#785d9c",ink:"#53397b"},HUMAN:{fill:"#e8f2f8",stroke:"#417ca0",ink:"#245775"},
 SERVICE:{fill:"#f2f4f6",stroke:"#8193a1",ink:"#465867"},STAGE:{fill:"#e6f4ee",stroke:"#4c8874",ink:"#326855"},
 CONTROL:{fill:"#ffffff",stroke:"#64748b",ink:"#405365"}
};
export function visualKind(type:string,kind:string):VisualKind{
 if(type==="bpmn:CallActivity"||type==="bpmn:SubProcess")return "STAGE";
 if(/Task$/.test(type)){
  if(type==="bpmn:UserTask"||type==="bpmn:ManualTask"||kind==="HUMAN")return "HUMAN";
  return kind==="AGENT"?"AGENT":"SERVICE";
 }
 return "CONTROL";
}
export function roleVisual(kind:VisualKind,role:string,operation:string):RoleVisual{
 if(kind==="STAGE")return roleVisuals.stage;
 if(kind==="AGENT"||kind==="HUMAN")return roleVisuals[role]??roleVisuals.unassigned;
 if(kind==="SERVICE"){
  if(operation.startsWith("kaneo."))return roleVisuals.kaneo;
  if(operation.startsWith("git."))return roleVisuals.git;
  if(operation==="artifact.validate")return roleVisuals.validator;
  if(operation.startsWith("sandbox."))return roleVisuals.sandbox;
  if(operation.startsWith("knowledge."))return roleVisuals.knowledge;
  return roleVisuals.runtime;
 }
 return roleVisuals.runtime;
}
