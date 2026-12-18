import type {Usage} from "./runtime-api.ts";

// Cached input is a subset of input. Missing counters must not turn into zero-cost calls.
export function measured(rows:Usage[]){
 let input=0,output=0,cached=0,known=0,missing=0,split=0;
 for(const row of rows){
  if(row.input==null||row.output==null||row.unconfirmed){missing+=row.calls;continue;}
  known+=row.calls;
  input+=row.input;
  output+=row.output;
  if(row.cached!=null&&row.cached>=0&&row.cached<=row.input){cached+=row.cached;split+=row.calls;}
 }
 return {total:input+output,input,output,cached,known,missing,split};
}
