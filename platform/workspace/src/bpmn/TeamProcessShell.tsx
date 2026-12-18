import { useState } from "react";
import ProcessWorkspace from "./ProcessWorkspace";
import RoleWorkspace from "./RoleWorkspace";
import { KnowledgeWorkspace } from "../KnowledgeWorkspace";
type Section = "integrations" | "projects" | "runtime" | "processes" | "approvals" | "roles" | "knowledge";
const menu: Record<Section, string> = {
  runtime: "Задачи и исполнение",
  projects: "Проекты",
  processes: "Управление инженерным процессом",
  approvals: "Настройки согласований",
  roles: "Цифровые двойники",
  knowledge: "База знаний",
  integrations: "Подключения и интеграции",
};
/** Shared Team Workspace surface for the BPMN cutover profile and the isolated integration pilot. */
export default function TeamProcessShell({
  token,
  identity,
  onLogout,
  initial = "runtime",
}: {
  token: string;
  identity: { id: string; scope: string; permissions: string[] };
  onLogout: () => void;
  initial?: Section;
}) {
  const [section, setSection] = useState<Section>(initial);
  function navigate(next: Section) {
    if (next === section) return;
    if (
      (section === "processes" || section==="approvals" || section === "knowledge") &&
      !window.confirm("Перейти в другой раздел? Сохраните изменения перед переходом.")
    )
      return;
    setSection(next);
  }
  return (
    <div className="shell">
      <aside className="sidebar">
        <div className="brand">
          <div className="brand-mark">SDD</div>
          <div>
            <strong>Team Workspace</strong>
            <small>Процессы команды</small>
          </div>
        </div>
        <div className="sidebar-label">РАБОЧЕЕ ПРОСТРАНСТВО</div>
        <nav>
          {(Object.keys(menu) as Section[])
            .filter((key) =>
              key === "projects" || key === "integrations"
                ? identity.permissions.includes("projects:manage")
                : key === "roles"
                  ? identity.permissions.includes("roles:read")
                  : key === "knowledge"
                    ? identity.permissions.includes("knowledge:read")
                    : true,
            )
            .map((key) => (
              <button key={key} className={[(section===key?"nav-active":""),key==="processes"?"engineering-link":""].join(" ")} aria-current={section===key?"page":undefined} onClick={() => navigate(key)}>
                <span className="nav-icon">
                  {key === "integrations" ? "⇄" : key === "projects"
                    ? "▣"
                    : key === "runtime"
                      ? "▤"
                      : key === "processes"
                        ? "↗"
                        : key === "roles"
                          ? "◇"
                          : key === "knowledge"
                            ? "▥"
                            : "✓"}
                </span>
                {menu[key]}
              </button>
            ))}
        </nav>
        <div className="sidebar-footer">
          <p>Управление через BPMN</p>
          <small>
            Истории и предметные задачи — Kaneo.
            <br />
            Старый процесс не используется для новых запусков.
          </small>
        </div>
      </aside>
      <div className="workspace">
        <header className="topbar">
          <span>{menu[section]}</span>
          <div className="identity">
            <span className="scope">{identity.scope}</span>
            <strong>{identity.id}</strong>
            <button
              onClick={() => {
                if (
                  (section !== "processes" && section!=="approvals" && section !== "knowledge") ||
                  window.confirm("Сохраните изменения перед выходом. Выйти?")
                )
                  onLogout();
              }}
            >
              Выйти
            </button>
          </div>
        </header>
        <main>
          {section === "roles" ? (
            <RoleWorkspace token={token} editable={["projects:manage","process:edit"].every(k=>identity.permissions.includes(k))} />
          ) : section === "knowledge" ? (
            <KnowledgeWorkspace token={token} me={identity} />
          ) : (
            <ProcessWorkspace key={section} token={token} initialMode={section} canManageSkills={["roles:read","projects:manage","process:edit"].every(k=>identity.permissions.includes(k))} />
          )}
        </main>
      </div>
    </div>
  );
}
