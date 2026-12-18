import {StorySettings} from "./StoryContextPanel";
import {artifactNames} from "./RuntimeRoute";
import { ProjectSummary } from "./ProjectSummary";
import { useEffect, useState, useRef } from "react";
import {createPortal} from "react-dom";
import {projectIssue,type ProjectIssue} from "./project-errors";
import { ApiFailure, errorText } from "../api";
import { roleNames } from "../view-model";
import { listDrafts, type AuthoringConnection } from "./authoring-api";
import * as R from "./runtime-api";
import * as P from "./project-api";
import RuntimePanel from "./RuntimePanel";
import "./projects.css";

export default function ProjectWorkspace({
  connection: c,
  initialEdit,
  onClose,
}: {
  connection: AuthoringConnection;
  initialEdit?: P.Revision;
  onClose: () => void;
}) {
  const [data, setData] = useState<P.Catalog>(),
    [boards, setBoards] = useState<R.Project[]>([]),
    [pubs, setPubs] = useState<R.Publication[]>([]);
  const [names, setNames] = useState<Record<string, string>>({}),
    [err, setErr] = useState(""),
    [loading, setLoading] = useState(true);
  const [edit, setEdit] = useState<P.Revision|undefined>(initialEdit),
    [run, setRun] = useState<P.Revision>(),
    [history, setHistory] = useState<P.Revision[]>([]);
  const [reload, setReload] = useState(0),
    [message, setMessage] = useState("");
  useEffect(() => {
    let live = true;
    setLoading(true);
    setErr("");
    Promise.all([P.catalog(c), R.projects(c), R.publications(c), listDrafts(c)])
      .then(([catalog, projects, all, drafts]) => {
        if (!live) return;
        setData(catalog);
        setBoards(projects);
        setPubs(all.filter((p) => p.profile === catalog.profile));
        setNames(Object.fromEntries(drafts.map((d) => [d.id, d.name])));
      })
      .catch((e) => {
        if (live) setErr(errorText(e));
      })
      .finally(() => {
        if (live) setLoading(false);
      });
    return () => {
      live = false;
    };
  }, [c.token, c.team.id, reload]);
  if (run) return <RuntimePanel connection={c} passport={run} onClose={() => setRun(undefined)} />;
  const label = (p: R.Publication) =>
    (names[p.draftId] ?? "BPMN") + " · ред. " + p.draftVersion + " · " + p.id.slice(0, 8);
  async function showHistory(id: string) {
    setLoading(true);
    setErr("");
    try {
      setHistory(await P.revisions(c, id));
    } catch (e) {
      setErr(errorText(e));
    } finally {
      setLoading(false);
    }
  }
  if (edit && data)
    return (
      <Editor
        key={edit.id}
        c={c}
        item={edit}
        data={data}
        boards={boards}
        pubs={pubs}
        label={label}
        cancel={() => initialEdit?onClose():setEdit(undefined)}
        saved={(row) => {
          if(initialEdit){onClose();return;}
          setData({ ...data, projects: [row, ...data.projects.filter((p) => p.id !== row.id)] });
          setHistory([]);
          setEdit(undefined);
          setErr("");
          setMessage("Сохранена версия " + row.version + " · " + row.settings.name);
        }}
      />
    );
  return (
    <section className="projects">
      <header className="page-heading">
        <div>
          <span className="eyebrow">{c.team.name} · Учебный контур</span>
          <h1>Проекты</h1>
          <p>Паспорт связывает историю Kaneo с процессом, командой, знаниями и репозиторием.</p>
        </div>
        <div className="actions">
          <button onClick={onClose}>Команды</button>
          <button disabled={loading} onClick={() => setReload((x) => x + 1)}>
            Обновить
          </button>
          <button
            className="primary"
            disabled={!data || loading || !pubs.length}
            onClick={() =>
              data &&
              setEdit({
                id: crypto.randomUUID(),
                version: 0,
                author: "",
                createdAt: "",
                settings: data.defaults,
              })
            }
          >
            Создать проект
          </button>
        </div>
      </header>
      {err && (
        <p role="alert" className="notice error">
          {err}
        </p>
      )}
      {message && (
        <p className="notice" role="status">
          {message}
        </p>
      )}
      {loading && <p>Загружаем настройки…</p>}
      {data && !loading && !pubs.length && (
        <p className="notice">
          В разделе «Управление инженерным процессом → BPMN» опубликуйте продуктовую схему для текущего профиля стенда.
        </p>
      )}
      {data && !data.projects.length && (
        <section className="panel">
          <h2>Первый паспорт</h2>
          <p>
            Для калькулятора оставьте загруженные настройки CALC и выберите опубликованную схему. Для другого
            сервиса измените проект Kaneo, знания и репозиторий.
          </p>
        </section>
      )}
      {data?.projects.map((row) => {
        const s = row.settings,
          pub = pubs.find((p) => p.id === s.publicationId);
        return (
          <article className="panel" key={row.id}>
            <div className="panel-heading">
              <div>
                <span className="eyebrow">
                  {s.service} · версия {row.version}
                </span>
                <h2>{s.name}</h2>
              </div>
              <div className="actions">
                <button
                  disabled={loading}
                  onClick={() => (history[0]?.id === row.id ? setHistory([]) : void showHistory(row.id))}
                >
                  Версии
                </button>
                <button disabled={loading} onClick={() => setEdit(row)}>
                  Настроить
                </button>
                <button disabled={!pub || loading} className="primary" onClick={() => setRun(row)}>
                  Запустить историю
                </button>
              </div>
            </div>
            <div className="project-fields">
              {[
                ["Kaneo", boards.find((b) => b.id === s.kaneo.projectId)?.name ?? s.kaneo.projectId],
                ["Процесс", pub ? label(pub) : "Выберите актуальную публикацию"],
                ["GitHub", s.github.repository + " · " + s.github.baseBranch],
                ["Поиск знаний", s.query],
              ].map(([k, v]) => (
                <div key={k}>
                  <small>{k}</small>
                  <div>{v}</div>
                </div>
              ))}
            </div>
            {history[0]?.id === row.id &&
              history.map((r) => (
                <details key={r.version}>
                  <summary>
                    Версия {r.version} · {r.author} · {r.createdAt.slice(0, 16)}
                  </summary>
                  <ProjectSummary settings={r.settings} />
                </details>
              ))}
          </article>
        );
      })}
    </section>
  );
}

function Editor({
  c,
  item,
  data,
  boards,
  pubs,
  label,
  cancel,
  saved,
}: {
  c: AuthoringConnection;
  item: P.Revision;
  data: P.Catalog;
  boards: R.Project[];
  pubs: R.Publication[];
  label: (p: R.Publication) => string;
  cancel: () => void;
  saved: (r: P.Revision) => void;
}) {
  const [f, set] = useState(() => P.formOf(item.settings)),
    [pub, choose] = useState(pubs.find((p) => p.id === item.settings.publicationId)?.id ?? "");
  const [busy, wait] = useState(false),
    [error, fail] = useState<ProjectIssue>(),
    [confirmed, confirm] = useState(false);
  const form=useRef<HTMLFormElement>(null);
  const [anchor,setAnchor]=useState<HTMLElement|null>(null);
  useEffect(()=>{
    if(!error||busy||!form.current)return;
    const target=Array.from(form.current.querySelectorAll<HTMLElement>("[data-field]"))
      .find(node=>node.dataset.field===error.field);
    if(!target){form.current.querySelector<HTMLElement>('[role="alert"]')?.focus();return;}
    for(let el=target.parentElement;el;el=el.parentElement)if(el instanceof HTMLDetailsElement)el.open=true;
    target.setAttribute("aria-invalid","true");
    target.setAttribute("aria-describedby","project-error");
    setAnchor(target.closest("label")??target.parentElement);
    target.focus({preventScroll:true});
    target.scrollIntoView({block:"center"});
    return ()=>{
      target.removeAttribute("aria-invalid");
      target.removeAttribute("aria-describedby");
    };
  },[error,busy]);
  function clearIssue(){fail(undefined);setAnchor(null);}
  const notice=error&&<span tabIndex={-1} role="alert" id="project-error" className="project-error">{error.message}</span>;
  const profiles = [...new Set(Object.values(data.defaults.models).map((p) => p.profile))];
  function field(
    key:
      | "name"
      | "service"
      | "query"
      | "repository"
      | "branch"
      | "reviewers"
      | "openStatus"
      | "doneStatus"
      | "reworkStatus",
    title: string,
    max = 128,
  ) {
    return (
      <label>
        {title}
        <input
          required
          maxLength={max}
          data-field={key}
          pattern={key === "service" ? "[a-z][a-z0-9\\-]{0,62}" : undefined}
          value={f[key]}
          onChange={(e) => set({ ...f, [key]: e.target.value })}
        />
      </label>
    );
  }
  async function submit(){
    clearIssue();
    if(!pub)return fail(projectIssue("passport-publicationId-required",""));
    if(!boards.some(b=>b.id===f.projectId))return fail(projectIssue("passport-projectId-required",""));
    if(!confirmed)return fail(projectIssue("passport-synthetic-required",""));
    const seen=new Set<string>();
    for(const [index,check] of f.checks.entries()){
      const pair=check.role+"."+check.stage;
      if(seen.has(pair))return fail({field:"stage."+index,message:"Проверка №"+(index+1)+" — для этой роли уже задана проверка на выбранном этапе."});
      if(!check.instruction.trim())return fail({field:"instruction."+index,message:"Проверка №"+(index+1)+" — заполните поле «Что проверить»."});
      seen.add(pair);
    }
    wait(true);
    try{
      saved(await P.save(c,item.id,item.version,pub,f,confirmed));
    }catch(e){
      fail(projectIssue(e instanceof ApiFailure?e.code:"",errorText(e)));
    }finally{wait(false);}
  }
  return (
    <form
      ref={form}
      noValidate
      className="projects"
      onChange={clearIssue}
      onSubmit={(e) => {
        e.preventDefault();
        if(!busy)void submit();
      }}
    >
      <header className="page-heading">
        <div>
          <span className="eyebrow">
            {c.team.name} · {item.version ? "Версия " + item.version : "Новый проект"}
          </span>
          <h1>Паспорт проекта</h1>
          <p>Изменения применяются к новым запускам. Действующие истории сохраняют свои настройки.</p>
        </div>
        <button type="button" disabled={busy} onClick={cancel}>
          Отмена
        </button>
      </header>
      <fieldset
        disabled={busy}
        onChange={(e) => {
          if ((e.target as HTMLInputElement).type !== "checkbox") confirm(false);
        }}
      >
        <section className="panel">
          <h2>Процесс и знания</h2>
          <div className="project-fields">
            {field("name", "Название проекта", 120)}
            {field("service", "Код сервиса в базе знаний", 63)}
            <label>
              Проект Kaneo
              <select required data-field="projectId" value={f.projectId} onChange={(e) => set({ ...f, projectId: e.target.value })}>
                <option value="">Выберите проект</option>
                {boards.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.name}
                  </option>
                ))}
              </select>
            </label>
            <label>
              Опубликованный процесс
              <select required data-field="publicationId" value={pub} onChange={(e) => choose(e.target.value)}>
                <option value="">Выберите схему</option>
                {pubs.map((p) => (
                  <option key={p.id} value={p.id}>
                    {label(p)}
                  </option>
                ))}
              </select>
            </label>
            <label>Продукт и границы проекта<textarea required rows={4} maxLength={1200} data-field="purpose" value={f.purpose} onChange={e=>set({...f,purpose:e.target.value})}/></label>
            <label>Технологии и ограничения<textarea required rows={3} maxLength={600} data-field="technology" value={f.technology} onChange={e=>set({...f,technology:e.target.value})}/></label>
            {field("query", "Запрос к базе знаний", 500)}
          </div>
          <p className="muted">
            Укажите код сервиса из активных документов. При запуске агенты закрепят найденный контекст.
          </p>
        </section>
        <section className="panel">
          <h2>Репозиторий и проверка кода</h2>
          <div className="project-fields">
            {field("repository", "GitHub · владелец/репозиторий", 201)}
            {field("branch", "Базовая ветка", 81)}
            {field("reviewers", "Ревьюеры GitHub через запятую", 410)}
          </div>
          <p className="muted">
            Для нового сервиса нужен отдельный закрытый репозиторий с начальным коммитом без кода и CI. Сервер
            проверит доступ и закрепит коммит. Исключение для открытого репозитория действует только для CALC.
          </p>
        </section>
        <section className="panel">
          <h2>Общая память проекта</h2>
          <p>Параметры для новых запусков. По умолчанию используются настройки BPMN. Для уже начатой истории откройте её паспорт.</p>
          <StorySettings project settings={f.memory} onChange={memory=>{confirm(false);set({...f,memory});}}/>
        </section>
        <section className="panel">
          <h2>Навыки команды · Skills</h2>
          <p>Основной навык выбирается по заданию BPMN. Дополнительные навыки получает указанная роль, когда выполняет задание. Технологии проекта не меняют допуск стенда.</p>
          <label><input data-field="extras" type="checkbox" checked={f.extras.includes("frontend")} onChange={e=>{
            confirm(false);
            set({...f,extras:e.target.checked?[...f.extras,"frontend"]:f.extras.filter(k=>k!=="frontend")});
          }}/> Фронтенд-разработчик · специализация разработчика</label>
          <details><summary>Паспорт фронтенд-разработчика</summary>
            <p>{data.defaults.practice?.roles.frontend?.mission}</p>
            <p>Использует модель и согласующего разработчика. HTML, CSS и JavaScript поставляются со Spring Boot. Для UI обязательны браузерные сценарии Chromium на ширине 360 и 1280 пикселей.</p>
          </details>
          {Object.entries(data.skills).filter(([key,s])=>s.optional&&key!=="frontend").map(([id,s])=><label key={id}>
            <input type="checkbox" checked={f.extras.includes(id)} onChange={e=>set({...f,extras:e.target.checked?[...f.extras,id]:f.extras.filter(k=>k!==id)})}/>
            <b>{roleNames[s.role]??"Команда"}</b> · {s.instruction} <small>{id} · v{s.version}</small></label>)}
          <h3>Проверки этого проекта</h3>
          <p>Одна проверка на пару «роль и этап». Она применяется только при вызове этой роли на выбранном этапе. Состав команды задаёт BPMN.</p>
          {f.checks.map((check,i)=>{
            const change=(patch:Partial<typeof check>)=>set({...f,checks:f.checks.map((x,j)=>i===j?{...x,...patch}:x)});
            return <fieldset key={i}>
              <div className="project-fields">
                <label>Роль<select data-field={"role."+i} value={check.role} onChange={e=>change({role:e.target.value})}>
                  {Object.keys(f.profiles).map(k=><option key={k} value={k}>{roleNames[k]??k}</option>)}
                </select></label>
                <label>Этап<select data-field={"stage."+i} value={check.stage} onChange={e=>change({stage:e.target.value})}>
                  {Object.entries(artifactNames).map(([k,name])=><option key={k} value={k}>{name}</option>)}
                </select></label>
              </div>
              <label>Что проверить<textarea required rows={2} maxLength={500} placeholder="Например, после деления на ноль следующее вычисление доступно без перезагрузки."
                data-field={"instruction."+i} value={check.instruction} onChange={e=>change({instruction:e.target.value})}/></label>
              <button type="button" onClick={()=>{confirm(false);set({...f,checks:f.checks.filter((_,j)=>i!==j)})}}>Удалить проверку</button>
            </fieldset>;
          })}
          <button type="button" disabled={f.checks.length>=16} onClick={()=>{confirm(false);set({...f,checks:[...f.checks,{role:"qa",stage:"requirements",instruction:""}]})}}>Добавить проверку</button>
          <details><summary>Основные навыки по операциям</summary>
            {Object.entries(data.skills).filter(([,s])=>!s.optional).map(([id,s])=><p key={id}><b>{id} · v{s.version}</b> {s.instruction}</p>)}
          </details>
        </section>
        <section className="panel">
          <h2>Команда и цифровые двойники</h2>
          <p>
            Выберите профиль из допущенных на стенде. Лимит ответа — {data.maxOutputTokens} токенов.
            Специализация дополняет базовую инструкцию роли.
          </p>
          {Object.keys(f.profiles)
            .sort()
            .map((key) => (
              <details key={key}>
                <summary>
                  {roleNames[key] ?? key} · {f.profiles[key]} {f.focus[key] ? "· настроено" : ""}
                </summary>
                <p>{data.defaults.practice?.roles[key]?.mission}</p>
                <div className="project-fields">
                  <label>
                    Профиль модели
                    <select
                      data-field={"profiles."+key} value={f.profiles[key]}
                      onChange={(e) => set({ ...f, profiles: { ...f.profiles, [key]: e.target.value } })}
                    >
                      {profiles.map((p) => (
                        <option key={p}>{p}</option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Специализация
                    <textarea
                      maxLength={600}
                      rows={3}
                      data-field={"focus."+key} value={f.focus[key] ?? ""}
                      onChange={(e) => set({ ...f, focus: { ...f.focus, [key]: e.target.value } })}
                    />
                  </label>
                </div>
              </details>
            ))}
          <details>
            <summary>Колонки и исполнители Kaneo</summary>
            <div className="project-fields">
              {field("openStatus", "Открыто · slug")}
              {field("reworkStatus", "Доработка · slug")}
              {field("doneStatus", "Готово · slug")}
              {Object.entries(f.assignees).map(([key, value]) => (
                <label key={key}>
                  {roleNames[key] ?? key} · ID пользователя
                  <input
                    data-field={"assignees."+key} value={value}
                    onChange={(e) => set({ ...f, assignees: { ...f.assignees, [key]: e.target.value } })}
                  />
                </label>
              ))}
            </div>
          </details>
        </section>
        <label className="project-confirm">
          <input required data-field="synthetic" type="checkbox" checked={confirmed} onChange={(e) => confirm(e.target.checked)} />
          Подтверждаю, что проект учебный, содержит только синтетические данные и разрешён для обработки через
          Codex.
        </label>
        {anchor&&notice?createPortal(notice,anchor):notice}
        <div className="actions">
          <button
            type="submit"
            className="primary"
            disabled={busy}
          >
            {busy ? "Проверяем подключения…" : "Проверить и сохранить"}
          </button>
          <button type="button" onClick={cancel}>
            Отмена
          </button>
        </div>
      </fieldset>
    </form>
  );
}
