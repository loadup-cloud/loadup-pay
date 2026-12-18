#!/usr/bin/env python3
"""Summarize five psql -XqAt JSON plans without printing SQL literals or customer data."""
import argparse
import json
from pathlib import Path

EXPECTED = (
    "ix_payment_order_unknown_window",
    "ix_payment_refund_order_unknown_window",
    "ix_payment_channel_transaction_claim_window",
    "ix_payment_attempt_unresolved_window",
    "ix_payment_refund_order_submitted_window",
)


def read_plans(text):
    decoder = json.JSONDecoder()
    remaining = text.strip()
    while remaining:
        document, end = decoder.raw_decode(remaining)
        if not isinstance(document, list) or len(document) != 1 or "Plan" not in document[0]:
            raise ValueError("Expected one EXPLAIN (FORMAT JSON) document per statement")
        yield document[0]["Plan"]
        remaining = remaining[end:].lstrip()


def nodes(plan):
    yield plan
    for child in plan.get("Plans", []):
        yield from nodes(child)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    args = parser.parse_args()
    plans = list(read_plans(args.file.read_text(encoding="utf-8")))
    if len(plans) != len(EXPECTED):
        parser.error(f"Expected {len(EXPECTED)} plans in payment-plans.sql order")
    for expected, plan in zip(EXPECTED, plans):
        steps = list(nodes(plan))
        used = any(step.get("Index Name") == expected for step in steps)
        sorts = sum("Sort" in step["Node Type"] for step in steps)
        scans = sum(step["Node Type"] == "Seq Scan" for step in steps)
        print(f"{expected} used={used} sorts={sorts} sequential_scans={scans} "
              f"estimated_rows={plan['Plan Rows']} estimated_cost={plan['Total Cost']}")


if __name__ == "__main__":
    main()
