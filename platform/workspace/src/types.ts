/** Контракты представлений; итоговые полномочия всегда проверяются на сервере. */
export type Status = "READY" | "RUNNING" | "WAITING_HUMAN" | "BLOCKED" | "COMPLETE";
export type Stage = "DESIGN" | "IMPLEMENT" | "RELEASE";
export type Action = "APPROVE" | "REWORK" | "QA_PASS" | "QA_FAIL";
export interface Role { role: string; contractSha256: string; profile: string }
export interface Step { id: string; role: string; stage: Stage; inputs: string[] }
export interface Identity { id: string; scope: string; permissions: string[]; roles: Role[]; steps: Step[]; workerEnabled: boolean; processMode?:"BPMN"|"LEGACY" }
export interface RunRow { id: string; storyId: string; service: string; version: number; status: Status; step: number; attempts: number; updatedAt: string }
export interface Page { rows: RunRow[]; counts: Partial<Record<Status, number>>; hasNext: boolean; offset: number }
export interface Decision { stage: Stage; decision: Action|"EDIT"|"REVIEWED"; actor: string; snapshotSha256: string; receiptId?: string; evidenceRef?: string; externalRef?: string; feedback?: string; architectureReviewRequired?: boolean }
export interface Summary { approvalPhase?:"NONE"|"STORY"|"REVIEW"|"ARTIFACT"|"GATE"; graphVersion?:number; reuseSteps?:string[]; id: string; storyId: string; version: number; status: Status; step: number; stage: Stage; attempts: number; snapshotSha256: string; workflowSha256: string; contextPackageId?: string | null; architectureReviewRequired: boolean; failure?: string | null; decisions: Decision[] }
export interface ValidationCheck {ruleId:string;validator:string;status:"PASS"|"FAIL"|"ERROR"|"NOT_RUN"|"NOT_APPLICABLE"|"WARN";location:string;message:string}
export interface ArtifactValidation {receiptId:string|null;snapshotSha256:string;policySha256:string;bundleSha256:string|null;status:"PASS"|"FAIL"|"ERROR";checks:ValidationCheck[]}
export interface Draft { editedBy?:string|null; editedFromAttempt?:number|null; reusedFromAttempt?:number|null; stepId: string; role: string; stage: Stage; attempt: number; content: string; sha256: string; modelRevision: string; modelSha256: string; contractSha256: string; validation?:ArtifactValidation|null }
export interface Note { id: string; stepId: string; attempt: number; sha256: string; line: number | null; author: string; body: string; createdAt: string }
export interface Source { documentId: string; revision: string; sha256: string; source: string; sourceRevision: string; title?: string; approvalRef?: string; chunkIndex?: number; content?: string }
export interface Details { workflowCurrent?:boolean; steps?:Step[]; summary: Summary; story: string; service: string; creator: string; externalApprovalRequired: boolean; drafts: Draft[]; history: Draft[]; notes: Note[]; sources: Source[]; decisions: Decision[] }
export interface Receipt { receiptId: string; runId: string; snapshotSha256: string; profile: string; bundleSha256: string; inputSha256: string; status: "RUNNING"|"PASS"|"FAIL"|"ERROR"; result: null | {status: string; exitCode?: number | null; reason?: string | null; imageId?: string; durationMs?: number; outputBytes?: number; outputSha256?: string} }
export interface ConsultMeta { contextPackageId: string; sources: Source[]; modelRevision: string; modelSha256: string; contractSha256: string }
