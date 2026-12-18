import {test} from "node:test";
import assert from "node:assert/strict";
import {measured} from "../src/bpmn/live-usage.ts";
import type {Usage} from "../src/bpmn/runtime-api.ts";

test("live totals never count cache twice or include an unconfirmed dispatch",()=>{
 const row={input:100,output:12,cached:80,calls:1} as Usage;
 assert.deepEqual(measured([row,{...row,unconfirmed:1},{...row,input:null},{...row,cached:null}]),
  {total:224,input:200,output:24,cached:80,known:2,missing:2,split:1});
});
