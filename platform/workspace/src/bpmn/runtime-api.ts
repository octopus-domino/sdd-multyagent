import {api} from "../api";
import type {AuthoringConnection} from "./authoring-api";
export type Identity={id:string;scope:string;permissions:string[]};
export type Admission={ready:boolean;issues:{draftId?:string;activity:string;message:string}[];requiredInputs:string[];versions:Record<string,number>};
export type Publication={id:string;draftId:string;draftVersion:number;sourceSha256:string;definitionId:string;compiledSha256:string;profile:string;author:string;createdAt:string;sourceMembers:{draftId:string;version:number;sha256:string;key:string}[]};
export type Instance={id:string;storyTitle?:string|null;publicationId:string;engineId:string;storyId:string;creator:string;state:"ACTIVE"|"ENDED"|"CANCELLED";updatedAt:string};
export type Work={taskId:string;activityId:string;operation:string;kind:string;assignee:string;state:string;inputs:Record<string,unknown>;inputSha256:string;result:Record<string,unknown>;actor:string|null;attempts?:number;failureCode?:string|null};
export type ArtifactRevisionView={revision:{id:string;type:string;version:number;sha256:string;author:string;sourceTaskId:string;createdAt:string};status:string;controls:{kind:string;actor:string;sequence:number;evidence:Record<string,unknown>;dependencies:Record<string,{revisionId:string;sha256:string}>}[]};
export type RouteStep={instruction?:string;id:string;name:string;kind:string;role:string;operation:string;artifactType:string;assignee:string;externalApproval?:boolean;collectivePolicy?:string};
export type Route={handoffTargets?:Record<string,Record<string,string>>;steps:RouteStep[];edges:{from:string;to:string;condition:string}[]};
export type Migration={id:string;sourcePublicationId:string;targetPublicationId:string;oldTaskId:string;newTaskId:string;legacyReviewTaskId:string;validationTaskId:string;artifactSha256:string;actor:string;reason:string;createdAt:string};
export type MigrationPreview={sourcePublicationId:string;targetPublicationId:string;oldActivityId:string;targetActivityId:string;oldTaskId:string;reviewTaskId:string;validationTaskId:string;artifactSha256:string;kaneoTaskId:string;completedCount:number;nextRole:string;initiator:string;token:string};
export type DispatchPacket={batch:number;systemBytes:number;userBytes:number;saved:number;focus:number;unlinked:number;toolLimit:number;planned?:number;outstanding?:number;excluded?:number;replyDelivery?:boolean;fields:Record<string,number>};
export type Usage={packet?:DispatchPacket|null;dispatchReason?:string|null;previousFailure?:string|null;taskKey?:string|null;startedAt?:string|null;trace?:{calls:number;bytes:number;batches:number;reads:number;repeats:number;omittedBytes:number;writes:number;earlierPages:number;earlierBytes?:number;unknownPageSizes?:number;pageKinds?:Record<string,number>}|null;epoch?:string|null;strategy?:string|null;requestBytes?:number;mcpCalls?:number;mcpBytes?:number;unconfirmed?:number;role:string;stage:string;operation:string;model:string|null;input:number|null;output:number|null;cached:number|null;calls:number};
export type Knowledge={documentId:string;revision:string;approvalRef:string;sha256:string};
export type Reply={decisions?:{target:string;topic:string;answer:string}[];type:string;taskId:string;role:string;actor:string;artifactSha256:string;answer:string};
export type LiveCall={role:string;stage:string;operation:string;taskKey:string;seconds:number;requestBytes:number;limit:number;available:string[];
 memory?:{mode:string;connected:boolean;objects:number;calls:number;reads:number;bytes:number;reused:number;reusedBytes:number;omitted:number;writes:number;delivered:string[]}|null};
export type Passport={live?:LiveCall[];pausedTaskKeys?:Record<string,string>;replies?:Reply[];currentCommit:string;contracts:Record<string,import("./project-api").Contract>;contextId:string|null;policy:Record<string,string>;
 activation:{actor:string;createdAt:string;contextId:string;checkpoint:string}|null;checkpoint:string;availability:string;collective:boolean;usage:Usage[]};
export type ValidationReport={receiptId:string;artifactSha256:string;status:string;checks:{ruleId:string;status:string;location:string;message:string}[]};
export type Detail={clock?:{elapsedMs:number;humanOnlyMs:number;automaticMs:number;decisions:number}|null;draftVersions?:Record<string,number>;technicalRepairs?:string[];recovery?:Record<string,Recovery>;practiceVersion?:number;latestPracticeVersion?:number;validationRetries?:Record<string,ValidationReport[]>;passport?:Passport|null;agentStatus?:Record<string,{status:string;maxAttempts:number;canRetry:boolean;counts?:import("./retry-guidance").RetryCounts;formatHint?:string;canRestore?:boolean;canRebuild?:boolean;filled?:number;total?:number;pages?:number;savedChars?:number;parked?:boolean;progress?:{rework?:import("./rework-control").TransferAudit;elapsed:number;hard:number;idle:number}}>;project?:import("./project-api").Receipt|null;instance:Instance;publication:Publication;work:Work[];automaticDispatch:boolean;artifacts:ArtifactRevisionView[];route?:Route;migrations?:Migration[]};
export type Project={id:string;name:string};
export type StoryPage={rows:{id:string;title:string;status:string}[];page:number;totalPages:number};
const base=(c:AuthoringConnection)=>"/v1/bpmn/teams/"+encodeURIComponent(c.team.id)+"/runtime";
export const me=(token:string)=>api<Identity>(token,"/v1/bpmn/me");
export const checkAdmission=(c:AuthoringConnection,id:string)=>api<Admission>(c.token,base(c)+"/drafts/"+encodeURIComponent(id)+"/check");
export const publish=(c:AuthoringConnection,draft:string,id:string,expectedVersion:number,expectedVersions:Record<string,number>)=>api<Publication>(c.token,base(c)+"/drafts/"+encodeURIComponent(draft)+"/publish",{id,expectedVersion,expectedVersions});
export const publications=(c:AuthoringConnection)=>api<Publication[]>(c.token,base(c)+"/publications");
export const instances=(c:AuthoringConnection)=>api<Instance[]>(c.token,base(c)+"/instances");
export const projects=(c:AuthoringConnection)=>api<Project[]>(c.token,base(c)+"/projects");
export const stories=(c:AuthoringConnection,project:string,page:number)=>api<StoryPage>(c.token,base(c)+"/projects/"+encodeURIComponent(project)+"/stories?page="+page);
export const start=(c:AuthoringConnection,id:string,publicationId:string,storyId:string,passport?:{id:string;version:number})=>api<Detail>(c.token,base(c)+"/instances",{id,publicationId,storyId,...(passport?{projectId:passport.id,version:passport.version}:{})});
// Read-only monitoring consumes receipts and hashes, never expand revision references.
export const monitoringSnapshot=(c:AuthoringConnection,id:string,signal?:AbortSignal)=>
 api<Detail>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/snapshot",undefined,signal);
// Keep only the current authenticated view in memory. Navigation or sign-out releases the cache.
const materials=new WeakMap<AuthoringConnection,{path:string;values:Map<string,string>}>();
export async function detail(c:AuthoringConnection,id:string):Promise<Detail>{
 const path=base(c)+"/instances/"+encodeURIComponent(id);
 const view=await api<Detail>(c.token,path+"/snapshot");
 const cached=materials.get(c);
 const values=cached?.path===path?cached.values:new Map<string,string>();
 const refs=new Map(view.artifacts.map(({revision:r})=>[r.id,r.sha256]));
 const pending=new Map<string,(()=>void)[]>();
 for(const work of view.work)for(const fields of [work.inputs,work.result]){
  for(const [key,value] of Object.entries(fields)){
   if(!value||typeof value!=="object"||!("revisionRef" in value)||!("sha256" in value))continue;
   const ref=String(value.revisionRef),sha=String(value.sha256);
   if(refs.get(ref)!==sha||!/^([a-f0-9-]{36})$/.test(ref)||!/^[a-f0-9]{64}$/.test(sha))throw new Error("Некорректная ссылка на редакцию");
   if(!pending.has(ref))pending.set(ref,[]);
   pending.get(ref)!.push(()=>{fields[key]=values.get(sha)!;});
  }
 }
 const ids=[...pending.keys()];
 for(let i=0;i<ids.length;i+=4)await Promise.all(ids.slice(i,i+4).map(async ref=>{
  const sha=refs.get(ref)!;
  if(!values.has(sha)){
   const result=await api<{content:string}>(c.token,path+"/revisions/"+ref+"/"+sha);
   values.set(sha,result.content);
  }
  pending.get(ref)!.forEach(fill=>fill());
 }));
 materials.set(c,{path,values});
 return view;
}
const workPath=(c:AuthoringConnection,id:string,task:string)=>base(c)+"/instances/"+encodeURIComponent(id)+"/work/"+encodeURIComponent(task);
export const dispatch=(c:AuthoringConnection,id:string,task:string,inputSha256:string)=>api<Detail>(c.token,workPath(c,id,task)+"/dispatch",{inputSha256});
export const replan=(c:AuthoringConnection,id:string,task:string,inputSha256:string)=>api<Detail>(c.token,workPath(c,id,task)+"/replan",{inputSha256});
export const complete=(c:AuthoringConnection,id:string,task:string,inputSha256:string,artifact:string,decision="",feedback="")=>api<Detail>(c.token,workPath(c,id,task)+"/complete",{inputSha256,artifact,decision,feedback});
export const recover=(c:AuthoringConnection,id:string,task:string)=>api<Detail>(c.token,workPath(c,id,task)+"/recover",{});
export const cancel=(c:AuthoringConnection,id:string)=>api<Detail>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/cancel",{});

export const recoverService=(c:AuthoringConnection,id:string,w:Work,action:Exclude<RecoveryAction,"READ">)=>
 api<Detail>(c.token,workPath(c,id,w.taskId)+"/recover-service",{inputSha256:w.inputSha256,attempt:w.attempts,action,confirm:true});
export const reconcile=(c:AuthoringConnection,id:string,task:string,inputSha256:string,publishDocument=false)=>api<Detail>(c.token,workPath(c,id,task)+"/reconcile",{inputSha256,publishDocument});

export const retryValidation=(c:AuthoringConnection,id:string,task:string,inputSha256:string,receiptId:string)=>
 api<Detail>(c.token,workPath(c,id,task)+"/retry-validation",{inputSha256,receiptId});
export const restoreAgent=(c:AuthoringConnection,id:string,w:Work)=>
 api<Detail>(c.token,workPath(c,id,w.taskId)+"/restore-agent",{inputSha256:w.inputSha256,attempt:w.attempts,confirm:true});
export const rebuildAgent=(c:AuthoringConnection,id:string,task:string,inputSha256:string)=>api<Detail>(c.token,workPath(c,id,task)+"/rebuild-agent",{inputSha256,confirm:true});
export const retryAgent=(c:AuthoringConnection,id:string,task:string,inputSha256:string,reason:string)=>api<Detail>(c.token,workPath(c,id,task)+"/retry-agent",{inputSha256,reason,confirm:true});

export type OpenSpecPreview={markdown:string;sha256:string;state:"PREVIEW_ONLY";changeId:string};
export const openSpecPreview=(c:AuthoringConnection,id:string,task:string)=>api<OpenSpecPreview>(c.token,workPath(c,id,task)+"/openspec");

export const prepareMigration=(c:AuthoringConnection,id:string)=>api<MigrationPreview>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/migration/prepare",{});
export const executeMigration=(c:AuthoringConnection,id:string,preview:MigrationPreview,reason:string)=>api<Detail>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/migration/execute",{targetPublicationId:preview.targetPublicationId,previewToken:preview.token,reason,confirm:true});

export type Consultation={id:string;role:string;question:string;state:"CLAIMED"|"COMPLETE"|"UNKNOWN";answer:string;artifactSha256:string;evidence:Record<string,unknown>;createdAt:string};
export const consultations=(c:AuthoringConnection,id:string,task:string,inputSha256:string)=>api<Consultation[]>(c.token,workPath(c,id,task)+"/consultations?inputSha256="+encodeURIComponent(inputSha256));
export const consult=(c:AuthoringConnection,id:string,task:string,inputSha256:string,requestId:string,question:string,targetRole?:string,teamDiscussion=false)=>api<Consultation>(c.token,workPath(c,id,task)+"/consultations",{id:requestId,inputSha256,question,targetRole,teamDiscussion});

export const applyDiscussion=(c:AuthoringConnection,id:string,task:string,inputSha256:string,ownerAnswerId:string)=>api<Detail>(c.token,workPath(c,id,task)+"/consultations/apply",{inputSha256,ownerAnswerId});

export const knowledge=(c:AuthoringConnection,id:string)=>api<Knowledge[]>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/knowledge");
export const enableMemory=(c:AuthoringConnection,id:string,checkpoint:string,settings:Record<string,unknown>,switchTask?:string)=>
 api<Detail>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/memory",{checkpoint,settings,confirm:true,switchTask});
export const publishDocument=(c:AuthoringConnection,id:string,revision:string)=>
 api<{url:string;sha256:string}>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/documents/"+encodeURIComponent(revision)+"/publish",{confirm:true});
export const publicationSources=(c:AuthoringConnection,id:string)=>api<import("./authoring-api").ServerDraft[]>(c.token,base(c)+"/publications/"+encodeURIComponent(id)+"/sources");
export const forkPublication=(c:AuthoringConnection,id:string,requestId:string)=>api<import("./authoring-api").ServerDraft>(c.token,base(c)+"/publications/"+encodeURIComponent(id)+"/fork",{id:requestId});

export const pinPractice=(c:AuthoringConnection,id:string,checkpoint:string,previous:number,version:number)=>
 api<Detail>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/practice",{checkpoint,previous,version,preserveDrafts:true});

export type RecoveryAction="READ"|"VALIDATE"|"CARDS"|"TEST"|"RESTORE"|"RESUME";
export type Recovery={component:string;category:string;actions:RecoveryAction[];checkpoint:boolean;leaseUntil:string};
export type Attempt={at:string;actor?:string;attempt:number;from:string;state:string;code?:string;elapsedMs?:number;checkpoint:boolean};
export const attempts=(c:AuthoringConnection,id:string,task:string,offset:number)=>
 api<Attempt[]>(c.token,workPath(c,id,task)+"/attempts?offset="+offset);
export const checkService=(c:AuthoringConnection,id:string,kind:string)=>
 api<{ok:boolean;error?:string}>(c.token,base(c)+"/integrations/"+kind,{runId:id});

export const startHandoff=(c:AuthoringConnection,id:string,w:Work)=>
 api<Detail>(c.token,workPath(c,id,w.taskId)+"/handoff",{inputSha256:w.inputSha256});
export const returnHandoff=(c:AuthoringConnection,id:string,w:Work,packet:import("./GitHandoff").SignedPacket,feedback:string)=>
 api<Detail>(c.token,workPath(c,id,w.taskId)+"/handoff/return",{...packet,feedback});

export const productGraph=(c:AuthoringConnection,id:string,at=-1,change?:unknown)=>
 api<import("./product-network").Frame>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/product-graph?at="+at,change);

export type Evaluation={head:string;key:string;sha:string;output:string;combinations:number;examples:number;
 files:Record<string,string>;hashes:Record<string,string>};
export const evaluateProduct=(c:AuthoringConnection,id:string,version:number,head:string,key:string,input:string[],language:string)=>
 api<Evaluation>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/product-graph/evaluate",{version,head,key,input,language});

export type GeneratedBundle={head:string;files:Record<string,string>;hashes:Record<string,string>;warnings:string[];sources:string[]};
export const generateModel=(c:AuthoringConnection,id:string,version:number,head:string,baseline?:number)=>
 api<GeneratedBundle>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/product-graph/generate",{version,head,baseline});

export type Rehearsal={status:string;tasks:string[];replayed:number;repairs:number;sha256:string};
export const rehearse=(c:AuthoringConnection,id:string,stage:string,scenario:string,rounds:number,resume:boolean)=>
 api<Rehearsal>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/rehearse",{stage,scenario,rounds,resume});

export const rehearseDraft=(c:AuthoringConnection,saved:{root:string;versions:Record<string,number>},stage:string,scenario:string,rounds:number)=>
 api<Rehearsal>(c.token,base(c)+"/drafts/"+encodeURIComponent(saved.root)+"/rehearse",{stage,scenario,rounds,versions:saved.versions});

export type DiagramDelta={xml:string;keys:string[];notes:import("./product-network").Note[];warnings:string[]};
export const diagramDelta=(c:AuthoringConnection,id:string,body:{
 project:string;head:string;mode:import("./diagrams").Mode;xml:string;direction:"PUSH"|"PULL";
 diagramId:string;title:string;share:boolean;refreshed:boolean;processKey?:string
})=>api<DiagramDelta>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/product-graph/diagram",body);

export type StageSnapshot=Detail&{observations:{taskId:string;taskKey:string;startMs:number;endMs:number;state:string;attempts:number}[]};
export const stageSnapshot=(c:AuthoringConnection,id:string,signal:AbortSignal)=>
 api<StageSnapshot>(c.token,base(c)+"/instances/"+encodeURIComponent(id)+"/stage-snapshot",undefined,signal);
