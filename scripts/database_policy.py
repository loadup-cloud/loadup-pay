#!/usr/bin/env python3
"""Render PostgreSQL grants or read-only assertions. Never connect to a database."""
import argparse
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
SQL = ROOT / "deploy/sql"
# Only components whose normal operation removes records get DELETE.
DELETABLE = {
    "loadup_task", "oauth2_authorization", "oauth2_authorization_consent",
    "oauth2_registered_client", "oauth2_client_create_lock",
    "upms_user", "upms_role", "upms_permission", "upms_department", "upms_user_role",
    "upms_role_permission", "upms_role_department", "upms_login_log", "upms_user_oauth_binding",
}
INPUT_PATCH = ("state", "bound_attempt_id", "row_version", "updated_at")
TABLE = re.compile(r"^CREATE TABLE (?:IF NOT EXISTS )?(\w+)", re.I | re.M)


def inventory():
    return {p.stem: TABLE.findall(p.read_text(encoding="utf-8"))
            for p in sorted((SQL / "postgresql").glob("*.sql"))}


def identifier(value):
    if not re.fullmatch(r"[a-z][a-z0-9_]{0,62}", value) or value.startswith("pg_") or value in {
            "postgres", "admin", "public", "information_schema", "current_user", "session_user"}:
        raise ValueError("Expected a dedicated lowercase PostgreSQL identifier")
    return '"' + value + '"'


def render(app, schema, runtime, grant=False):
    tables = inventory()[app]
    ns, role = identifier(schema), identifier(runtime)
    policy = json.loads((SQL / "lifecycle.json").read_text(encoding="utf-8"))
    immutable = sorted(set(policy["deduplication"] + policy["evidence"]) | {"audit_event", "loadup_task_operation"})
    # PostgreSQL requires UPDATE on at least one column for SELECT FOR UPDATE.
    lock_only = "payment_refund_acceptance_evidence"
    if set(tables) & DELETABLE & {table for group in policy.values() for table in group}:
        raise ValueError("Pay-owned tables cannot be deletable")
    if not tables:
        raise ValueError("Empty deployment snapshot")
    lines = ["BEGIN;" if grant else "BEGIN READ ONLY;", "SET LOCAL search_path = pg_catalog;",
             "SET LOCAL lock_timeout = '3s';"]
    if grant:
        lines.append(f"GRANT USAGE ON SCHEMA {ns} TO {role};")
        for table in tables:
            target = f'{ns}."{table}"'
            rights = "SELECT, INSERT"
            if table == "payment_input":
                rights += ", UPDATE (" + ", ".join(INPUT_PATCH) + ")"
            elif table == lock_only:
                rights += ", UPDATE (updated_at)"
            elif table not in immutable:
                rights += ", UPDATE"
            if table in DELETABLE:
                rights += ", DELETE"
            lines += [f"REVOKE ALL PRIVILEGES ON TABLE {target} FROM {role};",
                      f"GRANT {rights} ON TABLE {target} TO {role};"]
    # Fail closed on inherited privileges and schema/object ownership, including PUBLIC grants.
    lines.append(f"""DO $policy$
DECLARE
    actor oid := '{role}'::regrole;
    ns oid := '{ns}'::regnamespace;
    obj oid;
    tab text;
    col text;
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE oid = actor AND
               (rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls OR NOT rolcanlogin))
       OR EXISTS (SELECT FROM pg_auth_members WHERE member = actor)
       OR EXISTS (SELECT FROM pg_database WHERE datname = current_database() AND datdba = actor)
       OR EXISTS (SELECT FROM pg_namespace WHERE oid = ns AND nspowner = actor)
       OR has_database_privilege(actor, current_database(), 'CREATE')
       OR has_schema_privilege(actor, ns, 'CREATE') OR NOT has_schema_privilege(actor, ns, 'USAGE')
    THEN RAISE EXCEPTION 'Expected isolated application login without administrative privileges'; END IF;
    FOREACH tab IN ARRAY ARRAY{tables!r} LOOP
        SELECT oid INTO STRICT obj FROM pg_class WHERE relnamespace = ns AND relname = tab AND relkind IN ('r','p');
        IF EXISTS (SELECT FROM pg_class WHERE oid = obj AND relowner = actor)
           OR has_table_privilege(actor, obj, 'TRUNCATE,TRIGGER,REFERENCES')
           OR has_any_column_privilege(actor, obj, 'REFERENCES')
           OR has_table_privilege(actor, obj, 'SELECT WITH GRANT OPTION,INSERT WITH GRANT OPTION,UPDATE WITH GRANT OPTION,DELETE WITH GRANT OPTION')
           OR NOT has_table_privilege(actor, obj, 'SELECT') OR NOT has_table_privilege(actor, obj, 'INSERT')
           OR has_table_privilege(actor, obj, 'DELETE') <> (tab = ANY(ARRAY{sorted(DELETABLE)!r}))
        THEN RAISE EXCEPTION 'Unexpected table permissions on %', tab; END IF;
        FOR col IN SELECT attname FROM pg_attribute WHERE attrelid = obj AND attnum > 0 AND NOT attisdropped LOOP
            IF has_column_privilege(actor, obj, col, 'UPDATE') <>
               (CASE WHEN tab = 'payment_input' THEN col = ANY(ARRAY{list(INPUT_PATCH)!r})
                     WHEN tab = '{lock_only}' THEN col = 'updated_at'
                     ELSE NOT (tab = ANY(ARRAY{immutable!r})) END)
               OR has_column_privilege(actor, obj, col, 'UPDATE WITH GRANT OPTION,INSERT WITH GRANT OPTION,SELECT WITH GRANT OPTION')
            THEN RAISE EXCEPTION 'Unexpected column permissions on %.%', tab, col; END IF;
        END LOOP;
    END LOOP;
    IF EXISTS (SELECT FROM pg_class WHERE relnamespace = ns AND relname = 'flyway_schema_history'
               AND (relowner = actor OR has_table_privilege(actor, oid, 'INSERT,UPDATE,DELETE,TRUNCATE')))
    THEN RAISE EXCEPTION 'Runtime may modify Flyway history'; END IF;
END
$policy$;""")
    return "\n".join(lines + ["COMMIT;"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app", choices=inventory(), required=True)
    parser.add_argument("--schema", required=True)
    parser.add_argument("--runtime", required=True)
    parser.add_argument("--grant", action="store_true", help="Render transactional grants with post-checks")
    args = parser.parse_args()
    print(render(args.app, args.schema, args.runtime, args.grant))
