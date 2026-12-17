import {useState} from "react";
import {compareStages,qualityMatch,readCostFile,routeMatch,type QualitySample,type StageValue} from "./cost-comparison";

export function CostComparison({current,names,samples=[]}:{current:StageValue[];samples?:QualitySample[];names:Record<string,string>}){
 const [rows,setRows]=useState<ReturnType<typeof compareStages>>([]);
 const [baseline,setBaseline]=useState<unknown>(null);
 const [failed,setFailed]=useState(false);
 async function load(file:File){
   setRows([]);setFailed(false);
   try{
     if(file.size>4194304)throw Error();
     const report=JSON.parse(await file.text());
     setBaseline(report.quality);
     setRows(compareStages(current,readCostFile(report)));
   }catch{setFailed(true);}
 }
 return <details>
   <summary>Сравнить расход с другим запуском</summary>
   <p>Выберите выгрузку sdlc-costs.json. Файл обрабатывается в браузере. Для сравнения используйте одинаковые задачи и модели. При неполных замерах разница скрыта. Сравнение хешей и типов контроля не заменяет проверку содержания.</p>
   <input type="file" accept=".json" aria-label="Замеры исходного запуска" onChange={e=>{
     const file=e.target.files?.[0];if(file)void load(file);
   }}/>
   {failed&&<p role="alert">Нужна корректная выгрузка версии 1–4 до 4 МиБ.</p>}
   {!!rows.length&&<table><thead><tr><th>Этап</th><th>Сопоставимость</th><th>Файл</th><th>При загрузке</th><th>Разница в токенах</th><th>Изменение к прошлому запуску</th></tr></thead>
    <tbody>{rows.map(r=><tr key={r.stage}><td>{names[r.stage]??r.stage}</td>
     <td>{routeMatch(samples,baseline,r.stage)?"Другой маршрут · совпали вход, результат этапа, профили и виды проверок":qualityMatch(samples,baseline,r.stage)}</td><td>{r.before?.toLocaleString()??"—"}</td><td>{r.current?.toLocaleString()??"—"}</td>
     <td>{r.delta===null?"—":r.delta.toLocaleString("ru",{signDisplay:"exceptZero"})}</td>
     <td>{r.delta===null||!r.before?"—":r.delta===0?"Без изменений":(r.delta<0?"Снижение ":"Рост ")+Math.abs(100*r.delta/r.before).toFixed(1)+"%"}</td></tr>)}</tbody></table>}
 </details>;
}
