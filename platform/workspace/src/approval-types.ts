/** Контракты индивидуальных согласований. Все решения проверяются сервером. */
export interface ApprovalRule {owner:string;reviewers:string[];architectureReviewer:boolean;externalReviewer:boolean;securityReviewer:boolean;mode:"PARALLEL"|"SEQUENTIAL";dueHours:number;reminderMinutes:number;escalationHours:number;escalationRole:string;delegation:boolean}
export interface ApprovalConfig {rules:Record<string,ApprovalRule>;assignees:Record<string,string>}
export interface PolicySummary {id:string;version:number;sha256:string;author:string;createdAt:string}
export interface PublishedPolicy extends PolicySummary {config:ApprovalConfig}
export interface ConfigView {active:PublishedPolicy|null;versions:PolicySummary[];defaults:Record<string,ApprovalRule>;roles:string[];directory:Record<string,string[]>}
export interface PolicyDefinition {policy:PublishedPolicy;dmn:string;parallelBpmn:string;sequentialBpmn:string}
export interface Route extends Omit<ApprovalRule,"architectureReviewer"|"externalReviewer"|"securityReviewer"> {type:string;externalEvidence:boolean}
export interface Revision {unit:{key:string;type:string;stepId:string;attempt:number;contentSha256:string;routeSha256:string;dependencies:string[]};revisionSha256:string}
export interface Slot {role:string;original:string;assignee:string;taskId:string|null;status:string;dueAt:string|null;reminded:boolean;escalated:boolean}
export interface Round {id:string;policyId:string;revision:Revision;route:Route;processId:string;status:string;slots:Slot[];createdAt:string;externalRef:string|null}
export interface Event {id:string;runId:string;roundId:string|null;kind:string;actor:string;recipient:string|null;details:Record<string,unknown>;createdAt:string}
export interface RunApprovalView {approvalPhase?:string;workflowCurrent?:boolean;runVersion:number;runStatus:string;stored:{version:number;syncedRunVersion:number;state:{policyId:string;rounds:Round[];activeKeys:Record<string,string>;securityImpact:boolean}}|null;synchronized:boolean;pinnedPolicy:PublishedPolicy|null;activePolicyId:string|null;directory:Record<string,string[]>;events:Event[]}
export interface InboxView {rows:{runId:string;round:Round;slot:Slot}[];hasNext:boolean;notifications:Event[]}
