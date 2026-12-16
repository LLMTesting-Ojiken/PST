package sqlancer.sqlite3.oracle.FRT.PST_F;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 函数参数律表（TSV）的只读加载器；加载失败则返回空表，调用方降级为不注入。 */
final class SQLite3_PST_F_Laws {

    static final class Law {
        final String name;
        final int minArity;
        final int maxArity;
        final boolean over;

        Law(String name, int minArity, int maxArity, boolean over) {
            this.name = name;
            this.minArity = minArity;
            this.maxArity = maxArity;
            this.over = over;
        }

        int min() {
            return Math.min(minArity, arity());
        }

        int arity() {
            return Math.min(maxArity, 8);
        }
    }

    private static final String[] AGGREGATE_OR_WINDOW = { "MIN", "MAX", "COUNT", "SUM", "TOTAL", "AVG", "MEDIAN",
            "GROUP_CONCAT", "STRING_AGG", "PERCENTILE", "PERCENTILE_CONT", "PERCENTILE_DISC", "JSON_GROUP_ARRAY",
            "JSON_GROUP_OBJECT", "JSONB_GROUP_ARRAY", "JSONB_GROUP_OBJECT", "NTILE", "LAG", "LEAD", "FIRST_VALUE",
            "LAST_VALUE", "NTH_VALUE", "ROW_NUMBER", "RANK", "DENSE_RANK", "PERCENT_RANK", "CUME_DIST" };
    private static final String[] UNAVAILABLE = { "SOUNDEX", "JSONB_QUOTE", "JSONB_TYPE", "JSONB_VALID",
            "JSONB_ARRAY_LENGTH", "JSONB_PRETTY", "JSONB_ERROR_POSITION", "STDEV", "VARIANCE", "MODE",
            "LOWER_QUARTILE", "UPPER_QUARTILE" };

    private static List<Law> cache;

    private SQLite3_PST_F_Laws() {
    }

    static List<Law> scalars() {
        if (cache == null) {
            cache = load();
        }
        return cache;
    }

    private static List<Law> load() {
        List<Law> out = new ArrayList<>();
        Path path = Path.of("pst-function-parameter-laws.tsv");
        if (!Files.isReadable(path)) {
            return out;
        }
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            for (String line : lines) {
                if (line.isEmpty() || line.startsWith("function")) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                if (f.length < 2) {
                    continue;
                }
                String name = f[0].trim().toUpperCase(Locale.ROOT);
                String arity = f[1].trim();
                int dash = arity.indexOf('-');
                if (dash < 0) {
                    continue;
                }
                int lo = Integer.parseInt(arity.substring(0, dash).trim());
                int hi = Integer.parseInt(arity.substring(dash + 1).trim());
                if (hi < 1 || excluded(name)) {
                    continue;
                }
                out.add(new Law(name, Math.max(1, lo), hi, needsOver(name, hi)));
            }
        } catch (IOException | RuntimeException e) {
            out.clear();
        }
        return out;
    }

    /** 名称是否属于聚合/窗口族；多表笛卡尔载体上不注入这类函数，避免乘积爆炸。 */
    static boolean isAggOrWindow(String name) {
        for (String s : AGGREGATE_OR_WINDOW) {
            if (name.startsWith(s)) {
                return true;
            }
        }
        return false;
    }

    /** 聚合/窗口函数需带 OVER () 才能保持行数；MIN/MAX 的多参重载是标量函数。 */
    private static boolean needsOver(String name, int maxArity) {
        if (("MIN".equals(name) || "MAX".equals(name)) && maxArity > 1) {
            return false;
        }
        for (String s : AGGREGATE_OR_WINDOW) {
            if (name.startsWith(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean excluded(String name) {
        for (String s : UNAVAILABLE) {
            if (s.equals(name)) {
                return true;
            }
        }
        return false;
    }
}
