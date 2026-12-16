#!/usr/bin/env bash
# 24h 成功率实验启动脚本（macOS / Linux）
# 前台：./run_24h.sh
# 后台：nohup ./run_24h.sh > run.out 2>&1 &
cd "$(dirname "$0")" || exit 1
exec python3 runner.py "$@"
