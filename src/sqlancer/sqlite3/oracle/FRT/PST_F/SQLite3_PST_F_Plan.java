package sqlancer.sqlite3.oracle.FRT.PST_F;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

/**
 * 计划解析（中性原语）：只管把 EXPLAIN 的算子抽成集合，不解释语义。
 * 消费者：C6 用它算 planDist 做选择；C7 用它判断计划是否位移（性能判定）。
 * 二者互不依赖 —— C6 不接入时 C7 仍可独立使用。
 */
public final class SQLite3_PST_F_Plan {

    private SQLite3_PST_F_Plan() {
    }

    /** 算子集合：OP:<算子名> + SCAN/SEARCH 的扫描对象。解析失败返回空集合。 */
    public static Set<String> of(Statement statement, String sql) {
        Set<String> ops = new HashSet<>();
        if (sql == null) {
            return ops;
        }
        try (ResultSet rs = statement.executeQuery("EXPLAIN " + sql)) {
            while (rs.next()) {
                String op = rs.getString(2);
                ops.add("OP:" + op);
                if (rs.getMetaData().getColumnCount() >= 4
                        && op != null && (op.contains("SCAN") || op.contains("SEARCH"))) {
                    String detail = rs.getString(4);
                    if (detail != null) {
                        ops.add("SCAN:" + detail);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return ops;
    }

    /** 新增算子占比 0.7 + 扫描对象变化 0.3。用于 C6 选择；C7 判定只需用 of() 比对集合。 */
    public static double distance(Set<String> base, Set<String> candidate) {
        if (base.isEmpty() || candidate.isEmpty()) {
            return 0.0;
        }
        Set<String> added = new HashSet<>(candidate);
        added.removeAll(base);
        Set<String> scansBase = new HashSet<>(), scansCand = new HashSet<>();
        for (String x : base) {
            if (x.startsWith("SCAN:")) {
                scansBase.add(x);
            }
        }
        for (String x : candidate) {
            if (x.startsWith("SCAN:")) {
                scansCand.add(x);
            }
        }
        double opRatio = candidate.isEmpty() ? 0 : (double) added.size() / candidate.size();
        double scanDiff = scansBase.equals(scansCand) ? 0 : 1;
        return 0.7 * opRatio + 0.3 * scanDiff;
    }
}
