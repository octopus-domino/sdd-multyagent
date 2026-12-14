-- Dedicated database. Run once as database administrator, never as the HTTP service.
BEGIN;
CREATE SCHEMA tool_gateway;
REVOKE ALL ON SCHEMA tool_gateway FROM PUBLIC;
CREATE TABLE tool_gateway.receipt (
    id text PRIMARY KEY, run_id text NOT NULL, snapshot text NOT NULL,
    profile text NOT NULL, input_sha text NOT NULL, bundle_sha text NOT NULL,
    status text NOT NULL CHECK (status IN ('RUNNING','PASS','FAIL','ERROR')),
    -- Preserve exact legacy JSON and UTC timestamp strings, including whitespace.
    result text, created_at text NOT NULL DEFAULT to_char(clock_timestamp() AT TIME ZONE 'UTC','YYYY-MM-DD HH24:MI:SS'),
    CHECK ((status='RUNNING' AND result IS NULL) OR
           (status<>'RUNNING' AND result IS NOT NULL AND (result::json->>'status') IS NOT DISTINCT FROM status))
);
CREATE TABLE tool_gateway.cutover (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    source_sha256 text NOT NULL CHECK (source_sha256 ~ '^[0-9a-f]{64}$'),
    imported bigint NOT NULL CHECK (imported>=0),
    completed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE FUNCTION tool_gateway.guard_receipt() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog AS $$
BEGIN
    IF TG_OP='UPDATE' THEN
        IF OLD.status <> 'RUNNING' OR NEW.status='RUNNING' THEN
            RAISE EXCEPTION 'Invalid receipt transition';
        END IF;
    ELSIF NEW.status <> 'RUNNING' AND EXISTS (SELECT FROM tool_gateway.cutover) THEN
        RAISE EXCEPTION 'Import already sealed';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER receipt_transition BEFORE UPDATE OR INSERT ON tool_gateway.receipt
    FOR EACH ROW EXECUTE FUNCTION tool_gateway.guard_receipt();
GRANT USAGE ON SCHEMA tool_gateway TO sdd_tool_app;
GRANT SELECT, INSERT, UPDATE(status,result) ON tool_gateway.receipt TO sdd_tool_app;
GRANT SELECT, INSERT ON tool_gateway.cutover TO sdd_tool_app;
COMMIT;
