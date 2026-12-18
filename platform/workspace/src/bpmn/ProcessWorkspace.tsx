import {EngineeringCenter} from "./EngineeringCenter";
import { ReadOnlyLibrary } from "./TemplateLibrary";
import Integrations from "./Integrations";
import ProjectWorkspace from "./ProjectWorkspace";
import { useEffect, useState } from "react";
import { ApiFailure, errorText } from "../api";
import ProcessDesigner from "./ProcessDesigner";
import RuntimePanel from "./RuntimePanel";
import ApprovalProjection, { type EditTarget } from "./ApprovalProjection";
import { listTeams, type Team } from "./authoring-api";

export default function ProcessWorkspace({
  token,
  initialMode = "processes",
  canManageSkills=false,
}: {
  token: string;
  canManageSkills?:boolean;
  initialMode?: "integrations" | "projects" | "processes" | "approvals" | "runtime";
}) {
  const [mode, setMode] = useState(initialMode),
    [target, setTarget] = useState<EditTarget | null>(null);
  const [teams, setTeams] = useState<Team[]>([]),
    [chosen, setChosen] = useState<Team | null>(null),
    [error, setError] = useState(""),
    [loading, setLoading] = useState(true),
    [reload, setReload] = useState(0);
  useEffect(() => {
    let alive = true;
    setLoading(true);
    setError("");
    void listTeams(token)
      .then((rows) => {
        if (alive) {
          setTeams(rows);
          if (rows.length === 1) setChosen(rows[0]);
        }
      })
      .catch((e) => {
        if (alive)
          setError(
            e instanceof ApiFailure && e.status === 404
              ? "Серверный каталог процессов ещё не развёрнут. Откройте отдельный учебный редактор для просмотра схем."
              : errorText(e),
          );
      })
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [token, reload]);
  if (chosen && mode === "integrations")
    return <Integrations connection={{token,team:chosen}} onClose={()=>setChosen(null)} />;
  if (chosen && mode === "projects")
    return <ProjectWorkspace connection={{ token, team: chosen }} onClose={() => setChosen(null)} />;
  if (chosen && mode === "approvals")
    return (
      <ApprovalProjection
        connection={{ token, team: chosen }}
        onEdit={(value) => {
          setTarget(value);
          setMode("processes");
        }}
        onProcesses={() => {
          setTarget(null);
          setMode("processes");
        }}
      />
    );
  if (chosen && mode === "runtime")
    return <RuntimePanel connection={{ token, team: chosen }} onClose={() => setChosen(null)} />;
  if (chosen && !chosen.editable)
    return <EngineeringCenter key={chosen.id} c={{token,team:chosen}} onChangeTeam={()=>setChosen(null)}>
      <ReadOnlyLibrary connection={{token,team:chosen}} onClose={()=>setChosen(null)} />
    </EngineeringCenter>;
  if (chosen)
    return (
      <ProcessDesigner
        key={chosen.id + ":" + (target?.draftId ?? "library") + ":" + (target?.activityId ?? "")}
        preview={false}
        canManageSkills={canManageSkills}
        server={{ token, team: chosen }}
        initialTarget={target ?? undefined}
        onApprovals={() => {
          setTarget(null);
          setMode("approvals");
        }}
        onChangeTeam={() => {
          setChosen(null);
          setTarget(null);
        }}
      />
    );
  return (
    <section>
      <header className="page-heading">
        <div>
          <span className="eyebrow">Инженерные процессы</span>
          <h1>Выберите команду</h1>
          <p>Команды получены из именованных областей Kaneo. Роли и исполнители настраиваются отдельно.</p>
        </div>
        <button disabled={loading} onClick={() => setReload((x) => x + 1)}>
          Обновить
        </button>
      </header>
      {loading ? (
        <p>Получаем области Kaneo…</p>
      ) : error ? (
        <p role="alert" className="notice error">
          {error}
        </p>
      ) : teams.length === 0 ? (
        <p className="notice">Нет доступных областей Kaneo. Проверьте назначение доступа.</p>
      ) : (
        <div className="template-grid">
          {teams.map((t) => (
            <article className="template-card" key={t.id}>
              <h2>{t.name}</h2>
              <p>{t.editable ? "Настройка процесса команды" : "Просмотр процессов"}</p>
              <button className="primary" onClick={() => setChosen(t)}>
                {mode === "integrations" ? "Открыть подключения →" : mode === "projects"
                  ? "Открыть проекты →"
                  : mode === "runtime" ? "Открыть задания →" : "Открыть процессы →"}
              </button>
            </article>
          ))}
        </div>
      )}
    </section>
  );
}
