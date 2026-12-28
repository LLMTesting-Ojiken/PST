#include "exam_stats.hh"

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <sys/mman.h>
#include <unordered_map>

// 自动生成：函数清单与 EXAM/FunctionCoverageTracker.java 完全一致
static const char* const CAT_DATE_TIME[] = {
    "date",
    "time",
    "datetime",
    "julianday",
    "unixepoch",
    "strftime",
    "timediff",
};
static const char* const CAT_AGGREGATE[] = {
    "avg",
    "count",
    "group_concat",
    "max",
    "median",
    "min",
    "percentile",
    "percentile_cont",
    "percentile_disc",
    "string_agg",
    "sum",
    "total",
};
static const char* const CAT_WINDOW[] = {
    "over",
};
static const char* const CAT_MATH[] = {
    "acos",
    "acosh",
    "asin",
    "asinh",
    "atan",
    "atan2",
    "atanh",
    "ceil",
    "ceiling",
    "cos",
    "cosh",
    "degrees",
    "exp",
    "floor",
    "ln",
    "log",
    "log10",
    "log2",
    "mod",
    "pi",
    "pow",
    "power",
    "radians",
    "sin",
    "sinh",
    "sqrt",
    "tan",
    "tanh",
    "trunc",
};
static const char* const CAT_JSON[] = {
    "json",
    "jsonb",
    "json_array",
    "jsonb_array",
    "json_array_length",
    "json_error_position",
    "json_extract",
    "jsonb_extract",
    "json_insert",
    "jsonb_insert",
    "json_object",
    "jsonb_object",
    "json_patch",
    "jsonb_patch",
    "json_pretty",
    "json_remove",
    "jsonb_remove",
    "json_replace",
    "jsonb_replace",
    "json_set",
    "jsonb_set",
    "json_type",
    "json_valid",
    "json_quote",
    "json_group_array",
    "jsonb_group_array",
    "json_group_object",
    "jsonb_group_object",
    "json_each",
    "json_tree",
    "jsonb_each",
    "jsonb_tree",
};
static const char* const CAT_CORE[] = {
    "abs",
    "changes",
    "char",
    "coalesce",
    "concat",
    "concat_ws",
    "format",
    "glob",
    "hex",
    "if",
    "ifnull",
    "iif",
    "instr",
    "last_insert_rowid",
    "length",
    "like",
    "likelihood",
    "likely",
    "load_extension",
    "lower",
    "ltrim",
    "max",
    "min",
    "nullif",
    "octet_length",
    "printf",
    "quote",
    "random",
    "randomblob",
    "replace",
    "round",
    "rtrim",
    "sign",
    "soundex",
    "sqlite_compileoption_get",
    "sqlite_compileoption_used",
    "sqlite_offset",
    "sqlite_source_id",
    "sqlite_version",
    "substr",
    "substring",
    "total_changes",
    "trim",
    "typeof",
    "unhex",
    "unicode",
    "unistr",
    "unistr_quote",
    "unlikely",
    "upper",
    "zeroblob",
};

#define NCAT 6
static const char* const* CAT_TABLE[NCAT] = {CAT_DATE_TIME, CAT_AGGREGATE, CAT_WINDOW, CAT_MATH, CAT_JSON, CAT_CORE};
static const int CAT_SIZE[NCAT] = {7, 12, 1, 29, 32, 51};
static const char* const CAT_NAME[NCAT] = {"DATE_TIME", "AGGREGATE", "WINDOW", "MATH", "JSON", "CORE"};
static int g_start_index[NCAT];

exam_stats_t* exam_stats = nullptr;

static int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}


void exam_stats_init(int duration_sec, int snapshot_sec) {
    exam_stats = (exam_stats_t*)mmap(nullptr, sizeof(exam_stats_t),
                                     PROT_READ | PROT_WRITE,
                                     MAP_SHARED | MAP_ANONYMOUS, -1, 0);
    if (exam_stats == MAP_FAILED) {
        fprintf(stderr, "exam_stats: mmap failed\n");
        exit(1);
    }
    memset(exam_stats, 0, sizeof(exam_stats_t));
    exam_stats->duration_sec = duration_sec;
    exam_stats->snapshot_sec = snapshot_sec;
    exam_stats->keep_going = 0;
    exam_stats->count_enabled = 1;
    exam_stats->start_ms = now_ms();
    int base = 0;
    for (int c = 0; c < NCAT; c++) {
        g_start_index[c] = base;
        base += CAT_SIZE[c];
    }
}

bool exam_stats_time_up() {
    if (exam_stats == nullptr || exam_stats->duration_sec <= 0) return false;
    double elapsed = (now_ms() - exam_stats->start_ms) / 1000.0;
    if (elapsed >= exam_stats->duration_sec) return true;
    static int64_t last_snap_ms = 0;
    if (exam_stats->snapshot_sec > 0 && now_ms() - last_snap_ms >= exam_stats->snapshot_sec * 1000LL) {
        last_snap_ms = now_ms();
        exam_stats_snapshot(elapsed);
    }
    return false;
}


void exam_stats_snapshot(double elapsed) {
    fprintf(stderr, "=== Coverage at %.1f seconds (%llu rounds, %llu queries) ===\n",
            elapsed, (unsigned long long)exam_stats->rounds,
            (unsigned long long)exam_stats->generated);
    {
        uint64_t ag = exam_stats->ctor_gen + exam_stats->generated;
        uint64_t ao = exam_stats->ctor_ok + exam_stats->ok;
        fprintf(stderr, "ATTEMPT %llu %llu %.2f\n",
                (unsigned long long)ag, (unsigned long long)ao, ag ? ao * 100.0 / ag : 0.0);
    }
    fprintf(stderr, "SNAPSHOT %llu %llu %.2f %d\n",  // gen ok rate 累计覆盖（供趋势分析）
            (unsigned long long)exam_stats->generated,
            (unsigned long long)exam_stats->ok,
            exam_stats->generated ? exam_stats->ok * 100.0 / exam_stats->generated : 0.0, 0);
    for (int c = 0; c < NCAT; c++) {
        int hit = 0;
        for (int fi = 0; fi < CAT_SIZE[c]; fi++) {
            int idx = g_start_index[c] + fi;
            if (exam_stats->cov[idx >> 6] & (1ULL << (idx & 63))) hit++;
        }
        fprintf(stderr, "%-10s : %d / %d\n", CAT_NAME[c], hit, CAT_SIZE[c]);
    }
}

void exam_stats_record(const char* sql, bool ok) {
    if (exam_stats == nullptr) return;
    if (!exam_stats->count_enabled) {  // 构造期：只统计本轮第一次 origin 尝试，后续重试整段跳过
        if (exam_stats->ctor_first) {
            exam_stats->ctor_first = 0;
            exam_stats->ctor_gen++;
            if (ok) exam_stats->ctor_ok++;
        }
        return;
    }
    exam_stats->generated++;
    if (ok) exam_stats->ok++; else exam_stats->failed++;
    if (!sql) return;
    std::string s(sql);
    for (int ci = 0; ci < NCAT; ci++) {
        for (int fi = 0; fi < CAT_SIZE[ci]; fi++) {
            const char* name = CAT_TABLE[ci][fi];
            size_t n = strlen(name);
            size_t pos = 0;
            while ((pos = s.find(name, pos)) != std::string::npos) {
                char before = pos ? s[pos - 1] : ' ';
                char after = s[pos + n];
                bool okb = !((before >= 'a' && before <= 'z') || (before >= 'A' && before <= 'Z') ||
                             (before >= '0' && before <= '9') || before == '_');
                bool oka = !((after >= 'a' && after <= 'z') || (after >= 'A' && after <= 'Z') ||
                             (after >= '0' && after <= '9') || after == '_');
                if (okb && oka && after == '(') {
                    int idx = g_start_index[ci] + fi;
                    exam_stats->cov[idx >> 6] |= (1ULL << (idx & 63));
                    break;
                }
                pos += n;
            }
        }
    }
}

void exam_stats_final() {
    if (exam_stats == nullptr) return;
    double elapsed = (now_ms() - exam_stats->start_ms) / 1000.0;
    uint64_t total = exam_stats->generated;
    uint64_t oks = exam_stats->ok;
    fprintf(stderr, "=== Final Statistics ===\n");
    fprintf(stderr, "Mode                 : BY_TIME\n");
    fprintf(stderr, "Rounds               : %llu\n", (unsigned long long)exam_stats->rounds);
    fprintf(stderr, "Bugs recorded        : %llu\n", (unsigned long long)exam_stats->bugs);
    fprintf(stderr, "Rounds passed        : %llu\n", (unsigned long long)exam_stats->rounds_ok);
    fprintf(stderr, "Round success rate   : %.2f%%\n",
            exam_stats->rounds ? exam_stats->rounds_ok * 100.0 / exam_stats->rounds : 0.0);
    fprintf(stderr, "Total generated SQL  : %llu\n", (unsigned long long)total);
    fprintf(stderr, "Executed successfully: %llu\n", (unsigned long long)oks);
    fprintf(stderr, "Execution failed     : %llu\n", (unsigned long long)(total - oks));
    fprintf(stderr, "Success rate         : %.2f%%\n", total ? oks * 100.0 / total : 0.0);
    fprintf(stderr, "Total time (seconds) : %.2f s\n", elapsed);
    // 构造期只统计每轮首次尝试，后续重试不计入分母。
    uint64_t cgen = exam_stats->ctor_gen;
    uint64_t cok = exam_stats->ctor_ok;
    fprintf(stderr, "Ctor-phase generated    : %llu\n", (unsigned long long)cgen);
    fprintf(stderr, "Ctor-phase successful   : %llu\n", (unsigned long long)cok);
    fprintf(stderr, "Ctor-phase success rate : %.2f%%\n", cgen ? cok * 100.0 / cgen : 0.0);
    uint64_t agen = cgen + total;
    uint64_t aok = cok + oks;
    fprintf(stderr, "Attempt generated SQL   : %llu\n", (unsigned long long)agen);
    fprintf(stderr, "Attempt success rate    : %.2f%%\n", agen ? aok * 100.0 / agen : 0.0);
    fprintf(stderr, "=== Function Coverage Report ===\n");
    for (int c = 0; c < NCAT; c++) {
        int hit = 0;
        for (int fi = 0; fi < CAT_SIZE[c]; fi++) {
            int idx = g_start_index[c] + fi;
            if (exam_stats->cov[idx >> 6] & (1ULL << (idx & 63))) hit++;
        }
        fprintf(stderr, "%-10s : %d / %d\n", CAT_NAME[c], hit, CAT_SIZE[c]);
        // 机器可读的命中清单，供 parse_eet.py 跨段求并集
        fprintf(stderr, "HIT %s :", CAT_NAME[c]);
        for (int fi = 0; fi < CAT_SIZE[c]; fi++) {
            int idx = g_start_index[c] + fi;
            if (exam_stats->cov[idx >> 6] & (1ULL << (idx & 63)))
                fprintf(stderr, " %s", CAT_TABLE[c][fi]);
        }
        fprintf(stderr, "\n");
    }
}
