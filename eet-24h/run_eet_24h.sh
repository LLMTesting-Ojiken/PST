#!/usr/bin/env bash
# EET 24h 查询成功率实验：单方法顺序跑，崩溃自动续跑，日志按段标记
# 用法：
#   ./build_eet.sh            # 先编译出 ./eet
#   ./run_eet_24h.sh          # 默认跑满 86400s
#   DURATION=3600 ./run_eet_24h.sh   # 短跑验证
set -u
cd "$(dirname "$0")"

DURATION=${DURATION:-86400}
DB_TEST_NUM=${DB_TEST_NUM:-5}
DB_TABLE_NUM=${DB_TABLE_NUM:-2}
SNAPSHOT=${SNAPSHOT:-300}
OUT=${OUT:-logs}
DB=${DB:-eet_test.db}

if [ ! -x ./eet ]; then
  echo "[runner] 没找到可执行文件 ./eet，先执行 ./build_eet.sh" >&2
  exit 1
fi

# EET 的 SQLite 后端会 fork 出 sqlite3 CLI 来执行语句，必须指定可用的 CLI
export EET_SQLITE3=${EET_SQLITE3:-$(command -v sqlite3 || true)}
if [ -z "$EET_SQLITE3" ] || [ ! -x "$EET_SQLITE3" ]; then
  echo "[runner] 找不到 sqlite3 CLI，请设置 EET_SQLITE3=/path/to/sqlite3" >&2
  exit 1
fi
echo "[runner] sqlite3 CLI: $EET_SQLITE3 ($($EET_SQLITE3 --version | awk '{print $1}'))"

mkdir -p "$OUT"
LOG="$OUT/eet_24h_$(date +%Y%m%d_%H%M%S).log"
echo "[runner] 日志: $LOG"

spent=0
seg=1
while [ $((DURATION - spent)) -ge 10 ]; do
  rem=$((DURATION - spent))
  {
    echo "===== SEGMENT $seg (budget ${rem}s, cfg db_test_num=$DB_TEST_NUM db_table_num=$DB_TABLE_NUM) ====="
  } >> "$LOG"
  t0=$(date +%s)
  ./eet --sqlite="$DB" \
        --db-test-num="$DB_TEST_NUM" \
        --db-table-num="$DB_TABLE_NUM" \
        --duration-sec="$rem" \
        --snapshot-sec="$SNAPSHOT" \
        --ignore-crash \
        --keep-going >> "$LOG" 2>&1
  t1=$(date +%s)
  el=$((t1 - t0))
  spent=$((spent + el))
  echo "[runner] segment $seg 用时 ${el}s，累计 ${spent}s / ${DURATION}s"
  seg=$((seg + 1))
  if [ "$el" -lt 10 ]; then
    echo "[runner] 段用时 ${el}s，疑似启动即失败，停止。看日志：$LOG" >&2
    break
  fi
done

echo "[runner] 结束，累计 ${spent}s。用 python3 parse_eet.py \"$LOG\" 出结果"
