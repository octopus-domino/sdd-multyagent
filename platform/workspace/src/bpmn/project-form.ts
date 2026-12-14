import type { Settings } from "./project-api";
export function formOf(s: Settings) {
  const { projectId, openStatus, reworkStatus, doneStatus, assignees } = s.kaneo;
  return {
    name: s.name,
    memory:{...s.memory} as Record<string,unknown>,
    purpose:s.practice?.purpose??s.name,
    technology:s.practice?.technology??"Java 21, Maven, Spring Boot, REST, OpenAPI 3.0.3, JUnit 5",
    extras:(s.practice?.extras??[]).filter(id=>!id.startsWith("project-")),
    checks:Object.entries(s.practice?.skills??{}).filter(([id])=>id.startsWith("project-"))
      .map(([id,skill])=>({role:skill.role,stage:id.slice(("project-"+skill.role+"-").length),instruction:skill.instruction})),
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
