# Product runtime P0 candidate — not admitted

The provider registry from main ae80393 is connected to the existing persistent Flowable work orders. The diagnostic profile remains the default. The product profile is OFF. No live side effects, model calls, migrations or restarts were performed by this change.

- Exact product profile digest is pinned at publication; execution checks the team, scope and digest.
- Explicit operator dispatch only. A durable CLAIMED work order precedes provider IO. Unknown outcomes are not replayed. PR polling may return PENDING only when the provider explicitly returns WAITING.
- The server writes evidence to the reserved _sdd field, separate from Flowable output variables; human decisions require the assigned identity and its role permission.
- UI shows role work, actual inputs, results, approvals, feedback and evidence. Completing a process is not proof of product readiness or release.

## Remaining blockers
The separate SDD_Pilot_Overview package (18 BPMN models) implements the typed synthetic calculator route. Original authoring templates are retained. The candidate must pass the actual package compiler and Flowable tests before admission. Structural and orthogonal-edge checks were performed during generation, not a JVM build.

The Windows sidecar deployment script still supplies read-only credentials and two identities. Product configuration, dedicated Kaneo project and GitHub repository, separately granted reviewer identities and local validator/model/sandbox readiness must be explicitly admitted. No automatic dispatch has been approved. Do not reuse the working project or main repository for synthetic implementation.

Build-only command on the candidate branch: `.\local-pilot\bpmn\deploy-bpmn-pilot.ps1 -BuildOnly`. This does not start the product or enable write operations.

Mandatory local checks before merge: offline Maven reactor test, npm typecheck/build/test, exact package compilation, Flowable/PostgreSQL transition tests including stale approvals, scope denial, unknown operations, lost responses and PR wait/rework; then E01–E16 of BPMN-DEPLOYMENT-AND-ACCEPTANCE.md on isolated resources. No tests were run in this connector-only environment. Status NO-GO.
