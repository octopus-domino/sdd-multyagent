import type * as P from "./project-api";
import { roleNames } from "../view-model";
export function ProjectSummary({ settings: s }: { settings: P.Settings }) {
  return (
    <div className="project-summary">
      <p>
        {s.name} · {s.service} · {s.query}
      </p>
      <p>
        Kaneo · {s.kaneo.projectId} · {s.kaneo.openStatus} / {s.kaneo.reworkStatus} / {s.kaneo.doneStatus}
      </p>
      <p>
        GitHub · {s.github.repository} · {s.github.baseBranch} · {s.github.baseSha} · {s.github.acceptance} ·{" "}
        {s.github.reviewers.join(", ")}
      </p>
      <p>BPMN · {s.publicationId}</p>
      <details>
        <summary>Исполнители Kaneo</summary>
        {Object.entries(s.kaneo.assignees).map(([k, id]) => (
          <p key={k}>
            {roleNames[k] ?? k} · {id}
          </p>
        ))}
      </details>
      {Object.entries(s.models).map(([key, m]) => (
        <p key={key}>
          <b>{roleNames[key] ?? key}</b> · {m.profile} · {m.revision} {s.focus[key] && " · " + s.focus[key]}
        </p>
      ))}
    </div>
  );
}
