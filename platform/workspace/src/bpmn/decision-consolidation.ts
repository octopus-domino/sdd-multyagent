import type {Issue} from "./decision-model.ts";

export type Resolution={id:string;status:string;rationale:string};
export type Source={role:string;text:string;issue:Issue;owner:boolean};
export type Proposal={text:string;points:string[];sources:Source[]};

/** Presentation only. Never change the evidence, issue IDs or the set of decisions. */
function normalize(text:string){
 return text.trim().replace(/\s+/gu," ").replace(/\.$/u,"")
  .replace(/^(?:Владельцу продукта|Человеку) (?:предлагается )?/iu,"")
  .replace(/^(?:Зафиксировать|Закрепить) /iu,"Зафиксировать ");
}

// Recognise a delivery plan only if every clause is accounted for. A changed
// condition, missing approval, exception or different milestone stays separate.
type Delivery={first?:string;check?:string;reference?:string;conditional?:boolean};
function delivery(text:string):Delivery|undefined{
 let rest=normalize(text);
 // Separate the delivery terms from provenance requests. Preserve both in the submitted text.
 const explicit=rest.match(/^Подтвердить (?:первый этап с (.{1,120}?)|(.{1,120}?) на первом этапе)(?:, а работающий UI реализовать| и работающий UI) после допуска форматов\. (?:Сослаться на запись решения в ([A-Z][A-Z0-9_]+)\. )?(?:Для при[её]мки полного продукта сохранить проверку ([A-Z][A-Z0-9_]+) в браузере|Сохранить ([A-Z][A-Z0-9_]+) в браузере для при[её]мки полного продукта)$/iu);
 const conditional=rest.match(/^Привязать этапность к точной записи решения человека\. Если записи нет, вынести на решение (.{1,120}?) на первом этапе и работающий UI после допуска форматов\. Сохранить браузерную проверку для при[её]мки полного продукта$/u);
 if(explicit||conditional){
  const first=explicit?.[1]?.replace(/^сервером,/u,"сервер,").replace(/ проектом /u," проект ")??explicit?.[2]??conditional![1];
  if(/(?:^|\s)(?:не|кроме|без|если|либо|или|после|до)(?:\s|$)/iu.test(first))return;
  return {first,reference:explicit?.[3],check:explicit?.[4]??explicit?.[5],conditional:!!conditional};
 }
 let first:string|undefined;
 const stage=rest.match(/^Зафиксировать (?:первый этап с (.{1,120}?)|(.{1,120}?) (?:за первым этапом|как первый этап))(?=, (?:оформить|утвердить|а допуск|сохранив)|\. Реализацию| и (?:оформить|утвердить|допустить))/u);
 if(stage){
  first=stage[1]?.replace(/(^| )сервером(?=,| )/gu,"$1сервер").replace(/ проектом /gu," проект ")??stage[2];
  if(/(?:^|\s)(?:не|кроме|без|если|либо|или|после|до)(?:\s|$)/iu.test(first))return;
  rest=rest.slice(stage[0].length).replace(/^[.,]? (?:и |а )?/u,"").replace(/^Реализацию /u,"реализацию ");
  const admission=rest.match(/^(?:(?:оформить|утвердить) допуск форматов реализации UI для следующего этапа|допуск форматов реализации UI оформить для следующего этапа|допустить форматы для следующего этапа с реализацией UI|сохранив реализацию UI после допуска форматов|реализацию UI запланировать после допуска форматов)/u);
  if(!admission)return;
  rest=rest.slice(admission[0].length).replace(/^(?:\. |,? (?:и |а )?)/u,"");
  if(!rest)return {first};
 }
 const acceptance=rest.match(/^(?:Зафиксировать предъявление полного продукта к при[её]мке|предусмотреть при[её]мку полного продукта|предъявить полный продукт к при[её]мке|Полный продукт предъявить к при[её]мке|при[её]мку полного продукта(?: проводить)?) после (?:реализации UI (?:в допущенных форматах )?и )?(?:проверки|подтверждения) ([A-Z][A-Z0-9_]{1,63}) в браузере$/u);
 if(!acceptance)return;
 return {first,check:acceptance[1]};
}

/** Old plans sometimes omitted topic. Keep ambiguous observations independent. */
export function subject(issue:Issue){
 if(issue.topic)return ["topic",issue.topic];
 if(delivery(issue.recommendation))return ["delivery","UI"];
 return ["observation",issue.observation.trim()];
}

export function consolidate(items:Issue[],prior:Issue[],resolutions:Resolution[],owner:string):Proposal[]{
 const sources:Source[]=[];
 for(const issue of items){
  if(prior.some(p=>p.id===issue.id&&p.sourceTaskId===issue.sourceTaskId)){
   const resolution=resolutions.find(r=>r.id===issue.id&&r.status==="OPEN");
   if(resolution?.rationale.trim())sources.push({role:owner,text:resolution.rationale,issue,owner:true});
  }
  sources.push({role:issue.from,text:issue.recommendation,issue,owner:false});
 }
 const options=new Map<string,Proposal>();
 const plans=sources.map(s=>delivery(s.text));
 const full=plans.filter(p=>p?.first&&p.check);
 const references=(first:string,check:string)=>new Set(full.filter(p=>p?.first===first&&p.check===check&&p.reference).map(p=>p!.reference!));
 sources.forEach((source,index)=>{
  const plan=plans[index];
  // A partial observation can support a complete proposal only when unambiguous.
  const matches=plan?full.filter(p=>(!plan.first||plan.first===p!.first)&&(!plan.check||plan.check===p!.check)):[];
  const unique=new Set(matches.map(p=>JSON.stringify([p!.first,p!.check])));
  const candidate=unique.size===1?matches[0]:undefined;
  const refs=candidate?references(candidate.first!,candidate.check!):new Set<string>();
  const complete=refs.size<=1?candidate:undefined;
  const key=complete?JSON.stringify(["delivery",complete.first,complete.check]):JSON.stringify(["text",normalize(source.text)]);
  if(!options.has(key)){
   const points=complete?[
    "Первый этап — "+complete.first+".",
    "Реализация UI — на следующем этапе после допуска форматов.",
    "Приёмка полного продукта — после проверки "+complete.check+" в браузере."
   ]:[];
   if(complete){
    if(plans.some(p=>p?.conditional&&p.first===complete.first))points.push("Сверить этапность с решением человека. Если записи нет, запросить подтверждение.");
    for(const ref of refs)points.push("Сослаться на запись решения в "+ref+".");
   }
   options.set(key,{text:points.length?points.join(" "):source.text,points,sources:[]});
  }
  options.get(key)!.sources.push(source);
 });
 return [...options.values()];
}

/** Emphasize only the different words. Keep the whole sentence and its negations visible. */
export function difference(options:string[],index:number){
 const words=options.map(text=>text.trim().split(/\s+/u));
 const row=words[index];
 const plain={start:"",change:"",end:options[index]};
 if(words.length<2)return plain;
 const shortest=Math.min(...words.map(w=>w.length));
 let left=0,right=0;
 while(left<shortest&&words.every(w=>w[left]===row[left]))left++;
 while(right<shortest-left&&words.every(w=>w.at(-1-right)===row.at(-1-right)))right++;
 if(!left&&!right||left+right===row.length)return plain;
 return {start:row.slice(0,left).join(" "),change:row.slice(left,row.length-right).join(" "),end:row.slice(row.length-right).join(" ")};
}
