package sqlancer.cockroachdb.PST;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * SPEC 通道：文档性质测试（第五条判定轴"规范违反"）。
 *
 * <p>与前四条轴的区别：C5/C6 是"同一语句的两种写法"，C7 比的是"实现 vs 实现"；SPEC 比的是
 * "文档承诺 vs 实现"。它不产生变异，也不依赖 C1–C8 的流水线，只读 {@code pst-function-spec.tsv}
 * 里的性质，随机代入实参，跑一对语句看是否一致。
 *
 * <p>判定复用 C7 的值轴（{@code judge(..., counting=false)}），差异统一记 REASON=SPEC，
 * 并带上违反的性质名，供人工复核。
 */
public final class CockroachDB_PST_F_Spec {

    private static final String TABLE = System.getProperty("pst.spec", "pst-function-spec.tsv");

    /** 实参取值池：必须含 NULL 与空串——文档缺口的绝大多数都在 NULL 传播这一类上。 */
    private static final String[] TEXT_VALUES = { "NULL", "'abcdef'", "''", "'12345678'", "'   pad   '", "'abc'",
            "'ABC'", "'z'" };
    private static final String[] INT_VALUES = { "NULL", "0", "-1", "1", "9223372036854775807" };
    private static final String[] REAL_VALUES = { "NULL", "0.0", "-0.0", "1.5" };

    private static List<Rule> cache;

    private CockroachDB_PST_F_Spec() {
    }

    public static final class Rule {
        final String func;
        final String property;
        final int arity;
        final String left;
        final String right;
        final String mode;
        final String types;

        Rule(String func, String property, int arity, String left, String right, String mode, String types) {
            this.func = func;
            this.property = property;
            this.arity = arity;
            this.left = left;
            this.right = right;
            this.mode = mode;
            this.types = types;
        }
    }

    private static List<Rule> rules() {
        if (cache != null) {
            return cache;
        }
        List<Rule> out = new ArrayList<>();
        Path path = Path.of(TABLE);
        if (!Files.isReadable(path)) {
            cache = out;
            return out;
        }
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("function\t")) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                if (f.length < 6) {
                    continue;
                }
                int arity;
                try {
                    arity = Integer.parseInt(f[2].trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                String types = f.length > 6 ? f[6].trim().toLowerCase(Locale.ROOT) : "";
                out.add(new Rule(f[0].trim(), f[1].trim(), arity, f[3].trim(), f[4].trim(),
                        f[5].trim().toUpperCase(Locale.ROOT), types));
            }
        } catch (Exception ignored) {
            // 读不到表就当作没有性质可用：SPEC 通道静默关闭，不影响主流程
        }
        cache = out;
        return out;
    }

    /**
     * 把 @1..@n 换成同一组随机字面量（两侧必须代入同一组，否则会自己制造假阳）。
     * 取值池按规则声明的类型选：把数字喂给文本位置的函数会让 replace() 把它转成 TEXT，
     * 于是"类型变了"会被误判成违规——实测这曾造成 597/758 条假阳。
     */
    private static String[] fillArgs(int arity, String types) {
        String[] out = new String[arity + 1];
        for (int i = 1; i <= arity; i++) {
            char t = types.length() >= i * 2 - 1 && i <= arity ? types.charAt(Math.min(types.length() - 1, i * 2 - 2))
                    : 't';
            String[] pool = t == 'i' ? INT_VALUES : t == 'r' ? REAL_VALUES : TEXT_VALUES;
            out[i] = pool[ThreadLocalRandom.current().nextInt(pool.length)];
        }
        return out;
    }

    private static String fill(String template, String[] args) {
        String out = template;
        for (int i = 1; i < args.length; i++) {
            out = out.replace("@" + i, args[i]);
        }
        return out;
    }

    public static boolean check(Statement statement) {
        List<Rule> all = rules();
        if (all.isEmpty()) {
            return true;
        }
        Rule rule = all.get(ThreadLocalRandom.current().nextInt(all.size()));
        String[] args = fillArgs(rule.arity, rule.types);
        String left = fill(rule.left, args);
        String right = fill(rule.right, args);
        lastRule = rule.property;

        String leftSql = "SELECT (" + left + ")";
        CockroachDB_PST_F_Judge.Obs base = CockroachDB_PST_F_Judge.run(statement, leftSql);
        lastLeft = leftSql;
        lastLeftObs = base;
        if (base.error != null || base.cut || base.truncated) {
            return true;
        }
        if ("NULL".equals(rule.mode)) {
            // 性质要求左边为 NULL：用 IS NULL 归一成 1/0，再与期望的 1 比
            CockroachDB_PST_F_Judge.Obs isNull = CockroachDB_PST_F_Judge.run(statement, "SELECT (" + left + ") IS NULL");
            CockroachDB_PST_F_Judge.Obs expected = CockroachDB_PST_F_Judge.run(statement, "SELECT 1");
            lastRight = "SELECT (" + left + ") IS NULL";
            lastRightObs = isNull;
            return CockroachDB_PST_F_Judge.judge(leftSql, expected, isNull, false);
        }
        String rightSql = "SELECT (" + right + ")";
        CockroachDB_PST_F_Judge.Obs actual = CockroachDB_PST_F_Judge.run(statement, rightSql);
        lastRight = rightSql;
        lastRightObs = actual;
        if (actual.error != null || actual.cut || actual.truncated) {
            return true;
        }
        // counting=false：SPEC 是独立判定轴，不能混进 C5 的同值率
        return CockroachDB_PST_F_Judge.judge(leftSql, base, actual, false);
    }

    /** 供 Oracle 归档用：本轮选中的性质名与两侧语句（归档要能原样回放）。 */
    public static String lastRule = "";

    /** 同一性质最多留档份数：一条已知缺口会在几十秒内重复命中，不设上限会把目录灌满。 */
    private static final int MAX_PER_PROPERTY = 3;
    private static final java.util.Map<String, Integer> SEEN = new java.util.HashMap<>();

    /** 该性质是否还允许归档（超过上限只计数、不再落盘）。 */
    public static boolean shouldArchive() {
        int n = SEEN.merge(lastRule, 1, Integer::sum);
        return n <= MAX_PER_PROPERTY;
    }
    public static String lastLeft = "";
    public static String lastRight = "";
    public static CockroachDB_PST_F_Judge.Obs lastLeftObs;
    public static CockroachDB_PST_F_Judge.Obs lastRightObs;
}
