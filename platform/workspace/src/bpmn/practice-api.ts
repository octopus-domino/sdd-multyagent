import {api} from "../api";
import type {Skill} from "./project-api";
export type Guidance={riskModels?:Record<string,string>;riskFloors?:Record<string,string>;hitPolicy?:string;decisions?:import("./decisions").Rule[];rules:string;roles:Record<string,string>;instructions:Record<string,string>;disabled:string[];skills:{name:string;role:string;stage:string;instruction:string;enabled:boolean}[]};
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
