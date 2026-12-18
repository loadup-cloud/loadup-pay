"""Static checks for the role matrix, lifecycle coverage and Payment query paths."""
import json
from collections import Counter
import re

from database_policy import DELETABLE, ROOT, SQL, inventory, render

# Keys, ordering and predicates are part of the repository query contract.
ACCESS_PATHS = {
    "payment_order_unknown_window": ("payment_order", "(first_unknown_at,id)where state in('unknown','closing')"),
    "payment_refund_order_unknown_window": ("payment_refund_order", "(first_unknown_at,id)where state='unknown'"),
    "payment_channel_transaction_claim_window": (
        "payment_channel_transaction_claim", "(channel,account_scope_hash,succeeded_at,id)"),
    "payment_attempt_unresolved_window": (
        "payment_attempt", "(channel,account_scope_hash,submission_started_at,id)"
        "where submission_started_at is not null and no_collection_evidence_id is null"),
    "payment_refund_order_submitted_window": (
        "payment_refund_order", "(channel,account_scope_hash,submission_started_at,id)"
        "where submission_started_at is not null"),
    "payment_input_expiry": ("payment_input", "(expires_at,id)where redacted_at is null"),
}


def compact(value):
    return re.sub(r"\s+", "", value.lower())


def check_operations(tables, indexes, errors):
    groups = json.loads((SQL / "lifecycle.json").read_text(encoding="utf-8"))
    classified = Counter(name for group in groups.values() for name in group)
    if classified != Counter(tables) or groups.get("sensitive") != ["payment_input"]:
        errors.append(f"DB020 lifecycle missing/duplicate/unknown: {sorted(set(tables) ^ set(classified))}, "
                      f"duplicates: {[name for name, count in classified.items() if count > 1]}")
    if tables & DELETABLE:
        errors.append("DB021 Pay tables must never allow runtime DELETE")
    inventory_by_app = inventory()
    if not tables <= {name for names in inventory_by_app.values() for name in names}:
        errors.append("DB021 missing Pay table in grant inventory")
    for app, names in inventory_by_app.items():
        grants = render(app, "pay_schema", "pay_runtime", grant=True)
        for name in names:
            line = next((line for line in grants.splitlines() if line.startswith("GRANT ")
                         and f'."{name}" TO ' in line), "")
            if not line or any(word in line for word in ("TRUNCATE", "ALL PRIVILEGES", "GRANT OPTION")):
                errors.append(f"DB021 missing or unsafe grant for {app}/{name}")
            if ("DELETE" in line) != (name in DELETABLE):
                errors.append(f"DB021 incorrect DELETE policy on {name}")
            if name == "payment_input" and "UPDATE (state, bound_attempt_id, row_version, updated_at)" not in line:
                errors.append("DB021 runtime must not rewrite payment_input ciphertext")
    prod = ROOT / "deploy/config/prod"
    if "SPRING_FLYWAY_ENABLED=false" not in (prod / "common.env").read_text().splitlines():
        errors.append("DB021 production runtime must not run Flyway")
    for path in prod.glob("*/config.env"):
        if re.search(r"^(?:\w+_JDBC_USERNAME=(?:admin|postgres)\s*$|SPRING_FLYWAY_)", path.read_text(), re.I | re.M):
            errors.append(f"DB021 privileged login or Flyway override in {path.parent.name}")
    paths = {name: (owner, compact(spec)) for (domain, owner, spec), name in indexes.items()
             if domain == "payment"}
    for key, (owner, spec) in ACCESS_PATHS.items():
        if paths.get("ix_" + key) != (owner, compact(spec)):
            errors.append(f"DB022 query index mismatch: ix_{key}")
    operations = SQL / "operations"
    for filename in ("inventory.sql", "payment-plans.sql", "archive-candidates.sql", "payment-input-preview.sql"):
        sql = (operations / filename).read_text(encoding="utf-8")
        if re.search(r"\b(INSERT|UPDATE|DELETE|TRUNCATE|DROP|ALTER|GRANT|REVOKE|COPY|CALL|DO)\b", sql, re.I):
            errors.append(f"DB023 expected read-only SQL in {filename}")
    preview = (operations / "payment-input-preview.sql").read_text(encoding="utf-8")
    cleanup_sql = (operations / "payment-input-redaction.sql").read_text(encoding="utf-8")
    selection = preview.partition("candidates AS MATERIALIZED (")[2].partition("LIMIT 200")[0]
    if not selection or selection not in cleanup_sql:
        errors.append("DB023 preview and redaction predicates differ")
    cleanup = compact(cleanup_sql)
    for guard in ("limit 200", "for update of i skip locked", "x.confirmed", "x.cutoff <= x.now_at",
                  "i.expires_at < x.cutoff", "i.redacted_at is null", "p.terminal_evidence_id is not null",
                  "g.state = 'FENCED'", "r.no_collection_evidence_id is not null",
                  "set ciphertext = null, redacted_at = x.now_at, updated_at = x.now_at"):
        if compact(guard) not in cleanup:
            errors.append(f"DB023 missing redaction guard: {guard}")
