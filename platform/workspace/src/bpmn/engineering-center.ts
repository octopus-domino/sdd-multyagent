import type {Guidance} from "./practice-api.ts";
import {methodLibrary} from "./method-library.ts";
import {recipes} from "./delivery.ts";

export const areas=[
 ["BPMN","Маршруты и согласования"],
 ["DMN","Правила и зависимости"],
 ["BMAD","Методики и навыки"],
 ["Симулятор","Проверка маршрута"],
 ["Мониторинг","Фактические запуски"]
] as const;
export type Area=typeof areas[number][0];
export type Skill=Guidance["skills"][number];
export function methodsFor(rows:NonNullable<Guidance["decisions"]>,skills:Skill[]){
 return Object.entries(methodLibrary).map(([stage,method])=>{
  const recipe=recipes.find(r=>r.stage===stage);
  const skill=recipe&&skills.find(s=>s.name===recipe.name&&s.stage===stage&&s.role===recipe.role);
  return {stage,method,recipe,skill,bindings:rows.filter(r=>r.stage===stage&&r.method===method.key)};
 });
}
export function attachSkill(skills:Skill[],incoming:Skill){
 if(skills.length>=64)throw Error("Достигнут лимит в 64 навыка.");
 if(skills.some(s=>s.name===incoming.name&&s.stage===incoming.stage&&s.role===incoming.role))
  throw Error("Навык уже есть в настройках.");
 return [...skills,{...incoming,enabled:false}];
}
