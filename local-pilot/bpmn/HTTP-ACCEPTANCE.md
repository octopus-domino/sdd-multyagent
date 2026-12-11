# Read-only candidate recheck after HTTP 429

A deployment that reaches check-bpmn-runtime.py has already passed the build and mandatory migration test gates, applied/verified the schema, and started a healthy process. HTTP acceptance failure is not acceptance, but does not stop that process. KaneoTeamDirectory.list reads Kaneo's workspace endpoint; its 429 is mapped to runtime-busy. A 429 alone does not establish a specific rate-limit policy or reset interval.

Close existing browser tabs polling the runtime before retrying. Use the same PowerShell session and original admitted product manifest:

` .\local-pilot\bpmn\recheck-bpmn-pilot.ps1 -ProductManifest $manifest `

The script verifies the local listeners, uses the existing DPAPI identities and expected permissions, and repeats all prior HTTP checks, with a bounded 429 GET-only retry budget. No model invocation, build, database migration, new tokens or process mutation. It allows only the three acceptance-support files to differ from the original admitted source; do not rewrite that manifest for recheck. This checks the running local process and original source provenance, not a cryptographic attestation of the running JAR. If any check still fails, stop before migrating or starting a product run. No claim is made that the actual local recheck already passed.
