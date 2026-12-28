#pragma once
#include <cstdint>
#include <string>

struct exam_stats_t {
    uint64_t generated;   // 计入统计的语句数
    uint64_t ok;          // 其中执行未抛错
    uint64_t failed;      // 抛错
    uint64_t rounds;      // qcn_test 轮次（已判定的测试次数）
    uint64_t rounds_ok;   // 其中未发现差异（轮级成功）
    uint64_t bugs;        // 命中差异被记录（keep-going 时继续跑）
    uint64_t completed_dbms_execution_ms; // 仅在子进程正常完成一轮时写入
    uint64_t cov[3];      // 132 个函数命中位图
    int64_t  start_ms;
    int      duration_sec;
    int      snapshot_sec;
    int      keep_going;
    int      count_enabled;  // 生成阶段的重试语句不计入成功率
    char     pad[4];
    uint64_t ctor_gen;    // 构造期 origin 查询「只算第一次尝试」的条数（重试丢弃，与四方法一次成型同义）
    uint64_t ctor_ok;     // 其中执行成功
    int      ctor_first;  // 1 = 本轮构造还没统计过，下一条 origin 即为首次尝试
    // 一次成型口径 = (ctor_gen+generated) 分母，(ctor_ok+ok) 分子
};

extern exam_stats_t* exam_stats;

void exam_stats_init(int duration_sec, int snapshot_sec);
bool exam_stats_time_up();
void exam_stats_record(const char* sql, bool ok);
void exam_stats_snapshot(double elapsed);
void exam_stats_final();
