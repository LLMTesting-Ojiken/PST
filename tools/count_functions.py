#!/usr/bin/env python3
"""Recompute the two function counts the evaluation section quotes.

The paper states two numbers that look comparable but are not:

  * 136 distinct function names, taken from rules/pst-function-equivalence-rules.tsv
    (column "function", de-duplicated). This is the rule repository's coverage.
  * 132 entries, taken from the six category lists hardcoded in
    src/sqlancer/sqlite3/oracle/FRT/PST_F/EXAM/FunctionCoverageTracker.java
    (JSON 32 + Date&Time 7 + Math 29 + Core 51 + Aggregation 12 + Window 1).
    This is the denominator of the coverage experiment and counts *entries*,
    not distinct names.

This script prints both sets, their intersection, the two one-sided
differences, the duplicated entries, and the injectable subset, and writes
tools/function-inventory-diff.tsv so the arithmetic can be re-checked without
re-reading the paper.

Usage:  python3 tools/count_functions.py
"""

import collections
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RULES = os.path.join(ROOT, "rules", "pst-function-equivalence-rules.tsv")
TRACKER = os.path.join(
    ROOT,
    "src", "sqlancer", "sqlite3", "oracle", "FRT", "PST_F", "EXAM",
    "FunctionCoverageTracker.java",
)
OUT = os.path.join(ROOT, "tools", "function-inventory-diff.tsv")

# Entries of the tracker inventory that cannot host an injected call: session
# and auxiliary functions that take no injectable argument, the four JSON
# table-valued functions, and the "over" marker that the tracker's textual
# function-name matching credits WINDOW coverage to.
NOT_INJECTABLE = {
    "over",
    "changes",
    "total_changes",
    "last_insert_rowid",
    "load_extension",
    "sqlite_offset",
    "sqlite_source_id",
    "sqlite_version",
    "json_each",
    "json_tree",
    "jsonb_each",
    "jsonb_tree",
}


def rule_functions(path):
    """Distinct function names in the parameter-equivalence rule table."""
    with open(path, encoding="utf-8") as handle:
        lines = handle.read().strip().split("\n")
    header = lines[0].split("\t")
    column = header.index("function")
    names = set()
    for line in lines[1:]:
        if not line.strip():
            continue
        fields = line.split("\t")
        if len(fields) > column and fields[column]:
            names.add(fields[column])
    return names


def tracker_inventory(path):
    """The six category lists, in file order, as (category, [names])."""
    with open(path, encoding="utf-8") as handle:
        source = handle.read()
    pattern = r"functions\.put\(Category\.(\w+), Arrays\.asList\((.*?)\)\);"
    categories = []
    for category, body in re.findall(pattern, source, re.S):
        categories.append((category, re.findall(r'"([^"]+)"', body)))
    return categories


def main():
    if not os.path.exists(RULES):
        sys.exit("missing %s" % RULES)
    if not os.path.exists(TRACKER):
        sys.exit("missing %s" % TRACKER)

    rules = rule_functions(RULES)
    categories = tracker_inventory(TRACKER)
    entries = [name for _, names in categories for name in names]
    inventory = {name.lower() for name in entries}

    # The rule table spells function names in upper case and the tracker in
    # lower case, so every comparison below is case-insensitive.
    rules_lower = {name.lower() for name in rules}
    display_rule = {name.lower(): name for name in rules}

    duplicated = sorted(
        name for name, count in collections.Counter(
            name.lower() for name in entries
        ).items() if count > 1
    )
    rules_only = sorted(rules_lower - inventory, key=str.lower)
    inventory_only = sorted(inventory - rules_lower, key=str.lower)
    shared = rules_lower & inventory
    injectable = [name for name in entries if name.lower() not in NOT_INJECTABLE]

    print("rule repository (distinct function names): %d" % len(rules))
    for category, names in categories:
        print("  inventory %-11s %3d entries" % (category, len(names)))
    print("inventory (entries):                       %d" % len(entries))
    print("inventory (distinct names):                %d" % len(inventory))
    print("intersection:                              %d" % len(shared))
    print("in repository, absent from inventory:      %d" % len(rules_only))
    print("in inventory, absent from repository:      %d" % len(inventory_only))
    print("entries listed twice:                      %d %s" % (len(duplicated), duplicated))
    print("injectable entries:                        %d" % len(injectable))
    print()
    print("identity check: %d + %d = %d (repository)"
          % (len(shared), len(rules_only), len(shared) + len(rules_only)))
    print("identity check: %d + %d + %d = %d (inventory entries)"
          % (len(shared), len(inventory_only), len(duplicated),
             len(shared) + len(inventory_only) + len(duplicated)))
    print()
    print("in repository, absent from inventory:")
    print("  " + ", ".join(display_rule[name] for name in rules_only))
    print("in inventory, absent from repository:")
    print("  " + ", ".join(inventory_only))

    with open(OUT, "w", encoding="utf-8") as handle:
        handle.write(
            "function\tin_rule_repository\tin_coverage_inventory\tinjectable\tnote\n"
        )
        for name in sorted(rules_lower | inventory, key=str.lower):
            in_rules = "yes" if name in rules_lower else "no"
            in_inventory = "yes" if name in inventory else "no"
            is_injectable = "yes" if name not in NOT_INJECTABLE else "no"
            if name in duplicated:
                note = "listed once per category"
            elif name in NOT_INJECTABLE:
                note = "no injectable argument slot"
            elif in_rules and not in_inventory:
                note = "absent from the coverage inventory"
            elif in_inventory and not in_rules:
                note = "no equivalence rule yet"
            else:
                note = ""
            handle.write(
                "%s\t%s\t%s\t%s\t%s\n"
                % (name, in_rules, in_inventory, is_injectable, note)
            )
    print()
    print("wrote %s" % os.path.relpath(OUT, ROOT))


if __name__ == "__main__":
    main()
