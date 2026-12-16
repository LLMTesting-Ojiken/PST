package sqlancer.sqlite3.oracle.FRT.PST_F;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** C5：把实参槽按等价规则改写成另一种写法，产出全部 S_f_mutation（不做抽样）。 */
public final class SQLite3_PST_F_Mutants {

    public static final class Rule {
        public final String func;
        public final String slot;
        public final boolean append;
        public final int arity;
        public final String name;
        public final String level;
        public final String rewrite;

        Rule(String func, String slot, boolean append, int arity, String name, String level, String rewrite) {
            this.func = func;
            this.slot = slot;
            this.append = append;
            this.arity = arity;
            this.name = name;
            this.level = level;
            this.rewrite = rewrite;
        }
    }

    /** 无等价可用、C5 不产变异（仍由 C3 注入）。 */
    static final Set<String> SKIP = Set.of("LOWER_QUARTILE", "UPPER_QUARTILE", "MODE", "RANDOMBLOB");

    /**
     * 退役规则：默认关闭，理由分两类——(A) 规则本身不等价，跑出来的是自己的 FP；
     * (B) 规则等价、但每次必然命中同一个已知缺陷，把归档淹掉。两类都用
     * {@code -DpstC5Retired=true} 一次开回来。
     * <ul>
     * <li>(A) {@code STRFTIME_DATETIME_ARG}（STRFTIME 的时间值实参）：把 {@code X} 换成
     * {@code strftime('%Y-%m-%d %H:%M:%f',X)} 并非恒等。时间值在文档允许域内可以往返，
     * 但负年且绝对值不足 4 位时输出的是 5 字符年（{@code '-001-...'}），回读必然失败→NULL。
     * 实测 3.54.1：{@code strftime('%Y','-0001-12-31 23:59:59.999')} 为
     * {@code '-001'}，而 {@code strftime('%Y', strftime('%Y-%m-%d %H:%M:%f','-0001-12-31 ...'))}
     * 为 NULL；同一取值按文档 caveat 已落在 {@code 0000-01-01 00:00:00}（JD 1721059.5）之下
     * 1 毫秒，属"结果未定义"。见 {@code pst-function-c5-skip.tsv}。</li>
     * <li>(B) {@code DEFAULT_LENGTH_SLOT}（SUBSTR/SUBSTRING）：substr(X, INT64_MIN) 的 2 参路径少返回
     * 一个字符（19/20）。已用 sqlite.org/fiddle 3.55.0（2026-10-28 构建）实测复现，并核对上游
     * check-in {@code 4ddf1761c0}（2026-11-11，src/func.c 把 {@code else} 改成 {@code else if(argc==3)}）
     * 已在该路径修好。也就是说：这是一个**已确认、已修复**的缺陷，再跑只会反复复现历史，
     * 对发现新缺陷没有增量。</li>
     * </ul>
     */
    private static final Set<String> RETIRED = Set.of("DEFAULT_LENGTH_SLOT", "STRFTIME_DATETIME_ARG");

    private static final boolean RETIRED_ON = Boolean.parseBoolean(System.getProperty("pstC5Retired", "false"));

    private static final String DEFAULT_TABLE = "pst-function-equivalence-rules.tsv";

    private static final Map<String, Rule> RULE_OF = new HashMap<>();

    public static String ruleOf(String sql) {
        Rule rule = RULE_OF.get(sql);
        return rule == null ? "" : rule.name;
    }

    private static List<Rule> cache;
    private static String cachePath;


    private SQLite3_PST_F_Mutants() {
    }

    public static List<Rule> rules() {
        String path = System.getProperty("pst.rules", DEFAULT_TABLE);
        if (cache != null && path.equals(cachePath)) {
            return cache;
        }
        List<Rule> list = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(Paths.get(path))) {
                if (line.isEmpty() || line.startsWith("function\t")) {
                    continue;
                }
                String[] f = line.split("\t", -1);
                if (f.length < 6 || "!".equals(f[1]) || SKIP.contains(f[0])) {
                    continue;
                }
                // f[3] 是规则名：已退役的确认缺陷默认不跑（见 RETIRED 注释）
                if (!RETIRED_ON && RETIRED.contains(f[3])) {
                    continue;
                }
                boolean append = "0".equals(f[1]);
                String slot = append ? "*" : f[1];
                try {
                    list.add(new Rule(f[0], slot, append, Integer.parseInt(f[2]), f[3], f[4], f[5]));
                } catch (NumberFormatException e) {
                    continue;
                }
            }
        } catch (Exception e) {
            list = new ArrayList<>();
        }
        cache = list;
        cachePath = path;
        return cache;
    }

    /** 对该调用适用的规则：数字槽要求槽位存在；`*` 行要求变体元数为 n 或 n+1。 */
    public static List<Rule> applicable(String func, int n) {
        List<Rule> out = new ArrayList<>();
        String key = func.toUpperCase();
        for (Rule r : rules()) {
            if (!r.func.equals(key)) {
                continue;
            }
            if ("*".equals(r.slot)) {
                if (r.arity == n + (r.append ? 1 : 0)) {
                    out.add(r);
                }
            } else {
                int slot = Integer.parseInt(r.slot);
                // 数字槽规则必须与调用元数一致：律档 arity 描述的是"本条律适用的元数"，
                // 忽略它会把 1 实参律套到 2 实参调用上（如 RTRIM/TRIM_IDEMPOTENT）。
                if (slot <= n && r.arity == n) {
                    out.add(r);
                }
            }
        }
        return out;
    }

    /** 全生成：每条适用规则都产出一条 S_f_mutation。 */
    public static List<String> generate(SQLite3_PST_F_Folder.Fold fold) {
        List<String> out = new ArrayList<>();
        if (fold == null || fold.slots.isEmpty()) {
            return out;
        }
        int n = fold.slots.size();
        Set<String> seen = new LinkedHashSet<>();
        RULE_OF.clear();
        for (Rule r : applicable(fold.func, n)) {
            List<String> args = new ArrayList<>();
            for (SQLite3_PST_F_Folder.Slot s : fold.slots) {
                args.add(s.text);
            }
            String body = substitute(r.rewrite, args);
            String mutant;
            if ("*".equals(r.slot)) {
                mutant = fold.sql.substring(0, fold.callStart) + fold.func + "(" + body + ")"
                        + fold.sql.substring(fold.callEnd);
            } else {
                int index = Integer.parseInt(r.slot) - 1;
                mutant = fold.replace(index, body);
            }
            if (seen.add(mutant)) {
                RULE_OF.put(mutant, r);
                out.add(mutant);
            }
        }
        return out;
    }

    /**
     * 已判一致的那条变体自己的 fold，供 C6 放大使用：放大包的是它改写过的那个槽（3.4.2）。
     * 整表规则（slot 为 {@code *}、或整调用替换）改变了调用宽度，槽与实参的对应关系不再成立，
     * 这种变体不送放大，返回 null。
     */
    public static SQLite3_PST_F_Folder.Fold foldOf(SQLite3_PST_F_Folder.Fold fold, String mutant) {
        Rule rule = RULE_OF.get(mutant);
        if (rule == null || "*".equals(rule.slot)) {
            return null;
        }
        List<String> args = new ArrayList<>();
        for (SQLite3_PST_F_Folder.Slot s : fold.slots) {
            args.add(s.text);
        }
        String body = substituteBody(rule, fold.func, args);
        SQLite3_PST_F_Folder.Fold own = fold.withSlot(Integer.parseInt(rule.slot) - 1, body);
        return own != null && mutant.equals(own.sql) ? own : null;
    }

    /** 与 generate 同口径地重算子实体，保证 foldOf 得到的槽文本与那条变体逐字一致。 */
    private static String substituteBody(Rule rule, String func, List<String> args) {
        return substitute(rule.rewrite, args);
    }
    /** 把 @1..@n 换成实参原文，加括号保证优先级不变。 */
    private static String substitute(String template, List<String> args) {
        StringBuilder sb = new StringBuilder(template);
        for (int k = args.size(); k >= 1; k--) {
            String token = "@" + k;
            int idx;
            while ((idx = sb.indexOf(token)) >= 0) {
                int end = idx + token.length();
                boolean boundary = end >= sb.length() || !Character.isDigit(sb.charAt(end));
                if (!boundary) {
                    break;
                }
                sb.replace(idx, end, "(" + args.get(k - 1) + ")");
            }
        }
        return sb.toString();
    }
}
