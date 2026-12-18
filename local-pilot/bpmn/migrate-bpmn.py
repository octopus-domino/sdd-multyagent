"""Additive local BPMN migrations. Never initialize, reset, restore or drop existing data."""
import argparse
import importlib.util
import os
from pathlib import Path

HERE=Path(__file__).resolve().parent
ROOT=HERE.parents[1]
spec=importlib.util.spec_from_file_location("existing_pg",HERE.parent/"orchestrator"/"prepare-db.py")
pg=importlib.util.module_from_spec(spec)
spec.loader.exec_module(pg)
MIGRATIONS=[
 ("005-bpmn-authoring.sql",("bpmn_draft","bpmn_draft_revision")),
 ("006-bpmn-runtime.sql",("bpmn_publication","bpmn_instance","bpmn_work_order")),
]
LEGACY=("run","transition","workspace_note","approval_policy","approval_active","approval_state","approval_event")
def quoted(names):
    return ",".join("'"+n+"'" for n in names)
def count(names,restricted=False):
    where=f"n.nspname='orchestration' AND c.relname IN ({quoted(names)}) AND c.relkind='r'"
    if restricted:
        where+=" AND c.relrowsecurity AND c.relforcerowsecurity AND c.relowner=(SELECT oid FROM pg_roles WHERE rolname='orchestration_owner')"
    return int(pg.sql(pg.DATABASE,f"SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE {where};"))
def validate(names):
    if count(names)!=len(names) or count(names,True)!=len(names):
        raise RuntimeError("Missing or incorrectly protected BPMN tables")
    for name in names:
        policy=pg.sql(pg.DATABASE,f"""SELECT count(*) FROM pg_policies WHERE schemaname='orchestration' AND tablename='{name}' AND policyname='team_access'
AND qual LIKE '%sdd.scope%' AND qual LIKE '%sdd.team%' AND with_check LIKE '%sdd.scope%' AND with_check LIKE '%sdd.team%';""")
        if policy!="1":raise RuntimeError("Missing team policy")
        if pg.sql(pg.DATABASE,f"SELECT has_table_privilege('orchestration_app','orchestration.{name}','SELECT') AND has_table_privilege('orchestration_app','orchestration.{name}','INSERT');")!="t":
            raise RuntimeError("Missing restricted application grants")
def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--apply",action="store_true")
    parser.add_argument("--projects",action="store_true")
    args=parser.parse_args()
    if os.environ.get("SDD_LOCAL_INFRA")!="podman":raise RuntimeError("Expected existing Podman pilot")
    pg.check_podman_target()
    pg.credentials(False)
    if count(LEGACY,True)!=len(LEGACY):raise RuntimeError("Legacy domain schema not verified")
    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_tables WHERE schemaname='flowable';")=="0":
        raise RuntimeError("Existing Flowable schema missing")
    if pg.sql(pg.DATABASE,"SELECT NOT (rolsuper OR rolbypassrls) FROM pg_roles WHERE rolname='orchestration_app';")!="t":
        raise RuntimeError("Unexpected privileged runtime role")
    for filename,names in MIGRATIONS:
        exists=count(names)
        if exists==len(names):
            validate(names);print("REUSE:",filename);continue
        if exists!=0:raise RuntimeError("Partial migration; inspect, do not reset")
        if not args.apply:
            raise RuntimeError("Missing BPMN migration. Use -ApplySchema explicitly after candidate tests.")
        sql=(ROOT/"database"/"orchestrator"/filename).read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        validate(names)
        print("PASS:",filename)
    cols=pg.sql(pg.DATABASE,"SELECT count(*) FROM information_schema.columns WHERE table_schema='orchestration' AND table_name='bpmn_publication' AND column_name IN ('source_members','node_origins');")
    if cols=="0":
        if not args.apply:raise RuntimeError("Missing BPMN package publication migration")
        sql=(ROOT/"database"/"orchestrator"/"007-bpmn-publication-members.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 007-bpmn-publication-members.sql")
    elif cols!="2":raise RuntimeError("Partial publication membership migration")
    queue_cols=pg.sql(pg.DATABASE,"SELECT count(*) FROM information_schema.columns WHERE table_schema='orchestration' AND table_name='bpmn_work_order' AND column_name IN ('attempt_count','next_attempt_at','claim_token','lease_until','failure_code');")
    if queue_cols=="0":
        if not args.apply:raise RuntimeError("Missing BPMN durable dispatch migration")
        sql=(ROOT/"database"/"orchestrator"/"008-bpmn-work-dispatch.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 008-bpmn-work-dispatch.sql")
    elif queue_cols!="5":raise RuntimeError("Partial durable dispatch migration")
    journal=("bpmn_artifact_revision","bpmn_artifact_event")
    exists=count(journal)
    if exists==0:
        if not args.apply:raise RuntimeError("Missing BPMN artifact journal migration")
        sql=(ROOT/"database"/"orchestrator"/"009-bpmn-artifact-journal.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 009-bpmn-artifact-journal.sql")
    elif exists!=len(journal):raise RuntimeError("Partial artifact journal migration")
    validate(journal)
    if pg.sql(pg.DATABASE,"SELECT count(*) FROM information_schema.columns WHERE table_schema='orchestration' AND table_name='bpmn_work_order' AND column_name='completion_no';")!="1":
        raise RuntimeError("Missing durable completion sequence")
    migration=("bpmn_instance_migration",)
    exists=count(migration)
    if exists==0:
        if not args.apply:raise RuntimeError("Missing BPMN instance migration journal. Use -ApplySchema explicitly.")
        sql=(ROOT/"database"/"orchestrator"/"010-bpmn-instance-migration.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 010-bpmn-instance-migration.sql")
    elif exists!=1:raise RuntimeError("Partial instance migration journal")
    validate(migration)
    if pg.sql(pg.DATABASE,"SELECT NOT has_table_privilege('orchestration_app','orchestration.bpmn_instance_migration','UPDATE') AND NOT has_table_privilege('orchestration_app','orchestration.bpmn_instance_migration','DELETE') AND has_column_privilege('orchestration_app','orchestration.bpmn_instance','publication_id','UPDATE') AND has_column_privilege('orchestration_app','orchestration.bpmn_work_order','activity_id','UPDATE');")!="t":
        raise RuntimeError("Incorrect migration journal grants")
    consultation=("bpmn_consultation",)
    if count(consultation)==0:
        if not args.apply:raise RuntimeError("Missing BPMN team review migration. Use -ApplySchema explicitly.")
        sql=(ROOT/"database"/"orchestrator"/"011-bpmn-team-review.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 011-bpmn-team-review.sql")
    validate(consultation)
    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_constraint WHERE conrelid='orchestration.bpmn_instance_migration'::regclass AND conname='bpmn_migration_target_unique';")!="1":
        raise RuntimeError("Missing migration target uniqueness")
    if pg.sql(pg.DATABASE,"SELECT NOT has_table_privilege('orchestration_app','orchestration.bpmn_consultation','DELETE') AND NOT has_column_privilege('orchestration_app','orchestration.bpmn_consultation','question','UPDATE') AND has_column_privilege('orchestration_app','orchestration.bpmn_consultation','answer','UPDATE');")!="t":
        raise RuntimeError("Incorrect consultation grants")
    projects=("bpmn_project_revision","bpmn_project_snapshot")
    if count(projects)==0:
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN project registry migration")
        sql=(ROOT/"database"/"orchestrator"/"012-bpmn-projects.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 012-bpmn-projects.sql")
    validate(projects)
    memory=("bpmn_run_memory","bpmn_model_usage")
    if count(memory)==0:
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN run memory migration")
        sql=(ROOT/"database"/"orchestrator"/"013-bpmn-run-memory.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 013-bpmn-run-memory.sql")
    validate(memory)
    context=("bpmn_context_policy","bpmn_validation_retry")
    if count(context)==0:
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN context migration.")
        sql=(ROOT/"database"/"orchestrator"/"014-bpmn-context.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 014-bpmn-context.sql")
    validate(context)
    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_attribute WHERE attrelid='orchestration.bpmn_work_order'::regclass AND attname='assembly' AND NOT attisdropped;")=="0":
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN assembly migration")
        sql=(ROOT/"database"/"orchestrator"/"015-bpmn-assembly.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 015-bpmn-assembly.sql")
    if pg.sql(pg.DATABASE,"SELECT has_column_privilege('orchestration_app','orchestration.bpmn_work_order','assembly','UPDATE') AND (SELECT atttypid='jsonb'::regtype FROM pg_attribute WHERE attrelid='orchestration.bpmn_work_order'::regclass AND attname='assembly');")!="t":
        raise RuntimeError("Incorrect BPMN assembly storage")
    objects=("bpmn_memory_object",)
    if count(objects)==0:
        if not (args.apply or args.projects):raise RuntimeError("Missing object memory migration")
        sql=(ROOT/"database"/"orchestrator"/"018-bpmn-object-memory.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 018-bpmn-object-memory.sql")
    validate(objects)
    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_attribute WHERE attrelid='orchestration.bpmn_work_order'::regclass AND attname='assembly_body' AND NOT attisdropped;")=="0":
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN draft storage migration")
        sql=(ROOT/"database"/"orchestrator"/"019-bpmn-draft-storage.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 019-bpmn-draft-storage.sql")

    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_attribute WHERE attrelid='orchestration.bpmn_work_order'::regclass AND attname='parked_assembly' AND NOT attisdropped;")=="0":
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN draft switch migration")
        sql=(ROOT/"database"/"orchestrator"/"020-bpmn-draft-switch.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 020-bpmn-draft-switch.sql")

    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_attribute WHERE attrelid='orchestration.bpmn_model_usage'::regclass AND attname='dispatch_id' AND NOT attisdropped;")=="0":
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN model dispatch migration")
        sql=(ROOT/"database"/"orchestrator"/"021-bpmn-costs.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 021-bpmn-costs.sql")

    if not count(("bpmn_inference_trace",)):
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN inference trace migration")
        sql=(ROOT/"database"/"orchestrator"/"022-bpmn-inference-trace.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 022-bpmn-inference-trace.sql")
    validate(("bpmn_model_dispatch","bpmn_inference_trace"))
    graph=("bpmn_graph_event","bpmn_graph_pin")
    if not count(graph):
        if not (args.apply or args.projects):raise RuntimeError("Missing product graph migration")
        sql=(ROOT/"database"/"orchestrator"/"023-product-graph.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 023-product-graph.sql")
    validate(graph)
    practice=("bpmn_team_practice","bpmn_practice_binding")
    if count(practice)==0:
        if not (args.apply or args.projects):raise RuntimeError("Missing BPMN practice migration.")
        sql=(ROOT/"database"/"orchestrator"/"016-bpmn-team-practice.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 016-bpmn-team-practice.sql")
    validate(practice)
    column="SELECT count(*) FROM information_schema.columns WHERE table_schema='orchestration' AND table_name='bpmn_practice_binding' AND column_name='draft_versions' AND data_type='jsonb' AND is_nullable='NO';"
    if pg.sql(pg.DATABASE,column)!="1":
        if not (args.apply or args.projects):raise RuntimeError("Missing draft practice migration")
        sql=(ROOT/"database"/"orchestrator"/"024-draft-practice.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n"+sql+"\nRESET ROLE;")
        if pg.sql(pg.DATABASE,column)!="1":raise RuntimeError("Draft practice column not verified")
        print("PASS: 024-draft-practice.sql")
    if pg.sql(pg.DATABASE,"SELECT count(*) FROM pg_attribute WHERE attrelid='orchestration.bpmn_work_order'::regclass AND attname='attempt_log' AND NOT attisdropped;")=="0":
        if not (args.apply or args.projects):raise RuntimeError("Missing recovery migration")
        sql=(ROOT/"database"/"orchestrator"/"017-bpmn-recovery.sql").read_text(encoding="utf-8")
        pg.sql(pg.DATABASE,"SET ROLE orchestration_owner;\n\\set app_role orchestration_app\n"+sql+"\nRESET ROLE;\n")
        print("PASS: 017-bpmn-recovery.sql")
    if pg.sql(pg.DATABASE,"SELECT has_column_privilege('orchestration_app','orchestration.bpmn_work_order','recovery_checkpoint','UPDATE') AND NOT has_column_privilege('orchestration_app','orchestration.bpmn_work_order','attempt_log','UPDATE') AND EXISTS(SELECT FROM pg_trigger WHERE tgrelid='orchestration.bpmn_work_order'::regclass AND tgname='work_attempt' AND tgenabled='O');")!="t":
        raise RuntimeError("Incorrect recovery storage")
    for name in projects+memory+context+practice+graph+("bpmn_model_dispatch","bpmn_inference_trace"):
        if pg.sql(pg.DATABASE,f"SELECT has_any_column_privilege('orchestration_app','orchestration.{name}','UPDATE') OR has_table_privilege('orchestration_app','orchestration.{name}','DELETE,TRUNCATE');")!="f":
            raise RuntimeError("Project records must be append-only")
    if count(LEGACY,True)!=len(LEGACY):raise RuntimeError("Legacy schema verification failed")
    print("PASS: additive BPMN schema; original tables retained")
if __name__=="__main__":main()
