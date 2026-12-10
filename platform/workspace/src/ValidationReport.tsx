import type {ArtifactValidation} from "./types";

/** Положительный результат формальной проверки не означает успешного исполнения кода. */
export function ValidationReport({report}:{report?:ArtifactValidation|null}){
  if(!report) return <p className="notice">Формальная проверка не зарегистрирована для этой редакции.</p>;
  const counts=report.checks.reduce((acc,c)=>({...acc,[c.status]:(acc[c.status]??0)+1}),{} as Record<string,number>);
  return <section className="validation-report">
    <div className="panel-heading"><h3>Формальный контроль артефакта и связей пакета</h3><span className={"status "+(report.status==="PASS"?"complete":"blocked")}>{report.status}</span></div>
    <p>{counts.PASS??0} успешных · {counts.FAIL??0} нарушений · {counts.ERROR??0} ошибок исполнения · {counts.WARN??0} предупреждений · {counts.NOT_RUN??0} не выполнено · {counts.NOT_APPLICABLE??0} не применимо</p>
    <div className="table-scroll"><table><thead><tr><th>Правило / инструмент</th><th>Место</th><th>Статус</th><th>Результат</th></tr></thead>
      <tbody>{report.checks.map((c,i)=><tr key={i}><td><strong>{c.ruleId}</strong><small>{c.validator}</small></td><td className="mono wrap">{c.location}</td><td><span className={"status "+(c.status==="PASS"?"complete":c.status==="FAIL"||c.status==="ERROR"?"blocked":"ready")}>{c.status}</span></td><td>{c.message}</td></tr>)}</tbody></table></div>
    <dl><dt>Квитанция</dt><dd className="mono wrap">{report.receiptId??"Не получена"}</dd><dt>Хеш политики</dt><dd className="mono wrap">{report.policySha256}</dd><dt>Хеш пакета</dt><dd className="mono wrap">{report.bundleSha256??"Не подтверждён"}</dd></dl>
    <p className="tiny muted">В версии 2 специализированные инструменты проверяют только текущий артефакт. Схемы и трассировка проверяют связанный пакет. Сборка, тесты и смысловое ревью остаются отдельными проверками.</p>
  </section>;
}
