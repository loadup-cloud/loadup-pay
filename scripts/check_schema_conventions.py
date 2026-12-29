#!/usr/bin/env python3
"""Check Pay's initial PostgreSQL DDL, literal JDBC writes and embedded migration snapshots."""

import hashlib
from pathlib import Path
import re
import sys

from check_database_operations import check_operations

ROOT = Path(__file__).resolve().parents[1]
PREFIXES = dict(acquire="acquire", payment="payment", merchantcenter="merchant",
                limitcenter="limit", productcenter="product", realtime="realtime")
KEYS = {"acquire_payment_refund_capacity": "payment_id", "acquire_order_refund_summary": "order_id"}
TABLE = re.compile(r"create table (?:if not exists )?(\w+)\s*\((.*)\)$")
INDEX = re.compile(r"create (unique )?index (?:if not exists )?(\w+) on (\w+)\s*(.*)$")
UPDATE = re.compile(r'\bupdate\s+(\w+)\s+set\s+([^;"]+?)(?=\bwhere\b|[;"]|$)', re.I)
CONFLICT = re.compile(r'JdbcInsert\.(?:ifAbsent|violates)\(\s*\w+\s*,\s*"([^"]+)"')
INSERT = re.compile(r'\binsert\s+into\s+(\w+)\s*\(([^)]+)\)', re.I)
FIELDS = {
    3: {"currency"},
    32: {"state", "status", "channel", "kind", "result", "source"},
    64: {"id", "order_id", "payment_id", "refund_request_id", "channel_request_no", "route_fingerprint", "token_nonce"},
    128: {"snapshot_hash"},
}
INT_VERSIONS = {"version", "revision", "current_revision", "contract_revision", "latest_version",
                "policy_version", "encryption_version", "schema_version", "publication_schema_version"}
# These persisted values are the enum names in the producing contract.
STATE_ENUMS = {
    "acquire_order": "AcquireOrderState",
    "realtime_trade_order_projection": "AcquireOrderState",
    "payment_order": "PaymentState",
    "realtime_trade_payment_projection": "PaymentState",
    "payment_refund_order": "RefundState",
    "acquire_refund_allocation_plan": "RefundState",
    "realtime_trade_refund_projection": "RefundState",
    "limit_reservation": "LimitReservationState",
    "limit_operation_gate": "GateState",
    "payment_parent_gate": "GateState",
    "payment_gate": "GateState",
    "acquire_refund_request": "RefundRequestSnapshotDTO",
    "realtime_trade_refund_request_projection": "RefundRequestSnapshotDTO",
    "merchant_profile": "MerchantStatus",
    "product_contract_catalog_version": "CatalogStatus",
    "product_merchant_contract": "ContractStatus",
}


def check_lifecycle(table, columns, body, report):
    if table in STATE_ENUMS and not {"state", "status"} & columns.keys():
        report("DB017 missing lifecycle column")
    for field in ("state", "status"):
        if field not in columns:
            continue
        values = re.search(rf"\b{field} in\s*\(([^)]+)\)", body)
        if not values and not re.search(rf"\b{field} = '[^']+'", body):
            report(f"DB017 missing lifecycle constraint on {field}")
        enum = STATE_ENUMS.get(table)
        if enum:
            module = "loadup-pay-" + table.split("_")[0] if enum == "GateState" else "loadup-pay-*"
            if module == "loadup-pay-limit":
                module = "loadup-pay-limitcenter"
            files = list(ROOT.glob(f"{module}/**/src/main/java/**/{enum}.java"))
            if len(files) != 1:
                report(f"DB017 expected one contract enum {enum}")
                continue
            java = re.sub(r"/\*.*?\*/|//[^\n]*", "", files[0].read_text(encoding="utf-8"), flags=re.S)
            if enum == "RefundRequestSnapshotDTO":
                states = re.search(r"STATES\s*=\s*Set\.of\(([^)]+)\)", java)
                expected = set(re.findall(r'"([^"]+)"', states[1])) if states else set()
            else:
                constants = java.split("enum " + enum, 1)[-1].split("{", 1)[-1].split("}", 1)[0].split(";")[0]
                expected = {v.strip() for v in constants.split(",") if v.strip()}
            expected = {value.lower() for value in expected}
            actual = set(re.findall(r"'([^']+)'", values[1])) if values else set()
            if not expected or actual != expected:
                report(f"DB017 {field} disagrees with {enum}: {sorted(actual ^ expected)}")
    for name, definition in columns.items():
        if name in {"token_key_version", "credential_version"}:
            continue
        if name not in INT_VERSIONS and name != "generation" and not name.endswith("_version"):
            continue
        kind = "int" if name in INT_VERSIONS else "bigint"
        if not definition.startswith(kind + " "):
            report(f"DB018 expected {kind} for {name}")
        if "not null" not in definition and name != "contract_revision":
            report(f"DB018 nullable version {name}")
        if name == "row_version":
            continue
        if name == "execution_version":
            if not all(token in body for token in ("default -1", "execution_version = -1 and state = 'init'",
                                                     "execution_version >= 0", "execution_version > 0")):
                report("DB018 execution version requires the initial sentinel and terminal evidence")
        elif name in {"policy_version", "version", "revision", "current_revision", "contract_revision"} or (
                table == "product_merchant_contract" and name == "generation"):
            if not re.search(rf"\b{name}\s*>\s*0\b", body):
                report(f"DB018 expected positive {name}")
        elif table == "acquire_order_contract_snapshot" and name == "schema_version":
            if not re.search(r"\bschema_version\s*=\s*2\b", body):
                report("DB018 expected frozen order terms schema version 2")
        elif not re.search(rf"\b{name}\s*(?:>=?\s*(?:[01]\b|source_version\b)|= 1\b|in \(0, 1\))", body):
            report(f"DB018 missing version bound on {name}")


def column_definitions(body):
    # Ignore commas inside CHECKs, type arguments and table constraints.
    depth = start = 0
    for offset, char in enumerate(body + ","):
        if char == "(":
            depth += 1
        elif char == ")":
            depth -= 1
        elif char == "," and not depth:
            name, _, definition = body[start:offset].strip().partition(" ")
            if name not in {"constraint", "primary", "check", "unique", "foreign"}:
                yield name, definition
            start = offset + 1


def check_table(domain, table, body, report):
    prefix = PREFIXES.get(domain)
    if not (prefix and table.startswith(prefix + "_") or
            (domain, table) == ("merchantcenter", "loadup_global_unique")):
        report("DB001 unexpected table prefix")
    columns = dict(column_definitions(body))
    check_lifecycle(table, columns, body, report)
    if f"constraint pk_{table} primary key" not in body:
        report("DB010 primary key must be named pk_<table>")
    if len(re.findall(r"\bcheck\s*\(", body)) != len(re.findall(rf"constraint ck_{table}_\w+ check\s*\(", body)):
        report("DB010 every CHECK needs ck_<table>_<purpose>")
    if {"deleted", "is_deleted"} & columns.keys():
        report("DB002 soft delete column")
    key = KEYS.get(table, "id")
    if not (re.search(rf"\bprimary key\s*\(\s*{key}\s*\)", body)
            or "primary key" in columns.get(key, "")):
        report(f"DB004 expected primary key {key}")
    for name in ("created_at", "updated_at"):
        if name not in columns:
            report(f"DB005 missing {name}")
        elif not re.match(r"timestamp\(6\)(?: without time zone)? not null\b", columns[name]):
            report(f"DB006 invalid {name}")
    for name, definition in columns.items():
        if name.endswith("_minor") and not definition.startswith("bigint "):
            report(f"DB007 {name} must be BIGINT")
        if name in {"amount", "fee", "price", "balance"} or name.endswith("_amount"):
            report(f"DB008 monetary column {name} needs _minor")
        width = next((size for size, fields in FIELDS.items() if name in fields), None)
        if width is None and name.endswith(("_digest", "_hash")):
            width = 64
        if width and not definition.startswith(f'varchar({width}) collate "c"'):
            report(f"DB013 expected VARCHAR({width}) with C collation for {name}")
        if len(name.encode()) > 63:
            report(f"DB011 column name too long: {name}")
    if "row_version" in columns:
        bounded = (
            re.search(r"\brow_version\s*>=?\s*0\b", body)
            or "row_version = case when state = 'init' then 0 else 1 end" in body
            or (table == "payment_input" and "row_version = 0" in body and "row_version = 1" in body)
        )
        if not columns["row_version"].startswith("bigint not null") or not bounded:
            report("DB009 expected nonnegative BIGINT row_version")


def main():
    errors = []
    tables, names, unique, indexes = set(), set(), {}, {}
    snapshots = {}
    sources = sorted(ROOT.glob("loadup-pay-*/**/src/main/resources/db/migration/pay/*/*/*.sql"))
    for path in sources:
        domain = path.parent.name
        source = path.read_text(encoding="utf-8")
        relative = "loadup-pay/" + path.relative_to(ROOT).as_posix()
        snapshots[relative] = (domain, source)
        sql = re.sub(r"--[^\n]*|/\*.*?\*/", " ", source, flags=re.S)
        for statement in sql.split(";"):
            sql_text = " ".join(statement.lower().split())
            if re.search(r"\b(foreign key|references)\b", sql_text):
                errors.append(f"{relative}: DB003 foreign key")
            if not re.match(r"create (?:unique )?(?:table|index)\b", sql_text):
                continue
            table = TABLE.fullmatch(sql_text)
            index = INDEX.fullmatch(sql_text)
            if table:
                name, body = table.groups()
                tables.add(name)
                for match in re.finditer(r"\b(?:state|status)\s*(?:IN\s*\([^)]+\)|=\s*'[^']+')", statement, re.I):
                    for code in re.findall(r"'([^']+)'", match[0]):
                        if code != code.upper():
                            errors.append(f"{name}: DB017 state literal must be uppercase: {code}")
                check_table(domain, name, body, lambda msg: errors.append(f"{relative}: {name}: {msg}"))
                constraints = re.findall(r"\bconstraint (\w+)", body)
                if len(set(constraints)) != len(constraints):
                    errors.append(f"{name}: DB012 duplicate constraint")
                for constraint in constraints:
                    if not constraint.startswith((f"pk_{name}", f"uk_{name}_", f"ck_{name}_")) or len(constraint.encode()) > 63:
                        errors.append(f"{name}: DB010/011 invalid constraint {constraint}")
                for key in re.findall(r"constraint (\w+) (?:primary key|unique)\b", body):
                    unique[domain, key] = name
            elif index:
                is_unique, name, owner, definition = index.groups()
                if is_unique:
                    unique[domain, name] = owner
                prefix = ("uk_" if is_unique else "ix_") + owner + "_"
                if not name.startswith(prefix) and (domain, owner, name) != (
                        "payment", "loadup_task", "ix_payment_failed_recovery_task"):
                    errors.append(f"{relative}: DB010 invalid index {name}")
                signature = (domain, owner, re.sub(r"\s*([(),])\s*", r"\1", definition))
                if signature in indexes:
                    errors.append(f"{name}: DB012 duplicates {indexes[signature]}")
                indexes[signature] = name
            else:
                errors.append(f"{relative}: unsupported DDL {sql_text[:80]}")
                continue
            if len(name.encode()) > 63 or (domain, name) in names:
                errors.append(f"{relative}: DB011/012 duplicate or oversized name {name}")
            names.add((domain, name))

    if not tables or not KEYS.keys() <= tables:
        errors.append("Missing Pay migration sources or refund tables")
    writes = inserts = conflicts = 0
    for path in ROOT.glob("loadup-pay-*/**/src/main/java/**/*.java"):
        source = path.read_text(encoding="utf-8")
        # Join adjacent literal fragments, retaining line offsets for diagnostics.
        joined = re.sub(r'"(\s*)\+(\s*)"', r'\1\2', source)
        for match in INSERT.finditer(joined):
            if match[1].lower() not in tables:
                continue
            inserts += 1
            fields = {item.strip().lower() for item in match[2].split(",")}
            if not {"created_at", "updated_at"} <= fields:
                errors.append(f"{path.relative_to(ROOT)}: DB019 missing INSERT audit fields on {match[1]}")
        for match in UPDATE.finditer(joined):
            if match[1].lower() not in tables:
                continue
            writes += 1
            if re.search(r"\bcreated_at\s*=", match[2], re.I):
                errors.append(f"{path.relative_to(ROOT)}: DB019 rewrites created_at on {match[1]}")
            if not re.search(r"\bupdated_at\s*=", match[2], re.I):
                line = joined.count("\n", 0, match.start()) + 1
                errors.append(f"{path.relative_to(ROOT)}:{line}: DB014 missing updated_at on {match[1]}")
        domain = path.relative_to(ROOT).parts[0].removeprefix("loadup-pay-")
        for match in CONFLICT.finditer(source):
            conflicts += 1
            name = match[1]
            owner = unique.get((domain, name))
            target = re.match(r',\s*"{1,3}\s*INSERT INTO (\w+)', source[match.end():], re.I)
            if not owner or (target and target[1].lower() != owner):
                errors.append(f"{path.relative_to(ROOT)}: DB015 missing or mismatched conflict key {name}")
    if not writes or not inserts or not conflicts:
        errors.append("Incomplete Pay JDBC scan")

    # CI checks out only Pay. The full exporter additionally verifies Framework and Modules.
    for path in (ROOT / "deploy/sql/postgresql").glob("*.sql"):
        text = path.read_text(encoding="utf-8")
        for relative in re.findall(r"^-- BEGIN (loadup-pay/[^\n]+)$", text, re.M):
            expected = snapshots.pop(relative, None)
            if not expected or expected[0] != path.stem:
                errors.append(f"{path.name}: DB016 unexpected migration {relative}")
                continue
            source = expected[1]
            digest = hashlib.sha256(source.encode()).hexdigest()
            section = f"-- BEGIN {relative}\n-- SHA-256: {digest}\n{source}"
            if not section.endswith("\n"):
                section += "\n"
            if section + f"-- END {relative}\n" not in text:
                errors.append(f"{path.name}: DB016 stale migration {relative}")
    errors.extend(f"DB016 missing deployment migration {name}" for name in snapshots)
    check_operations(tables, indexes, errors)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"Pay schema: {len(tables)} tables, {len(indexes)} indexes, {inserts} inserts, {writes} JDBC updates, "
          f"{conflicts} key references, {len(sources)} migrations.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
