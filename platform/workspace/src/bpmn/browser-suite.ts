/** Read-only diagnostics for saved receipts, including runs predating detailed UI checks. */
export const browserFile="src/test/browser/ui.json";
export function inspectBrowserSuite(raw:string){
 const issues:string[]=[],groups:string[]=[];
 const ids=new Set<string>();
 const row=(item:unknown):item is Record<string,unknown>=>!!item&&typeof item==="object"&&!Array.isArray(item);
 const actions=["click","fill","select","press"],checks=["text","value","visible"];
 let count=0;
 function visit(list:unknown[],path:string,depth:number){
  if(!list.length||depth>16){issues.push(path+" · Пустая группа или слишком глубокая вложенность");return}
  list.forEach((value,i)=>{
   const at=path+"["+i+"]";
   if(Array.isArray(value)){
    groups.push(at+" · Вложенная группа из "+value.length+" элементов");
    visit(value,at,depth+1);
    return;
   }
   count++;
   if(!row(value)){issues.push(at+" · Нужен объект сценария");return}
   const {id,steps}=value;
   const name=typeof id==="string"?id+" · "+at:at;
   if(Object.keys(value).length!==2||!("id" in value)||!("steps" in value))issues.push(name+" · Допустимы только id и steps");
   if(typeof id!=="string"||!/^[A-Z][A-Z0-9_]{2,63}$/.test(id)||ids.has(id))issues.push(name+" · Нужен уникальный ID из 3–64 заглавных латинских букв, цифр и подчёркиваний, начиная с буквы");
   else ids.add(id);
   if(!Array.isArray(steps)||steps.length<2||steps.length>40){issues.push(name+" · Требуется от 2 до 40 шагов");return}
   let action=false;
   steps.forEach((step,j)=>{
    const prefix=name+" · Шаг "+(j+1)+" · ";
    if(!Array.isArray(step)||![...actions,...checks].includes(step[0])){issues.push(prefix+"Неизвестная команда · "+JSON.stringify(step).slice(0,120));return}
    const op=step[0];
    action ||= actions.includes(op);
    const length=["click","visible"].includes(op)?2:3;
    if(step.length!==length)issues.push(prefix+op+" требует "+length+" строки, получено "+step.length);
    else if(step.some(s=>typeof s!=="string"||[...s].length>240))issues.push(prefix+"Нужны строки до 240 символов");
    else if(!step[1].trim())issues.push(prefix+"Пустой селектор");
   });
   if(!action)issues.push(name+" · Добавьте действие click, fill, select или press");
   if(!checks.includes(steps.at(-1)?.[0]))issues.push(name+" · Шаг "+steps.length+" · Завершите проверкой text, value или visible");
  });
 }
 try{
  const suite:unknown=JSON.parse(raw);
  if(!row(suite)||Object.keys(suite).length!==1||!Array.isArray(suite.cases))issues.push("Нужен объект с единственным массивом cases");
  else visit(suite.cases,"cases",0);
 }catch{issues.push("Синтаксическая ошибка JSON")}
 if(count>16)issues.push("Сценариев "+count+" при лимите 16");
 return {count,issues,groups};
}
