#!/usr/bin/env python3
"""汇总 24h 实验日志：吞吐（条/h）、查询成功率、分类别函数覆盖。

用法：
    python3 aggregate.py                 # 读 runs/ 下四个方法的日志
    python3 aggregate.py --dir runs --csv summary.csv
输出：终端表格 + LaTeX（Table VIII 的行格式）+ summary.csv。
"""
import argparse
import csv
import re
from pathlib import Path

TOTAL = {"DATE_TIME": 7, "AGGREGATE": 12, "WINDOW": 1, "MATH": 29,
         "JSON": 32, "CORE": 51}
GRAND_TOTAL = sum(TOTAL.values())
DEFAULT_METHODS = ["NoREC_RQ4", "TLP_RQ4", "CoDDTest_RQ4", "PST_RQ4"]

GEN_RE = re.compile(r"Total generated SQL\s*:\s*(\d+)")
SUCC_RE = re.compile(r"Executed successfully\s*:\s*(\d+)")
TIME_RE = re.compile(r"Total time \(seconds\)\s*:\s*([\d.]+)")
SNAP_RE = re.compile(r"Coverage at ([\d.]+) seconds \((\d+) rounds, (\d+) queries\)")
CAT_RE = re.compile(r"^(DATE_TIME|AGGREGATE|WINDOW|MATH|JSON|CORE)\s*:\s*(\d+)\s*/\s*\d+")


def segments(text):
    """按 SEGMENT 标记切段；没有标记时整份日志算一段。"""
    parts = re.split(r"\n===== SEGMENT \d+ .*? =====\n", text)
    return [p for p in parts if p.strip()]


def parse_chunk(chunk):
    total = sum(int(x) for x in GEN_RE.findall(chunk))
    success = sum(int(x) for x in SUCC_RE.findall(chunk))
    times = [float(x) for x in TIME_RE.findall(chunk)]
    cats = {}
    # 只取终态统计块里的分类覆盖（不看中途快照）
    for block in chunk.split("=== Final Statistics ===")[1:]:
        for line in block.splitlines():
            m = CAT_RE.match(line.strip())
            if m:
                c, hit = m.group(1), int(m.group(2))
                cats[c] = max(cats.get(c, 0), hit)
    return total, success, sum(times), cats


def parse_log(path: Path):
    text = path.read_text(errors="replace")
    total = success = 0
    elapsed = 0.0
    cats = {}
    for chunk in segments(text):
        t, s, e, c = parse_chunk(chunk)
        total += t
        success += s
        elapsed += e
        for k, v in c.items():
            cats[k] = max(cats.get(k, 0), v)
        if e == 0:  # 崩溃段：用最后一条快照的时间估算
            snaps = SNAP_RE.findall(chunk)
            elapsed += float(snaps[-1][0]) if snaps else 0.0
    cov = sum(cats.get(k, 0) for k in TOTAL) / GRAND_TOTAL * 100 if cats else 0.0
    rate = success * 100.0 / total if total else 0.0
    qph = total / elapsed * 3600 if elapsed else 0.0
    return dict(total=total, success=success, elapsed=elapsed, rate=rate,
                qph=qph, cats=cats, cov=cov)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default="runs")
    ap.add_argument("--methods", nargs="+", default=DEFAULT_METHODS)
    ap.add_argument("--csv", default="summary.csv")
    args = ap.parse_args()

    root = Path(__file__).resolve().parent / args.dir
    rows = []
    print(f"{'method':<14}{'q/h (M)':>10}{'success%':>10}{'JSON':>7}{'DT':>5}"
          f"{'Math':>7}{'Core':>7}{'Agg':>6}{'Win':>5}{'cov%':>8}{'hours':>8}")
    for name in args.methods:
        path = root / f"{name}.log"
        if not path.exists():
            print(f"{name:<14}  (缺少日志 {path})")
            continue
        r = parse_log(path)
        c = r["cats"]
        print(f"{name:<14}{r['qph']/1e6:>10.2f}{r['rate']:>10.2f}"
              f"{c.get('JSON',0):>3}/32{c.get('DATE_TIME',0):>5}"
              f"{c.get('MATH',0):>3}/29{c.get('CORE',0):>3}/51"
              f"{c.get('AGGREGATE',0):>3}/12{c.get('WINDOW',0):>4}/1"
              f"{r['cov']:>8.2f}{r['elapsed']/3600:>8.2f}")
        rows.append((name, r))

    if rows:
        print("\n===== Table VIII rows（24h 口径）=====")
        for name, r in rows:
            c = r["cats"]
            print(f"{name.replace('_RQ4',''):<9} & {r['qph']/1e6:.1f} & {r['rate']:.2f} & "
                  f"{c.get('JSON',0)}/32 & {c.get('DATE_TIME',0)}/7 & "
                  f"{c.get('MATH',0)}/29 & {c.get('CORE',0)}/51 & "
                  f"{c.get('AGGREGATE',0)}/12 & {c.get('WINDOW',0)}/1 & "
                  f"{r['cov']:.2f} \\\\")

        with open(Path(__file__).resolve().parent / args.csv, "w", newline="",
                  encoding="utf-8") as fh:
            w = csv.writer(fh)
            w.writerow(["method", "queries", "success", "success_pct", "queries_per_hour",
                        "elapsed_s", "JSON", "DATE_TIME", "MATH", "CORE", "AGGREGATE",
                        "WINDOW", "coverage_pct"])
            for name, r in rows:
                c = r["cats"]
                w.writerow([name, r["total"], r["success"], f"{r['rate']:.2f}",
                            int(r["qph"]), f"{r['elapsed']:.0f}",
                            c.get("JSON", 0), c.get("DATE_TIME", 0), c.get("MATH", 0),
                            c.get("CORE", 0), c.get("AGGREGATE", 0), c.get("WINDOW", 0),
                            f"{r['cov']:.2f}"])
        print(f"\n已写出 {args.csv}")
        print("注：覆盖率 = 各类命中数之和 / 132（与 parse_rq4.py 同口径）；"
              "分段续跑时分类覆盖取各段最大值，是保守下界。")


if __name__ == "__main__":
    main()
