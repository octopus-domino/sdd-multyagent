import type { Settings } from "./project-api";
export function formOf(s: Settings) {
  const { projectId, openStatus, reworkStatus, doneStatus, assignees } = s.kaneo;
  return {
    name: s.name,
    service: s.service,
    query: s.query,
    projectId,
    openStatus,
    reworkStatus,
    doneStatus,
    assignees: { ...assignees },
    repository: s.github.repository,
    branch: s.github.baseBranch,
    reviewers: s.github.reviewers.join(", "),
    focus: { ...s.focus },
    profiles: Object.fromEntries(Object.entries(s.models).map(([k, p]) => [k, p.profile])),
  };
}
