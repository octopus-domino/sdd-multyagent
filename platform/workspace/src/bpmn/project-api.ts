import { formOf } from "./project-form";
export { formOf };
import { api } from "../api";
import type { AuthoringConnection } from "./authoring-api";

type Pin = { profile: string; revision: string; sha256: string };
export type Skill={version:string;role:string;instruction:string;optional:boolean};
export type Contract={version:string;sha256:string;mission?:string;outputs?:string[]};
export type Practice={purpose:string;technology:string;extras:string[];skills:Record<string,Skill>;roles:Record<string,{mission:string;version:string;outputs:string[]}>};
export type Settings = {
  practice?:Practice|null;
  memory?:Record<string,string>|null;
  name: string;
  service: string;
  query: string;
  publicationId: string | null;
  kaneo: {
    teamId: string;
    projectId: string;
    openStatus: string;
    reworkStatus: string;
    doneStatus: string;
    assignees: Record<string, string>;
  };
  github: {
    repository: string;
    baseBranch: string;
    baseSha: string;
    reviewers: string[];
    acceptance: string;
  };
  models: Record<string, Pin>;
  focus: Record<string, string>;
};
export type Revision = { id: string; version: number; author: string; createdAt: string; settings: Settings };
export type Receipt = {
  sha256: string;
  snapshot: {
    projectId: string | null;
    version: number;
    platformCommit: string;
    settings: Settings;
    maxOutputTokens: number;
    compiledSha256: string;
    contracts?:Record<string,Contract>|null;
  };
};
export type Catalog = { skills:Record<string,Skill>; defaults: Settings; profile: string; projects: Revision[]; maxOutputTokens: number };
const url = (c: AuthoringConnection) =>
  "/v1/bpmn/teams/" + encodeURIComponent(c.team.id) + "/runtime/passports";
export const catalog = (c: AuthoringConnection) => api<Catalog>(c.token, url(c));
export const revisions = (c: AuthoringConnection, id: string) =>
  api<Revision[]>(c.token, url(c) + "/" + encodeURIComponent(id));
export function save(
  c: AuthoringConnection,
  id: string,
  expectedVersion: number,
  publicationId: string,
  settings: ReturnType<typeof formOf>,
  synthetic: boolean,
) {
  return api<Revision>(c.token, url(c), { id, expectedVersion, publicationId, settings, synthetic });
}
