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

    # ---- Table 6: coverage and first-attempt success from the run logs ----
    # Throughput is the per-hour average of the 24-hour campaign, whose segment
    # logs are not shipped; every other cell is recomputed from the one-hour
    # log of each harness method in evaluation/rq4-logs/.
    head, t6 = read_tsv("evaluation", "table6-coverage.tsv")
    t6 = [dict(zip(head, r)) for r in t6]
    cat_names6 = ["json", "date_time", "math", "core", "aggregate", "window"]
    logs = {row["approach"]: row for row in t6}
    for method, logname in (("NoREC", "NoREC_RQ4.log"), ("TLP", "TLP_RQ4.log"),
                            ("CoDDTest", "CoDDTest_RQ4.log"), ("PST", "PST_RQ4.log")):
        text = open(path("evaluation", "rq4-logs", logname), encoding="utf-8",
                    errors="replace").read()
        final = text.split("=== Final Statistics ===")[-1]
        succ = float(re.search(r"Success rate\s*:\s*([\d.]+)%", final).group(1))
        cat = {}
        for line in final.splitlines():
            m = re.match(r"^(DATE_TIME|AGGREGATE|WINDOW|MATH|JSON|CORE)\s*:\s*(\d+)\s*/\s*(\d+)",
                         line.strip())
            if m:
                cat[m.group(1).lower()] = int(m.group(2))
        check("Table 6 first-attempt success, " + method,
              round(succ, 2), float(logs[method]["first_attempt_pct"]))
        check("Table 6 matched counts, " + method,
              [cat.get(c, 0) for c in cat_names6],
              [int(logs[method]["matched_" + c]) for c in cat_names6])
    for row in t6:
        total = sum(int(row["matched_" + c]) for c in cat_names6)
        check("Table 6 matched total, " + row["approach"], total, int(row["matched_total"]))
        check("Table 6 match rate, " + row["approach"],
              round(total / 132 * 100, 2), float(row["match_rate_pct"]))
    pst = logs["PST"]
    check("Section 5.4 '122 of 132'", int(pst["matched_total"]), 122)
    best = max(float(r["match_rate_pct"]) for r in t6 if r["approach"] != "PST")
    check("Section 5.4 first delta (match rate)",
          round(float(pst["match_rate_pct"]) - best, 2), 43.18)
    best_succ = max(float(r["first_attempt_pct"]) for r in t6 if r["approach"] != "PST")
    check("Section 5.4 second delta (first-attempt success)",
          round(float(pst["first_attempt_pct"]) - best_succ, 2), 16.39)
    check("Section 5.4 '4.3M successful of 6.0M'",
          round(6.0 * float(pst["first_attempt_pct"]) / 100, 1), 4.3)
    # Throughput is the per-hour average over the 24-hour campaign that restarted
    # after out-of-memory kills; those segment logs are not shipped, so the column
    # is reported as information next to what the shipped one-hour logs show.
    hour = []
    for method, logname in (("NoREC", "NoREC_RQ4.log"), ("TLP", "TLP_RQ4.log"),
                            ("CoDDTest", "CoDDTest_RQ4.log"), ("PST", "PST_RQ4.log")):
        text = open(path("evaluation", "rq4-logs", logname), encoding="utf-8",
                    errors="replace").read()
        gen = int(re.search(r"Total generated SQL\s*:\s*(\d+)", text).group(1))
        secs = float(re.search(r"Total time \(seconds\)\s*:\s*([\d.]+)", text).group(1))
        hour.append(method + ": paper=" + logs[method]["throughput_m_per_h"]
                    + "M/h, one-hour log=" + format(gen / secs * 3600 / 1e6, ".2f") + "M/h")
    print("INFO  Table 6 throughput column (not recomputable from the shipped logs): "
          + "; ".join(hour))

    # ---- Fig. 2(a): plotted series against the shipped logs ---------------
    head, f2a = read_tsv("evaluation", "fig2a-coverage-over-time.tsv")
    series = {}
    for row in f2a:
        series.setdefault(row[0], {})[int(row[1])] = float(row[2])
    for method, key in (("NoREC", "NoREC"), ("TLP", "TLP"),
                        ("CoDDTest", "CODDTest"), ("PST", "PST")):
        check("Fig. 2(a) samples, " + method, len(series[key]), 13)
        check("Fig. 2(a) endpoint at 60 min equals the Table 6 match rate, " + method,
              series[key][60], float(logs[method]["match_rate_pct"]))
    check("Fig. 2(a) PST first sample", series["PST"][5], 91.67)
    check("Fig. 2(a) PST at 10 min", series["PST"][10], 92.42)
    check("Fig. 2(a) PST plateau", series["PST"][15], 92.42)
    # The PST series is also checked sample by sample against its shipped run: the
    # coverage blocks in the log are 121 of 132 at 300 s and 122 from 600 s on.
    pst_log = open(path("evaluation", "rq4-logs", "PST_RQ4.log"), encoding="utf-8",
                   errors="replace").read()
    pst_samples = {}
    for block in re.finditer(r"=== Coverage at (\d+)\.\d+ seconds.*?===\n(.*?)"
                             r"(?==== Coverage at|=== Final)", pst_log, re.S):
        covered = sum(int(m.group(2)) for m in re.finditer(
            r"^(DATE_TIME|AGGREGATE|WINDOW|MATH|JSON|CORE)\s*:\s*(\d+)\s*/",
            block.group(2), re.M))
        pst_samples[int(block.group(1)) // 60] = round(covered / 132 * 100, 2)
    pst_samples.setdefault(0, 0.0)  # the log starts at 300 s; the plot starts at 0
    check("Fig. 2(a) PST series against PST_RQ4.log",
          [series["PST"][m] for m in range(0, 61, 5)],
          [pst_samples[int(m)] for m in range(0, 61, 5)])

    # ---- EET row: Table 6 and Fig. 2(a) from the EET package export -------
    # eet-24h/ holds the EET adaptation and its coverage export for one continuous
    # 24-hour run. The export has no query counters, so throughput and first-attempt
    # success stay transcribed; the coverage cells and the plotted samples recompute.
    with open(path("eet-24h", "paper", "comparison.csv"), encoding="utf-8") as handle:
        eet_csv = {r["method"]: r for r in csv.DictReader(handle)}["EET"]
    for field, key in (("throughput_million_queries_per_hour", "throughput_m_per_h"),
                       ("first_attempt_success_pct", "first_attempt_pct"),
                       ("match_rate_pct", "match_rate_pct")):
        check("EET package agrees with Table 6, " + key,
              float(eet_csv[field]), float(logs["EET"][key]))
    with open(path("eet-24h", "data", "coverage.csv"), encoding="utf-8") as handle:
        cov = list(csv.DictReader(handle))
    snaps = [r for r in cov if r["record_type"] == "snapshot"]
    final = [r for r in cov if r["record_type"] == "final"][0]
    eet_cats = {"json": "json", "date_time": "date_time", "math": "math",
                "core": "core", "aggregate": "aggregate", "window": "window"}
    check("Table 6 matched counts, EET (from the coverage export)",
          [int(final[c + "_covered"]) for c in [eet_cats[c] for c in cat_names6]],
          [int(logs["EET"]["matched_" + c]) for c in cat_names6])
    check("Table 6 matched total, EET (from the coverage export)",
          int(final["covered_functions"]), int(logs["EET"]["matched_total"]))
    check("Table 6 match rate, EET (from the coverage export)",
          round(float(final["coverage_pct"]), 2), float(logs["EET"]["match_rate_pct"]))
    check("Section 5.4 '65 of 132'", int(final["covered_functions"]), 65)
    check("Fig. 2(a) samples, EET", len(series["EET"]), 13)
    plotted = []
    for minute in range(0, 61, 5):
        nearest = min(snaps, key=lambda r: abs(float(r["elapsed_seconds"]) - minute * 60))
        plotted.append(round(float(nearest["coverage_pct"]), 2))
    check("Fig. 2(a) EET series, nearest snapshot to each 5-minute mark",
          plotted, [series["EET"][m] for m in range(0, 61, 5)])
    # eet-24h/results.py reads the shipped gzip log of the same run and prints the row.
    import subprocess
    run = subprocess.run([sys.executable, path("eet-24h", "results.py")],
                         capture_output=True, text=True, check=True).stdout
    numbers = {}
    for line in run.splitlines():
        if line.startswith("Seconds:"):
            numbers["sql"] = int(line.split("SQL:")[1].split()[0])
            numbers["ok"] = int(line.split("Successful:")[1].split()[0])
        if line.startswith("First attempts:"):
            numbers["first"] = int(line.split(":")[1])
        if line.startswith("SQL/h:"):
            numbers["rate"] = round(float(line.split()[1]) / 1e6, 2)
            numbers["exec"] = round(float(line.split("Execution success:")[1].rstrip("%")), 2)
    check("EET statements in the run log", numbers["sql"], 7377237)
    check("EET successful statements in the run log", numbers["ok"], 6108357)
    check("EET first attempts in the run log", numbers["first"], 291339)
    check("EET throughput from the run log", numbers["rate"], 0.31)
    check("EET execution success from the run log", numbers["exec"], 82.80)
    row = [f.strip() for f in
           next(l for l in run.splitlines() if l.startswith("EET |")).split("|")]
    check("EET row from the run log: throughput and first-attempt success",
          [float(row[1]), float(row[2].rstrip("%"))],
          [float(logs["EET"]["throughput_m_per_h"]), float(logs["EET"]["first_attempt_pct"])])
    check("EET row from the run log: per-category cells", row[3:9],
          [logs["EET"]["matched_" + c] + "/" + {"json": "32", "date_time": "7", "math": "29",
                                                "core": "51", "aggregate": "12",
                                                "window": "1"}[c] for c in cat_names6])
    check("EET row from the run log: match rate", float(row[9].rstrip("%")),
          float(logs["EET"]["match_rate_pct"]))

    # ---- Fig. 2(b): the two root-cause lists -----------------------------
    head, ov = read_tsv("evaluation", "fig2b-overlap-sqlite-3.30.1.tsv")
    ov = [dict(zip(head, r)) for r in ov if r[0] in ("baseline", "pst", "venn")]
    roots = {"baseline": [r for r in ov if r["group"] == "baseline"],
             "pst": [r for r in ov if r["group"] == "pst"]}
    check("Fig. 2(b) baseline root causes",
          sum(int(r["logic_roots"]) for r in roots["baseline"]), 8)
    check("Fig. 2(b) PST root causes",
          sum(int(r["logic_roots"]) for r in roots["pst"]), 13)
    venn = {r["root_cause"]: int(r["reports"]) for r in ov if r["group"] == "venn"}
    check("Fig. 2(b) regions (baseline only / pair / PST only)",
          [venn["baseline_only"], venn["analogous_pair"], venn["pst_only"]], [7, 1, 12])
    check("Fig. 2(b) baseline side = only + pair",
          venn["baseline_only"] + venn["analogous_pair"], venn["baseline_total"])
    check("Fig. 2(b) PST side = pair + only",
          venn["analogous_pair"] + venn["pst_only"], venn["pst_total"])
    # Section 5.4: "Of the 13 PST bugs, 5 correspond to entries in the PST campaign
    # reported in Section 5.2". A root carries bug ids in its reports cell when that
    # report is one of the archived bugs; the ids must exist in bugs.csv.
    archived = {b["id"] for b in bugs if b["dbms"] == "SQLite"}
    mapped = [r for r in roots["pst"] if re.fullmatch(r"[\d,]+", r["reports"])]
    check("Section 5.4 PST roots that are archived bugs.csv reports", len(mapped), 5)
    for row in mapped:
        for bug_id in row["reports"].split(","):
            check("Fig. 2(b) " + row["root_cause"] + " points at SQLite bug " + bug_id,
                  bug_id in archived, True)
    clause = [r for r in roots["pst"] if r["reports"].endswith(".md")]
    check("Fig. 2(b) clause-level roots with an archived description", len(clause), 4)
    for row in clause:
        check("Fig. 2(b) " + row["root_cause"] + " description exists",
              os.path.exists(path(row["reports"])), True)

    # ---- Table 7: introduction years -------------------------------------
    head, t7 = read_tsv("evaluation", "table7-bug-age.tsv")
    t7 = [dict(zip(head, r)) for r in t7]
    logic_by_dbms = {}
    for b in logic:
        logic_by_dbms[b["dbms"]] = logic_by_dbms.get(b["dbms"], 0) + 1
    for row in t7:
        check("Table 7 found, " + row["dbms"],
              int(row["found"]), logic_by_dbms.get(row["dbms"], 0))
        check("Table 7 split, " + row["dbms"],
              int(row["before_2020"]) + int(row["from_2020_to_2026"]), int(row["found"]))
    check("Table 7 totals",
          [sum(int(r["found"]) for r in t7),
           sum(int(r["before_2020"]) for r in t7),
           sum(int(r["from_2020_to_2026"]) for r in t7)], [41, 18, 23])
    check("Table 7 earliest year over all rows",
          min(int(r["earliest_year"]) for r in t7), 2010)

    # ---- the two archived listings ---------------------------------------
    for name, want in (("listing-rtree-tlp.sql", ("1, 1, 1, 0",)),
                       ("listing-sign-pair.sql", ("0.0", "1.0"))):
        text = open(path("cases", "sqlite3", name), encoding="utf-8").read()
        check("Listing archive carries the observed values, " + name,
              all(w in text for w in want), True)

    print()
    if FAILS:
        print(str(len(FAILS)) + " check(s) failed: " + ", ".join(FAILS))
        return 1
    print("all checks passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
