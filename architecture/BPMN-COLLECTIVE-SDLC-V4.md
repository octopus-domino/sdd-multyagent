# Collective artifact preparation — SDLC v4

## Architecture and invariants

The new library root is `SDD_Pilot_Collective_Overview`, revision 4. All 18 package members are separate library entries, all 16 artifact cycles use the same three versioned operations. Existing v2/v3 packages and their deployed definitions are not mutated. The existing typed validator, mandatory human controls, Kaneo, Git, OpenSpec, Sandbox, role passports and pinned model gateway remain authoritative.

| Operation | Actor | Output |
|---|---|---|
| collective.review | one configured reviewer | exact revision opinion with addressed findings |
| collective.plan | deterministic runtime | INTEGRATE or HUMAN, complete review references, unresolved issues and bounded round count |
| collective.integrate | configured owner | exact PATCH, new artifact, response to every finding |

Policy is authored in BPMN settings as `owner;reviewer1,reviewer2;rounds`. Reviewers are ordered, distinct, one to four actual admitted agent roles. Owner is distinct. Rounds are 1 or 2; templates default to one. The editor exposes settings, and publication validates corresponding capability nodes and owner/material contracts. Changing the list requires changing the matching explicit BPMN review tasks and policy fields, not just changing a label. This is an explicit reusable operation protocol, not a dynamic call-activity expansion at runtime.

The first synthesis on a generated draft is mandatory even when no edits are necessary. Subsequent synthesis is bounded by the policy, requires changed material and actionable findings. Human-authored exact revisions are not automatically rewritten. Each reviewer receives prior actual peer opinions, accepted dependency artifacts and recorded execution facts. Each opinion is bound to the exact artifact hash, producer task, model/role/context pins, policy and accepted dependency revisions. Exact earlier opinions may be reused, explicitly recorded as reuse, only when those contents/pins and factual evidence agree. No model executes Git or Kaneo writes directly.

The owner receives every finding ID and returns APPLIED / REJECTED / OPEN with rationale. A missing, duplicate or unknown disposition is rejected. APPLIED must correspond to an actual changed object or linked object/file; this is structural evidence, not proof of semantic correctness. Questions stay OPEN. Protected human text and stable IDs are preserved by the existing PATCH verifier. Formal validation of the resulting revision and a complete final review round precede approval planning. Remaining findings, including blockers, are displayed for actual human decisions; no model recommendation constitutes approval. Mandatory human roles and scoped approval semantics are unchanged.

## Stage ownership

| Artifact | Owner | Reviewers |
|---|---|---|
| requirements | analyst | architect, qa |
| implementation-plan | lead | analyst, architect, developer, qa |
| architecture | architect | analyst, lead, developer, devops |
| architecture-model | architect | developer, devops |
| api | architect | analyst, developer, qa, sdet |
| test-plan | qa | analyst, architect, developer, sdet |
| contract-tests | sdet | qa, architect, developer |
| code | developer | architect, lead, qa, sdet |
| automated-tests | sdet | qa, developer |
| quality-review | qa | sdet, developer, lead |
| developer-review | developer | architect, lead, qa |
| architecture-review | architect | developer, lead, devops |
| pr-review | lead | developer, architect, qa |
| deployment | devops | architect, developer, operations |
| runbook | operations | devops, architect, developer |
| release-review | lead | qa, devops, operations, architect |

Peer is an independent human role in the current pilot, not an admitted ninth model passport. The developer owns real code and the PR package; lead owns the separate PR review artifact. Code/test artifacts are accepted, committed to the admitted working branch, then read-back and checked in Sandbox. Only exact PASS permits the real PR creation/update. PR body is constructed by the adapter from the actual commit, accepted code/test hashes, Sandbox receipt and OpenSpec reference; no model claims or automatic merge. Existing checked PR bodies can be updated only if still the exact adapter-generated form. Human edits to PR descriptions cause a conflict rather than silent overwrite.

## Human work and discussions

A unique active assigned human task shows the final artifact, actual peer findings, owner dispositions and open issues. Team consultation follows the configured reviewer order and ends with the owner, with actual earlier replies fed into each subsequent call. Existing eight agent passports and pinned context are reused. The user can explicitly apply the latest complete discussion: the server checks task/actor/revision and all preceding turn references, persists provenance, and submits a genuine REWORK to the existing owner path; a new revision is validated and the approval plan recalculated. A consultation by itself cannot mutate an artifact or approve it. V3 consultation application is supported as well.

## Migration and acceptance

V3-to-v4 migration is admitted only from the exact published v3 package at a single pending human requirements decision with exact successful validation, no unconfirmed operations and no subsequent artifact work. All completed work and existing human edits remain; old v3-specific advisory work remains historical. The migration maps the current wait to the first v4 reviewer using native Flowable migration. No new story, Kaneo task, database migration or model pin change. A later-stage or customized publication is intentionally not automatically migrated.

Static checks on all 18 authored templates checked graph reachability, DI edge geometry, policy/owner/reviewer correspondence and package membership. Mandatory deployment tests include collective protocol unit tests, actual expanded Flowable route fixtures through 16 stages, v3-to-v4 native migration fixture, team discussion provenance tests and existing v2/v3 regressions. Real provider calls, local Maven/npm builds, browser acceptance, PostgreSQL runtime and the actual live migrated run still require execution on the admitted local pilot. No fixture is proof of live Codex, Kaneo, GitHub or Sandbox success.

Limits: gateway remains sequential with one call at a time; responses remain at 6000 characters and requests at 60000 UTF-8 bytes. Existing artifact transport bounds remain. Larger production artifacts require separately admitted chunked transport/context policy. External approvals, true multi-provider on-prem model parallelism and production release are outside this synthetic candidate. No mandatory role/validator/model pin changes.

## Decision cards and extended transport (supersedes the original round defaults above)

The 16 artifact cycles in new v4 templates use two owner passes at most. A second pass requires actionable findings, including disagreement after an empty patch. Exact human editions remain protected. Earlier published definitions retain their own bound. Review reuse now also depends on the conversation. Technical remedies belong to the owner. Reviewers use QUESTION for external authority and BLOCKER for acceptance obstacles. The final plan keeps those findings and outstanding owner OPEN decisions. A shared target and topic identify one card with all proposals. Legacy rows fall back to target and severity. A technical finding still reported at the limit is shown separately and is never counted as fixed. A structural patch is evidence of an edit only.

Return decisions with REWORK. The owner receives the human feedback, actual review evidence and scope. The next revision is validated and reviewed again. Approval cannot skip outstanding decision cards. Team consultation can explicitly combine discussion with submitting the verified owner reply for rework, or remain advisory. No automatic external approval or merge.

The BPMN request ceiling is 240000 UTF-8 bytes within the 262144-byte gateway and adapter envelope. The answer and assembled document limits are 16000 UTF-16 units. The example manifest requests 8192 tokens. The CLI treats the token budget as guidance. Questions allow 6000 units. Kaneo comments above 10000 units use numbered escaped parts with whole-content hash and exact readback. For reconstruction concatenate the numbered payloads before unescaping. Partial writes require reconciliation. Only explicit model admission refusals and read-only Kaneo directory 429s get bounded backoff.

### Existing pilot

Changing adapter.py or gateway.yml changes the configuration SHA. The old publication cannot run on the new profile. Retain the old run and its history. Do not retry an uncertain call on a different profile or rewrite the old publication. Rebuild gateway and orchestrator, restart adapter and gateway, verify the model catalog, and admit the new commit and actual model pins in a separate product manifest. Publish the updated v4 templates for a new isolated run. The existing diagnostic-only gateway restart script cannot perform this upgrade. No live model call or deployment is part of the offline tests.
