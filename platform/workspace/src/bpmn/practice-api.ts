import {api} from "../api";
import type {Skill} from "./project-api";
export type Benchmarks=Record<string,{suite:string;cases:number;minimumPassed:number;memoryMiB:number;maxMillis:number;
 samples:{source:string;profile:string;revision:string;sha256:string;passed:number;tokens:number;millis:number;memoryMiB:number}[]}>;
export type Guidance={benchmarks?:Benchmarks;riskModels?:Record<string,string>;riskFloors?:Record<string,string>;hitPolicy?:string;decisions?:import("./decisions").Rule[];rules:string;roles:Record<string,string>;instructions:Record<string,string>;disabled:string[];skills:{name:string;role:string;stage:string;instruction:string;enabled:boolean}[]};
export type Revision={version:number;actor:string;createdAt:string;document:Guidance};
export type Catalog={sha:string;stages:Record<string,{inputs:string[];roles:string[];sources:string[];checks:string[]}>;operations:{key:string;revision:number;kinds:string[];inputs:string[];outputs:string[]}[]};
export type Directory={catalog?:Catalog;revision:Revision;latest:number;skills:Record<string,Skill>};
const path=(team:string)=>"/v1/bpmn/teams/"+encodeURIComponent(team)+"/runtime/practice";
export const readPractice=(token:string,team:string,version=-1,signal?:AbortSignal)=>
 api<Directory>(token,path(team)+"?version="+version,undefined,signal);
export const savePractice=(token:string,team:string,expected:number,document:Guidance)=>
 api<Revision>(token,path(team),{expected,document});

export const simulate=(token:string,team:string,version:number,decisions:import("./decisions").Rule[],cases:import("./decisions").Facts[],signal:AbortSignal,hitPolicy="FIRST",riskFloors:Record<string,string>={})=>
 api<import("./decisions").Choice[]>(token,path(team)+"/simulate",{version,decisions,cases,hitPolicy,riskFloors},signal);

type Difference={input:import("./decisions").Facts;previous:string;candidate:string;removed:string[];added:string[];
 riskBefore:string;riskAfter:string;modelBefore:string;modelAfter:string;methodBefore:string;methodAfter:string;
 reviewerBefore:string;reviewerAfter:string;authorBefore:string;authorAfter:string;reuseBefore:string;reuseAfter:string};
export type Comparison={combinations:number;defaults:number;unreachable:string[];changes:Difference[]};
export function comparePractice(token:string,team:string,before:Guidance,after:Guidance){
 const table=({decisions=[],hitPolicy="FIRST",riskModels={},riskFloors={},benchmarks={}}:Guidance)=>({decisions,hitPolicy,riskModels,riskFloors,benchmarks});
 return api<Comparison>(token,path(team)+"/compare",{before:table(before),after:table(after)});
}
