#!/usr/bin/env python3
"""解析 EET 24h 日志，汇总成与 NoREC/TLP/CoDDTest/PST 同口径的指标。

口径：
- 吞吐：Total generated SQL / 小时
- 语句级成功率：Executed successfully / Total generated SQL
- 函数覆盖：六类（DATE_TIME/AGGREGATE/WINDOW/MATH/JSON/CORE）共 132 个函数，跨段求并集

用法：
    python3 parse_eet.py logs/eet_24h_20261128_160000.log
"""
import re
import sys
import csv
import os

CATS = ["DATE_TIME", "AGGREGATE", "WINDOW", "MATH", "JSON", "CORE"]
DENOM = {"DATE_TIME": 7, "AGGREGATE": 12, "WINDOW": 1, "MATH": 29, "JSON": 32, "CORE": 51}
SEGMENT_HEADER = re.compile(r"^===== SEGMENT (\d+)\b[^\n]*$", re.MULTILINE)
FINAL_FIELDS = {"Total generated SQL", "Executed successfully", "Execution failed",
                "Total time (seconds)"}


def parse_blocks(text):
    blocks = []
    cur = None
    for line in text.splitlines():
        line = line.rstrip()
        if line.startswith("=== Final Statistics ==="):
            if cur:
                blocks.append(cur)
            cur = {"hit": {}}
            continue
        if cur is None:
            continue
        m = re.match(r"\s*(Total generated SQL|Executed successfully|Execution failed"
                     r"|Total time \(seconds\)|Rounds|Bugs recorded|Rounds passed"
                     r"|Ctor-phase generated|Ctor-phase successful)\s*:\s*(\d+(?:\.\d+)?)", line)
        if m:
            key, val = m.group(1), m.group(2)
            cur[key] = float(val) if key == "Total time (seconds)" else int(val)
            continue
        m = re.match(r"HIT\s+(\w+)\s*:\s*(.*)$", line)
        if m:
            cat, rest = m.group(1), m.group(2).strip()
            cur["hit"].setdefault(cat, set())
            if rest:
                cur["hit"][cat].update(rest.split())
            continue
        m = re.match(r"(DATE_TIME|AGGREGATE|WINDOW|MATH|JSON|CORE)\s*:\s*(\d+)\s*/\s*(\d+)", line)
        if m:
            cur.setdefault("count", {})[m.group(1)] = int(m.group(2))
    if cur:
        blocks.append(cur)
    return [b for b in blocks if FINAL_FIELDS.issubset(b)]


def main(path):
    with open(path, encoding="utf-8", errors="replace") as log:
        parts = SEGMENT_HEADER.split(log.read())
    segments = []
    missing = []
    if len(parts) == 1:
        segments = list(enumerate(parse_blocks(parts[0]), 1))
    else:
        for number, content in zip(parts[1::2], parts[2::2]):
            finals = parse_blocks(content)
            if finals:
                segments.append((int(number), finals[-1]))
            else:
                missing.append(int(number))
    blocks = [block for _, block in segments]
    if missing:
        print(f"缺少最终统计的段: {', '.join(map(str, missing))}。"
              "以下结果仅汇总有最终统计的段。", file=sys.stderr)
    if not blocks:
        print("日志里没有找到 '=== Final Statistics ===' 块，任务可能还没跑完", file=sys.stderr)
        sys.exit(1)

    total = sum(b.get("Total generated SQL", 0) for b in blocks)
    ok = sum(b.get("Executed successfully", 0) for b in blocks)
    failed = sum(b.get("Execution failed", 0) for b in blocks)
    seconds = sum(b.get("Total time (seconds)", 0) for b in blocks)
    rounds = sum(b.get("Rounds", 0) for b in blocks)
    rounds_ok = sum(b.get("Rounds passed", 0) for b in blocks)
    round_rate = rounds_ok * 100.0 / rounds if rounds else 0.0
    bugs = sum(b.get("Bugs recorded", 0) for b in blocks)

    hours = seconds / 3600.0
    throughput = total / hours if hours > 0 else 0.0
    rate = ok * 100.0 / total if total else 0.0
    ctor_fields = {"Ctor-phase generated", "Ctor-phase successful"}
    has_ctor = all(ctor_fields.issubset(b) for b in blocks)
    ctor_total = sum(b["Ctor-phase generated"] for b in blocks) if has_ctor else None
    ctor_ok = sum(b["Ctor-phase successful"] for b in blocks) if has_ctor else None
    ctor_rate = f"{ctor_ok * 100.0 / ctor_total:.2f}" if ctor_total else ""

    hit_union = {c: set() for c in CATS}
    for b in blocks:
        for c, names in b.get("hit", {}).items():
            if c in hit_union:
                hit_union[c].update(names)
    # 旧日志只有命中数量时，以各段最大值作为并集的下界。
    coverage_counts = {
        c: max(len(hit_union[c]), *(b.get("count", {}).get(c, 0) for b in blocks))
        for c in CATS
    }
    coverage_total = sum(coverage_counts.values())

    coverage = coverage_total * 100.0 / sum(DENOM.values())

    print(f"segments      : {len(blocks)}/{len(blocks) + len(missing)} 有最终统计")
    print(f"rounds        : {int(rounds)}  (passed {int(rounds_ok)}, round-level {round_rate:.2f}%)")
    print(f"bugs recorded : {int(bugs)}")
    print(f"generated     : {int(total)}")
    print(f"success       : {int(ok)}  (failed {int(failed)})")
    print(f"time          : {seconds:.1f}s ({hours:.2f}h)")
    print(f"throughput    : {throughput:,.0f} SQL/h  ({throughput/1e6:.2f} x 10^6/h)")
    print(f"test-phase success rate : {rate:.2f}%")
    if ctor_rate:
        print(f"first-origin success rate : {ctor_rate}% ({ctor_ok}/{ctor_total})")
    elif has_ctor:
        print("first-origin success rate : 无样本")
    else:
        print("first-origin success rate : 部分或全部日志缺少精确计数")
    print(f"round-level   : {round_rate:.2f}%  <- EET 专有，仅「发现差异」才记失败，与四方法不可比")
    print(f"coverage      : {coverage_total}/132 = {coverage:.2f}%")
    for c in CATS:
        print(f"  {c:<10}: {coverage_counts[c]}/{DENOM[c]}")

    out_csv = os.path.join(os.path.dirname(os.path.abspath(path)), "eet_summary.csv")
    with open(out_csv, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["method", "segments", "total_queries", "success_queries", "seconds",
                    "throughput_per_hour", "success_rate_pct", "round_level_pct", "coverage_pct"] + CATS
                   + ["first_origin_queries", "first_origin_success_queries",
                      "first_origin_success_rate_pct", "missing_final_segments"])
        w.writerow(["EET", len(blocks), int(total), int(ok), f"{seconds:.1f}",
                    f"{throughput:.0f}", f"{rate:.2f}", f"{round_rate:.2f}", f"{coverage:.2f}"]
                   + [f"{coverage_counts[c]}/{DENOM[c]}" for c in CATS]
                   + [ctor_total, ctor_ok, ctor_rate, ",".join(map(str, missing))])
        for i, b in segments:
            w.writerow([f"segment{i}", "", int(b.get("Total generated SQL", 0)),
                        int(b.get("Executed successfully", 0)),
                        f"{b.get('Total time (seconds)', 0):.1f}", "", "", ""])
    print(f"\nCSV -> {out_csv}")

    # Table VIII 使用首次 origin 成功率。
    if missing or not ctor_rate:
        return
    print(f"EET & {throughput/1e6:.1f} & {ctor_rate} & {coverage:.2f} \\\\")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        print(__doc__)
        sys.exit(1)
    main(sys.argv[1])
