package sqlancer.cockroachdb.PST;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import sqlancer.Randomly;

/** 实测得到的参数域：只按 (函数, 槽) 查表取合法值与越界值，表不可读则静默降级。 */
public final class CockroachDB_PST_F_Ranges {

    private static final Map<String, Range> TABLE = new HashMap<>();
    public static long STRESS_USED;

    private CockroachDB_PST_F_Ranges() {
    }

    private static final class Range {
        String kind;
        String law;
        String lo;
        String hi;
        String enumValues;
        String boundary;
        String stress;
        boolean open;
    }

    /** 返回该槽的一个值：boundary 为真取实测越界值，否则取合法域内的随机值；未覆盖返回 null。 */
    public static String pick(String function, int slot, boolean boundary) {
        Range range = range(function, slot);
        if (range == null) {
            return null;
        }
        if (boundary && !range.boundary.isEmpty()) {
            return range.boundary;
        }
        if (range.stress != null && Randomly.getNotCachedInteger(0, 100) < 1) {
            STRESS_USED++;
            return range.stress;
        }
        switch (range.kind) {
        case "INT": {
            double low = Double.parseDouble(range.lo);
            double high = Double.parseDouble(range.hi);
            if (range.open) {
                low = 0.001;
                high = 0.999;
            }
            return Long.toString(Randomly.getNotCachedInteger((int) low, (int) high + 1));
        }
        case "REAL": {
            double low = Double.parseDouble(range.lo);
            double high = Double.parseDouble(range.hi);
            if (range.open) {
                low = 0.001;
                high = 0.999;
            }
            double span = high - low;
            double value = low + span * Randomly.getNotCachedInteger(0, 1001) / 1000.0;
            return Double.toString(Math.round(value * 1000) / 1000.0);
        }
        case "PATTERN":
        case "ESCAPE":
        case "JSONPATH":
        case "DOC": {
            List<String> values = values(range.enumValues);
            if (values.isEmpty()) {
                return null;
            }
            return values.get((int) Randomly.getNotCachedInteger(0, values.size()));
        }
        default:
            return null;
        }
    }

    /** 参数槽类别（INT/REAL/TEXT/PATTERN/ESCAPE/JSONPATH/DOC），未覆盖返回 UNKNOWN。 */
    public static String kind(String function, int slot) {
        Range range = range(function, slot);
        return range == null ? "UNKNOWN" : range.kind;
    }

    /** 参数槽语义律（VALUE/RANGE/NULL_STATE/DEAD），未覆盖按 VALUE。 */
    public static String law(String function, int slot) {
        Range range = range(function, slot);
        return range == null ? "VALUE" : range.law;
    }

    private static List<String> values(String text) {
        List<String> out = new ArrayList<>();
        for (String s : text.split("\\|")) {
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static Range range(String function, int slot) {
        if (TABLE.isEmpty()) {
            load();
        }
        return TABLE.get(function + "#" + slot);
    }

    private static void load() {
        List<String> lines = new ArrayList<>();
        try {
            lines = Files.readAllLines(Path.of(System.getProperty("pst.ranges", "pst-crdb-ranges.tsv")));
        } catch (IOException | RuntimeException e) {
            return;
        }
        for (int i = 1; i < lines.size(); i++) {
            String[] parts = lines.get(i).split("\t", -1);
            if (parts.length < 9 || parts[1].isEmpty()) {
                continue;
            }
            Range range = new Range();
            range.kind = parts[2];
            range.lo = parts[3].isEmpty() ? "0" : parts[3];
            range.hi = parts[4].isEmpty() ? "0" : parts[4];
            range.enumValues = parts[5];
            range.boundary = parts[6];
            range.law = parts.length > 9 && !parts[9].isEmpty() ? parts[9] : "VALUE";
            range.stress = parts.length > 10 && !parts[10].isEmpty() ? parts[10] : null;
            range.open = parts[5].startsWith("open");
            TABLE.put(parts[0] + "#" + parts[1], range);
        }
    }
}
