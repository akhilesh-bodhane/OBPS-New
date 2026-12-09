-- DB level audit: every INSERT/UPDATE/DELETE on a table of the current tenant schema is copied
-- into <table>_audit (row image + audit_op/audit_ts/audit_db_user/audit_app_user).
-- NEW row is stored for I/U, OLD row for D. Complements (does not replace) Hibernate Envers *_aud tables.

CREATE OR REPLACE FUNCTION audit_row_trigger() RETURNS trigger AS $$
DECLARE
    -- TG_ARGV[0] = audit table (schema qualified), TG_ARGV[1] = audit_id sequence (schema qualified)
    rec  record;
    j    jsonb;
BEGIN
    IF TG_OP = 'DELETE' THEN rec := OLD; ELSE rec := NEW; END IF;
    j := to_jsonb(rec);
    j := j || jsonb_build_object(
            'audit_id',       nextval(TG_ARGV[1]::regclass),
            'audit_op',       left(TG_OP, 1),
            'audit_ts',       clock_timestamp(),
            'audit_db_user',  session_user,
            'audit_app_user', coalesce(nullif(current_setting('app.user', true), ''),
                                       j ->> 'lastmodifiedby', j ->> 'createdby'));
    EXECUTE format('INSERT INTO %s SELECT * FROM jsonb_populate_record(NULL::%s, $1)', TG_ARGV[0], TG_ARGV[0]) USING j;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION audit_enable_for_table(p_schema text, p_table text) RETURNS void AS $$
DECLARE
    v_aud  text := left(p_table, 56) || '_audit';
    v_seq  text := left(p_table, 50) || '_audit_id_seq';
    col    record;
BEGIN
    EXECUTE format('CREATE TABLE IF NOT EXISTS %I.%I (LIKE %I.%I EXCLUDING ALL)', p_schema, v_aud, p_schema, p_table);
    EXECUTE format('CREATE SEQUENCE IF NOT EXISTS %I.%I', p_schema, v_seq);
    EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS audit_id bigint', p_schema, v_aud);
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = format('%I.%I', p_schema, v_aud)::regclass AND contype = 'p') THEN
        EXECUTE format('ALTER TABLE %I.%I ADD PRIMARY KEY (audit_id)', p_schema, v_aud);
    END IF;
    EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS audit_op char(1)', p_schema, v_aud);
    EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS audit_ts timestamptz', p_schema, v_aud);
    EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS audit_db_user text', p_schema, v_aud);
    EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS audit_app_user text', p_schema, v_aud);

    -- pick up columns added to the source table after the audit table was first created
    FOR col IN
        SELECT a.attname, format_type(a.atttypid, a.atttypmod) AS typ
          FROM pg_attribute a
         WHERE a.attrelid = format('%I.%I', p_schema, p_table)::regclass AND a.attnum > 0 AND NOT a.attisdropped
           AND NOT EXISTS (SELECT 1 FROM pg_attribute b
                            WHERE b.attrelid = format('%I.%I', p_schema, v_aud)::regclass
                              AND b.attname = a.attname AND NOT b.attisdropped)
    LOOP
        EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS %I %s', p_schema, v_aud, col.attname, col.typ);
    END LOOP;

    EXECUTE format('DROP TRIGGER IF EXISTS %I ON %I.%I', 'trg_' || left(p_table, 50) || '_audit', p_schema, p_table);
    EXECUTE format('CREATE TRIGGER %I AFTER INSERT OR UPDATE OR DELETE ON %I.%I FOR EACH ROW EXECUTE PROCEDURE audit_row_trigger(%L, %L)',
                   'trg_' || left(p_table, 50) || '_audit', p_schema, p_table,
                   format('%I.%I', p_schema, v_aud), format('%I.%I', p_schema, v_seq));
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION audit_enable_for_schema(p_schema text) RETURNS integer AS $$
DECLARE
    t record;
    n integer := 0;
BEGIN
    FOR t IN
        SELECT c.relname
          FROM pg_class c JOIN pg_namespace ns ON ns.oid = c.relnamespace
         WHERE ns.nspname = p_schema AND c.relkind = 'r' AND NOT c.relispartition
           AND c.relname NOT LIKE '%\_aud' AND c.relname NOT LIKE '%\_audit'
           AND c.relname NOT LIKE 'qrtz\_%'
           -- Flyway records this migration in its history table from a second connection: auditing it self-deadlocks
           AND c.relname NOT LIKE 'flyway%'
           AND c.relname NOT IN ('revinfo', 'schema_version',
                                 'eg_loginattempt', 'eg_loginaudit', 'eg_token')
         ORDER BY c.relname
    LOOP
        PERFORM audit_enable_for_table(p_schema, t.relname);
        n := n + 1;
    END LOOP;
    RETURN n;
END;
$$ LANGUAGE plpgsql;

SELECT audit_enable_for_schema(current_schema());
