# Single-operator CALC PR acceptance

Only the explicitly admitted public synthetic repository octopus-domino/sdd-calculator-pilot (1492867049) can use SINGLE_OPERATOR_PILOT with owner octopus-domino. REVIEW and MERGE retain independent review requirements. No automatic merge.

The owner reviews the real open PR and posts a regular PR conversation comment, not a GitHub APPROVED review. For the exact current 40-character head SHA:

- `SDD-PILOT REWORK <head SHA>` on line one, with concrete synthetic feedback starting on line two.
- `SDD-PILOT ACCEPT <head SHA>` as the entire comment only after reviewing the updated code.

Latest valid owner comment for the exact current head wins; other authors, stale revisions and closed PRs cannot accept. A positive decision also requires the existing actual Sandbox PASS for the exact head. Runtime records mode and comment ID in the decision evidence/feedback. This is an explicit single-human pilot decision, never proof of independent review. Do not put personal data, secrets, internal documentation or sensitive feedback into public comments. Keep the PR open; do not merge. The workflow can continue to release preparation, not production admission. 
