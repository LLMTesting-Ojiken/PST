#!/usr/bin/env python3
"""24 小时查询成功率 / 吞吐 / 函数覆盖实验的驱动脚本（SQLite，RQ4 harness）。

依次跑 NoREC / TLP / CoDDTest / PST，每个方法 24 小时连续跑；进程异常退出或
OOM 时按"已跑秒数"折算剩余时间自动续跑，分段日志追加到 runs/<方法>.log。

用法：
    python3 runner.py                 # 跑满 24h × 4 个方法（默认）
    python3 runner.py --duration 300  # 冒烟测试：每个方法只跑 300 秒
    python3 runner.py --methods PST_RQ4 TLP_RQ4
    python3 runner.py --status        # 只看进度，不启动任何进程
参数也可用环境变量给：DUR SEED HEAP REPORT。
"""
import argparse
import os
import re
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_METHODS = ["NoREC_RQ4", "TLP_RQ4", "CoDDTest_RQ4", "PST_RQ4"]

TOTAL_TIME_RE = re.compile(r"Total time \(seconds\)\s*:\s*([\d.]+)")
SNAP_RE = re.compile(r"Coverage at ([\d.]+) seconds \((\d+) rounds, (\d+) queries\)")
STATS_RE = re.compile(r"Total generated SQL\s*:\s*(\d+)")


def find_jars() -> list:
    jars = sorted((HERE / "lib").glob("*.jar"))
    if not any(j.name.startswith("sqlancer") for j in jars):
        sys.exit("找不到 lib/sqlancer-*.jar，实验包不完整")
    return jars


def log_path(method: str) -> Path:
    return HERE / "runs" / f"{method}.log"


def status_line(msg: str) -> None:
    stamp = time.strftime("%Y-%m-%d %H:%M:%S")
    print(f"[{stamp}] {msg}", flush=True)
    with open(HERE / "runs" / "run.status", "a", encoding="utf-8") as f:
        f.write(f"[{stamp}] {msg}\n")


def elapsed_of(text: str) -> float:
    """本次进程实际跑掉的秒数：优先取终态 Total time，否则取最后一条快照。"""
    m = TOTAL_TIME_RE.search(text)
    if m:
        return float(m.group(1))
    snaps = SNAP_RE.findall(text)
    return float(snaps[-1][0]) if snaps else 0.0


def completed(text: str) -> bool:
    return "=== Final Statistics ===" in text and bool(TOTAL_TIME_RE.search(text))


def java_cmd(method: str, seconds: int, args, jars: list) -> list:
    return [
        "java",
        f"-Xmx{args.heap}",
        "-XX:+HeapDumpOnOutOfMemoryError",
        "-Dmode=time",
        f"-DdurationSeconds={seconds}",
        f"-DreportEverySeconds={args.report}",
        "-cp", os.pathsep.join(str(j) for j in jars),
        "sqlancer.Main",
        "--num-threads", "1",
        "--timeout-seconds", str(seconds + 120),
        "--random-seed", str(args.seed),
        "--log-each-select", "false",
        "--log-execution-time", "false",
        "sqlite3", "--oracle", method,
    ]


def run_method(method: str, args, jars: list) -> None:
    log = log_path(method)
    log.parent.mkdir(exist_ok=True)
    if log.exists() and completed(log.read_text(errors="replace")):
        status_line(f"SKIP  {method}: 已完成（{log}）")
        return

    spent = 0.0
    seg = 0
    if log.exists():
        # 续跑：已跑时间 = 各段 Total time 之和（崩溃段用最后快照估算）
        spent = _spent_from_log(log.read_text(errors="replace"))
        status_line(f"RESUME {method}: 已跑 {spent:.0f}s，继续剩余 {args.duration - spent:.0f}s")

    while args.duration - spent >= 10:
        seg += 1
        seconds = int(args.duration - spent)
        seg_log = HERE / "runs" / f"{method}.seg{seg}.log"
        status_line(f"START {method} seg{seg} ({seconds}s, heap={args.heap}) -> {seg_log}")
        try:
            with open(seg_log, "w", encoding="utf-8") as fh:
                rc = subprocess.call(java_cmd(method, seconds, args, jars),
                                     stdout=fh, stderr=subprocess.STDOUT,
                                     cwd=str(HERE))
        except KeyboardInterrupt:
            status_line(f"INTERRUPTED {method} seg{seg}")
            _append_segment(log, seg_log, method, seg, rc=None)
            raise
        text = seg_log.read_text(errors="replace")
        _append_segment(log, seg_log, method, seg, rc=rc)
        seg_elapsed = elapsed_of(text)
        spent += seg_elapsed
        if seg_elapsed < 10:
            status_line(f"FAIL  {method} seg{seg}: 进程未产出有效统计（rc={rc}），见 {seg_log.name}")
            return
        status_line(f"END   {method} seg{seg} rc={rc} elapsed={seg_elapsed:.0f}s "
                    f"done={spent:.0f}/{args.duration}s")
        if completed(text):
            status_line(f"DONE  {method} -> {log}")
            return
        time.sleep(10)  # 崩溃/OOM 后退避再续
    status_line(f"DONE  {method}（到达预算，末段未输出终态统计，请核对日志）-> {log}")


def _append_segment(log: Path, seg_log: Path, method: str, seg: int, rc) -> None:
    """把分段日志并入主日志，插入分隔标记，便于 aggregate.py 分段求和。"""
    if not seg_log.exists():
        return
    with open(log, "a", encoding="utf-8") as out:
        out.write(f"\n===== SEGMENT {seg} ({method}) rc={rc} =====\n")
        out.write(seg_log.read_text(errors="replace"))


def _spent_from_log(text: str) -> float:
    """主日志里已完成的累计时长：按 SEGMENT 标记切段，逐段取时长。"""
    total = 0.0
    for chunk in re.split(r"\n===== SEGMENT \d+ .*? =====\n", text)[1:]:
        total += elapsed_of(chunk)
    return total


def show_status(args) -> None:
    print(f"{'method':<14}{'segments':>9}{'elapsed':>10}{'queries':>12}  state")
    for m in args.methods:
        log = log_path(m)
        if not log.exists():
            print(f"{m:<14}{'-':>9}{'-':>10}{'-':>12}  未开始")
            continue
        text = log.read_text(errors="replace")
        segs = len(re.findall(r"\n===== SEGMENT \d+", text))
        snaps = SNAP_RE.findall(text)
        stats = STATS_RE.findall(text)
        elapsed = _spent_from_log(text) if segs else elapsed_of(text)
        queries = sum(int(x) for x in stats)
        state = "完成" if completed(text) else "运行中/待续"
        last = snaps[-1] if snaps else ("0", "0", "0")
        print(f"{m:<14}{segs:>9}{elapsed:>9.0f}s{queries:>12}  {state}"
              f"  (最后快照 {last[0]}s, {last[2]} queries)")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--duration", type=int, default=int(os.environ.get("DUR", 86400)))
    ap.add_argument("--seed", type=int, default=int(os.environ.get("SEED", 1)))
    ap.add_argument("--heap", default=os.environ.get("HEAP", "6g"))
    ap.add_argument("--report", type=int, default=int(os.environ.get("REPORT", 300)))
    ap.add_argument("--methods", nargs="+",
                    default=os.environ.get("METHODS", "").split() or DEFAULT_METHODS)
    ap.add_argument("--status", action="store_true")
    args = ap.parse_args()

    jars = find_jars()
    (HERE / "runs").mkdir(exist_ok=True)
    (HERE / "databases").mkdir(exist_ok=True)
    if args.status:
        show_status(args)
        return

    status_line(f"==== 24h RQ4 run: methods={args.methods} duration={args.duration}s "
                f"seed={args.seed} heap={args.heap} report={args.report}s "
                f"cp={':'.join(j.name for j in jars)}")
    for m in args.methods:
        run_method(m, args, jars)
    status_line("ALL DONE")


if __name__ == "__main__":
    main()
