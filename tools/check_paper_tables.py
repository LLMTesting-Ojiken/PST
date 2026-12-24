#!/usr/bin/env python3
"""Recompute every machine-checkable number in the paper from the artifact files.

Each check prints the recomputed value next to the value printed in the paper and
a PASS/FAIL marker. Run from the repository root:

    python3 tools/check_paper_tables.py

Exit status is 1 if any check fails, so the script can be used in CI.

Files read (all shipped in this artifact):
  rules/pst-function-equivalence-rules.tsv   Table 2, the 218 SQLite rewrite rules
  rules/pst-function-parameter-laws.tsv      Section 5.1 law counts
  rules/pst-parameter-ranges.tsv             Section 5.1 argument-range counts
  rules/pst-{mysql,tidb,crdb}-{laws,ranges,rules}.tsv
  src/.../PST_F/EXAM/FunctionCoverageTracker.java   Table 6 category totals
  bugs/bugs.csv                              Tables 3, 4, 5(c) and the catalog
  bugs/sqlite-logic-profile.tsv              Table 5(a)

Numbers that come from the campaign runs rather than from a repository file
(throughput, first-attempt success, per-method coverage, bug introduction years,
bug overlap) are not checked here; see README.md for how they are produced.
"""

import csv
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FAILS = []


def path(*parts):
    return os.path.join(ROOT, *parts)


def read_tsv(*parts, skip_comment="#"):
    with open(path(*parts), encoding="utf-8") as handle:
        rows = [r for r in csv.reader(handle, delimiter="\t")
                if r and not r[0].startswith(skip_comment)]
    return rows[0], rows[1:]


def check(label, got, want):
    ok = got == want
    print(("PASS  " if ok else "FAIL  ") + label + ": artifact=" + str(got)
          + " paper=" + str(want))
    if not ok:
        FAILS.append(label)


def main():
    # ---- Table 2 and the SQLite rule file -------------------------------
    _, sqlite_rules = read_tsv("rules", "pst-function-equivalence-rules.tsv")
    rewrite = [r for r in sqlite_rules if r[4] in ("E1", "E2", "E3")]
    assertions = [r for r in sqlite_rules if r[4] == "E4"]
    check("SQLite rewrite rules (E1-E3)", len(rewrite), 218)
    check("regression assertions (E4)", len(assertions), 32)

    labels = ["E1", "E2", "E3"]
    tiers = ranks = ["T1", "T2", "T3", "T4", "T5", "T6"]
    paper_rows = {"E1": [65, 1, 16, 29, 3, 3, 117],
                  "E2": [36, 3, 30, 0, 3, 0, 72],
                  "E3": [15, 0, 13, 0, 1, 0, 29]}
    col_tot = [0] * 6
    for label in labels:
        row = [sum(1 for r in rewrite if r[4] == label and r[6] == t) for t in tiers]
        row.append(sum(row))
        for i, v in enumerate(row[:-1]):
            col_tot[i] += v
        check("Table 2 row " + label, row, paper_rows[label])
    check("Table 2 column totals", col_tot, [116, 4, 59, 29, 7, 3])
    check("Table 2 grand total", sum(col_tot), 218)

    # ---- Section 5.1 repository size ------------------------------------
    _, laws = read_tsv("rules", "pst-function-parameter-laws.tsv")
    _, ranges = read_tsv("rules", "pst-parameter-ranges.tsv")
    per_engine = {"mysql": ([92], [12], [], 73, 48),
                  "tidb": (None, None, None, 66, 47),
                  "crdb": (None, None, None, 56, 38)}
    _, m_laws = read_tsv("rules", "pst-mysql-laws.tsv")
    _, m_ranges = read_tsv("rules", "pst-mysql-ranges.tsv")
    _, m_rules = read_tsv("rules", "pst-mysql-rules.tsv")
    _, t_laws = read_tsv("rules", "pst-tidb-laws.tsv")
    _, t_ranges = read_tsv("rules", "pst-tidb-ranges.tsv")
    _, t_rules = read_tsv("rules", "pst-tidb-rules.tsv")
    _, c_laws = read_tsv("rules", "pst-crdb-laws.tsv")
    _, c_ranges = read_tsv("rules", "pst-crdb-ranges.tsv")
    _, c_rules = read_tsv("rules", "pst-crdb-rules.tsv")

    check("laws, all four engines", len(laws) + len(m_laws) + len(t_laws) + len(c_laws), 429)
    check("argument ranges, all four engines",
          len(ranges) + len(m_ranges) + len(t_ranges) + len(c_ranges), 55)
    check("rewrite rules, all four engines",
          len(rewrite) + len(m_rules) + len(t_rules) + len(c_rules), 413)
    check("SQLite laws", len(laws), 161)
    check("MySQL laws", len(m_laws), 92)
    check("TiDB laws", len(t_laws), 93)
    check("CockroachDB laws", len(c_laws), 83)
    check("SQLite ranges", len(ranges), 20)
    check("MySQL ranges", len(m_ranges), 12)
    check("TiDB ranges", len(t_ranges), 12)
    check("CockroachDB ranges", len(c_ranges), 11)
    check("MySQL rules", len(m_rules), 73)
    check("TiDB rules", len(t_rules), 66)
    check("CockroachDB rules", len(c_rules), 56)
    for name, rules in (("MySQL", m_rules), ("TiDB", t_rules), ("CockroachDB", c_rules)):
        check(name + " distinct function names in the rule file",
              len({r[0].upper() for r in rules}), {"MySQL": 48, "TiDB": 47, "CockroachDB": 38}[name])
    check("SQLite distinct function names in the rule file",
          len({r[0].upper() for r in rewrite} | {r[0].upper() for r in assertions}), 136)

    # ---- Table 6 inventory totals ---------------------------------------
    java = open(path("src", "sqlancer", "sqlite3", "oracle", "FRT", "PST_F", "EXAM",
                     "FunctionCoverageTracker.java"), encoding="utf-8").read()
    cats = {}
    for name, body in re.findall(r"functions\.put\(Category\.(\w+),\s*Arrays\.asList\((.*?)\)\);", java, re.S):
        cats[name] = re.findall(r'"([^"]+)"', body)
    totals = {"JSON": len(cats.get("JSON", [])), "DATE_TIME": len(cats.get("DATE_TIME", [])),
              "MATH": len(cats.get("MATH", [])), "CORE": len(cats.get("CORE", [])),
              "AGGREGATE": len(cats.get("AGGREGATE", [])), "WINDOW": len(cats.get("WINDOW", []))}
    paper_totals = {"JSON": 32, "DATE_TIME": 7, "MATH": 29, "CORE": 51, "AGGREGATE": 12, "WINDOW": 1}
    for key in paper_totals:
        check("Table 6 entries, " + key, totals[key], paper_totals[key])
    check("Table 6 entries, total", sum(totals.values()), 132)
    flat = [f.lower() for names in cats.values() for f in names]
    check("inventory entries counting max/min twice and over once", len(flat), 132)
    check("inventory distinct names", len(set(flat)), 130)

    # ---- Tables 3, 4, 5(c) ----------------------------------------------
    with open(path("bugs", "bugs.csv"), encoding="utf-8") as handle:
        bugs = list(csv.DictReader(handle))
    check("bugs in bugs.csv", len(bugs), 52)
    check("new reports", sum(1 for b in bugs if b["new_bug"] == "New"), 46)
    check("duplicates", sum(1 for b in bugs if b["new_bug"] == "Duplicated"), 6)
    for engine, want in (("SQLite", 21), ("MySQL", 10), ("CockroachDB", 11), ("TiDB", 10)):
        check("reports, " + engine, sum(1 for b in bugs if b["dbms"] == engine), want)
    for kind, want in (("Logic Bug", 41), ("Enhancement", 9), ("Crash", 2)):
        check("type, " + kind, sum(1 for b in bugs if b["type"] == kind), want)
    for status, want in (("Fixed", 23), ("Verified", 29)):
        check("status, " + status, sum(1 for b in bugs if b["status"] == status), want)

    # Table 3 matrix: logic / enhancement / crash / fixed / verified per engine
    paper_t3 = {"SQLite": [12, 8, 1, 12, 9], "MySQL": [10, 0, 0, 2, 8],
                "CockroachDB": [9, 1, 1, 4, 7], "TiDB": [10, 0, 0, 5, 5]}
    for engine, want in paper_t3.items():
        sub = [b for b in bugs if b["dbms"] == engine]
        got = [sum(1 for b in sub if b["type"] == "Logic Bug"),
               sum(1 for b in sub if b["type"] == "Enhancement"),
               sum(1 for b in sub if b["type"] == "Crash"),
               sum(1 for b in sub if b["status"] == "Fixed"),
               sum(1 for b in sub if b["status"] == "Verified")]
        check("Table 3 row " + engine, got, want)

    # Table 4: the 23 bugs with a landed fix
    paper_t4 = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 20, 21, 22, 23, 34, 35, 36, 37, 40, 43, 45, 47, 48]
    check("Table 4 fixed bug IDs", sorted(int(b["id"]) for b in bugs if b["status"] == "Fixed"),
          sorted(paper_t4))

    # Table 5(c): component attribution over the logic bugs only
    paper_t5c = {"SQLite": [9, 3], "MySQL": [5, 5], "CockroachDB": [0, 9], "TiDB": [2, 8]}
    for engine, want in paper_t5c.items():
        sub = [b for b in bugs if b["dbms"] == engine and b["type"] == "Logic Bug"]
        got = [sum(1 for b in sub if b["component"] == "C5"),
               sum(1 for b in sub if b["component"] == "C6")]
        check("Table 5(c) row " + engine, got, want)
    logic = [b for b in bugs if b["type"] == "Logic Bug"]
    check("Table 5(c) totals",
          [sum(1 for b in logic if b["component"] == "C5"),
           sum(1 for b in logic if b["component"] == "C6")], [16, 25])

    # ---- Table 5(a): SQLite logic bugs by function category --------------
    _, prof = read_tsv("bugs", "sqlite-logic-profile.tsv")
    cat_names = ["JSON", "DATE_TIME", "MATH", "CORE", "AGGREGATE", "WINDOW", "OTHER"]
    col = [0] * len(cat_names)
    sqlite_logic = sorted(int(b["id"]) for b in bugs
                          if b["dbms"] == "SQLite" and b["type"] == "Logic Bug")
    check("Table 5(a) row IDs", sorted(int(r[0]) for r in prof), sqlite_logic)
    for row in prof:
        for i, name in enumerate(cat_names):
            if row[1 + i] == "1":
                col[i] += 1
    check("Table 5(a) column totals", col, [1, 0, 2, 5, 3, 1, 2])

    # ---- arity table (b) -------------------------------------------------
    arity = [0, 0, 0, 0]  # 1, 2, 3 arguments, then N/A
    for row in prof:
        arity[{"1": 0, "2": 1, "3": 2, "NA": 3}[row[-1].strip()]] += 1
    check("Table 5(b) SQLite row", arity, [5, 4, 1, 2])

    print()
    if FAILS:
        print(str(len(FAILS)) + " check(s) failed: " + ", ".join(FAILS))
        return 1
    print("all checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
