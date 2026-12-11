import test from "node:test";
import assert from "node:assert/strict";
import { formOf } from "../src/bpmn/project-form.ts";

const settings = {
  name: "Orders",
  service: "orders",
  query: "orders",
  publicationId: "pub",
  kaneo: {
    teamId: "team",
    projectId: "orders",
    openStatus: "new",
    reworkStatus: "returned",
    doneStatus: "done",
    assignees: { analyst: "user" },
  },
  github: {
    repository: "org/orders",
    baseBranch: "main",
    baseSha: "pinned",
    reviewers: ["a", "b"],
    acceptance: "REVIEW",
  },
  models: { analyst: { profile: "reasoning", revision: "r", sha256: "model" } },
  focus: { analyst: "Cases" },
};
test("project editor leaves Git admission, team scope and model fingerprints to the server", () => {
  const form = formOf(settings);
  assert.deepEqual(form.profiles, { analyst: "reasoning" });
  assert.equal(form.reviewers, "a, b");
  assert.equal(form.projectId, "orders");
  for (const key of ["teamId", "modelPins", "baseSha", "acceptance", "publicationId", "models"])
    assert.ok(!(key in form));
});
test("editing role assignments and instructions cannot mutate a saved revision", () => {
  const form = formOf(settings);
  form.assignees.analyst = "new-user";
  form.focus.analyst = "New cases";
  assert.equal(settings.focus.analyst, "Cases");
  assert.equal(settings.kaneo.assignees.analyst, "user");
});
