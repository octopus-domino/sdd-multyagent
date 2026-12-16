import test from "node:test";
import assert from "node:assert/strict";
import {projectIssue} from "../src/bpmn/project-errors.ts";

test("passport identifies a rejected assignment by role",()=>{
  const issue=projectIssue("passport-assignees-identifier-analyst","fallback");
  assert.equal(issue.field,"assignees.analyst");
  assert.match(issue.message,/Аналитик/);
  assert.doesNotMatch(issue.message,/репозитори/);
});
test("distinguish stale pilot binding from board, model and context errors",()=>{
  for(const [code,field] of Object.entries({
    "passport-projectId-bound":"projectId","passport-service-bound":"service",
    "passport-reworkStatus-absent":"reworkStatus","passport-doneStatus-final":"doneStatus",
    "passport-mcpReads-policy":"mcpReads","passport-profiles-unavailable-qa":"profiles.qa",
    "passport-publicationId-required":"publicationId","passport-synthetic-required":"synthetic"
  })){
    const issue=projectIssue(code,"fallback");
    assert.equal(issue.field,field);
    assert.doesNotMatch(issue.message,/fallback/);
  }
  assert.match(projectIssue("passport-projectId-bound","").message,/New-Calculator/);
});
test("do not attribute an unrelated or unknown failure to a field",()=>{
  assert.deepEqual(projectIssue("internal-error","failure"),{field:"",message:"failure"});
});
