package sqlancer.cockroachdb.PST;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.HashSet;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** C5：把实参槽按等价规则改写成另一种写法，产出全部 S_f_mutation（不做抽样）。 */
public final class CockroachDB_PST_F_Mutants {

    public static final class Rule {
        public final String func;
        public final String slot;
        /** `-` 槽：规则替换整个调用（`NULLIF(a,b)` → `CASE WHEN a=b …`），不是替换某个实参。 */
        public final boolean whole;
        public final boolean append;
        public final int arity;
        public final String name;
        public final String level;
        public final String rewrite;
        /** 前提条件：只在实参文本满足该条件时才产变体（`NULL_ARG_1` = 第 1 个实参就是 NULL 字面量）。 */
        public final String when;

        Rule(String func, String slot, boolean whole, boolean append, int arity, String name, String level,
                String rewrite, String when) {
            this.func = func;
            this.slot = slot;
            this.whole = whole;
            this.append = append;
            this.arity = arity;
            this.name = name;
            this.level = level;
            this.rewrite = rewrite;
            this.when = when;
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

    /**
     * 默认读本库自己的规则表。共享表是 SQLite 的模板（typeof、REPLICATE 等按 SQLite 语义写），
     * 直接套到本库会让每条模板都报“函数不存在/语法错误”，单侧报错被当成背离，归档瞬间爆量。
     * 换库仍可用 -Dpst.rules=<文件> 指定。
     */
    private static final String DEFAULT_TABLE = "pst-crdb-rules.tsv";

    private static final Map<String, Rule> RULE_OF = new HashMap<>();

    /** 运算符律没有 Rule 结构（它不挂在函数上），单独存"变体 → 律名"。 */
    private static final Map<String, String> OP_RULE_OF = new HashMap<>();

    public static String ruleOf(String sql) {
        Rule rule = RULE_OF.get(sql);
        if (rule != null) {
            return rule.name;
        }
        String op = OP_RULE_OF.get(sql);
        return op == null ? "" : op;
    }

    private static List<Rule> cache;
    private static String cachePath;


    private CockroachDB_PST_F_Mutants() {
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
                boolean whole = "-".equals(f[1]);
                boolean append = "0".equals(f[1]);
                String slot = append ? "*" : f[1];
                try {
                    String when = f.length > 8 ? f[8] : "";
                    list.add(new Rule(f[0], slot, whole, append, Integer.parseInt(f[2]), f[3], f[4], f[5], when));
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
            if (r.whole) {
                if (r.arity == n) {
                    out.add(r);
                }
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
    public static List<String> generate(CockroachDB_PST_F_Folder.Fold fold) {
        List<String> out = new ArrayList<>();
        if (fold == null || fold.slots.isEmpty()) {
            return out;
        }
        int n = fold.slots.size();
        Set<String> seen = new LinkedHashSet<>();
        RULE_OF.clear();
        for (Rule r : applicable(fold.func, n)) {
            List<String> args = new ArrayList<>();
            for (CockroachDB_PST_F_Folder.Slot s : fold.slots) {
                args.add(s.text);
            }
            if (!precondition(r.when, args)) {
                continue;
            }
            String body = substitute(r.rewrite, args, !NO_PAREN_WINDOW.contains(fold.func.toUpperCase(Locale.ROOT)));
            String mutant;
            if (r.whole) {
                mutant = fold.sql.substring(0, fold.callStart) + body + fold.sql.substring(fold.callEnd);
            } else if ("*".equals(r.slot)) {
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
     * C5 运算符律：{@code x IN (e1,…,en)} ≡ {@code (x=e1) OR … OR (x=en)}。IN 是"逐元素等值比较再取或"
     * 的语法糖，这条律没有任何前提条件，因此不需要前置判断。
     * <p>
     * 之所以要单独一层：母本的规则槽只认 {@code func(args)}，{@code IN} 是运算符不是函数，
     * 规则引擎根本看不见它。MySQL 侧 {@code 早期报告}（{@code 0 IN (NULL,'0.5')} 返回 1）、
     * {@code 早期报告}（{@code IN} 与 {@code =} 不等价）、{@code 早期报告}（{@code IN} + CONCAT + 子查询）
     * 三条都落在 IN 上，不补这一层就机制上覆盖不到。
     */
    public static List<String> generateOperators(String sql) {
        List<String> out = new ArrayList<>();
        distinctRow(sql, out);
        groupByIdentity(sql, out);
        String lower = sql.toLowerCase();
        int from = 0;
        while (true) {
            int at = lower.indexOf(" in (", from);
            if (at < 0) {
                break;
            }
            from = at + 1;
            int end = matchingParen(sql, at + 4);
            if (end < 0) {
                continue;
            }
            String left = leftOperand(sql, at);
            List<String> items = splitTopLevel(sql.substring(at + 5, end));
            if (left.isEmpty() || items.size() < 1) {
                continue;
            }
            boolean skip = false;
            for (String item : items) {
                if (item.trim().isEmpty() || item.toLowerCase().contains(" in ")) {
                    skip = true;
                    break;
                }
            }
            if (skip) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) {
                    sb.append(" OR ");
                }
                sb.append("((").append(left).append(") = (").append(items.get(i).trim()).append("))");
            }
            int leftEnd = at;
            while (leftEnd > 0 && Character.isWhitespace(sql.charAt(leftEnd))) {
                leftEnd--;
            }
            int leftStart = leftEnd - left.length();
            if (leftStart < 0 || !sql.substring(leftStart, leftEnd).equals(left)) {
                continue;
            }
            String mutant = sql.substring(0, leftStart) + "(" + sb + ")" + sql.substring(end + 1);
            if (out.contains(mutant)) {
                continue;
            }
            OP_RULE_OF.put(mutant, "C5:OP:IN_EXPAND_OR");
            out.add(mutant);
        }
        return out;
    }

    /**
     * 上下文律：{@code DISTINCTROW} 与 {@code DISTINCT} 同义（文档：单表时完全等价）。
     * 只把关键字换掉，不碰表达式。早期报告（{@code SELECT DISTINCTROW REPEAT(…) } 输出被重复一次）
     * 只有在这种"同义关键字互换"下才会暴露。
     */
    private static void distinctRow(String sql, List<String> out) {
        int at = sql.toLowerCase().indexOf("distinctrow");
        if (at < 0) {
            return;
        }
        String mutant = sql.substring(0, at) + "DISTINCT" + sql.substring(at + "distinctrow".length());
        OP_RULE_OF.put(mutant, "C5:CTX:DISTINCTROW_AS_DISTINCT");
        out.add(mutant);
    }

    /**
     * 上下文律：逐行标量表达式加上 {@code GROUP BY 同一表达式} 后，结果集不变
     * （分组只合并"该表达式取值相同"的行）。早期报告（{@code REPLACE} 在 GROUP BY 下少一个字符）
     * 只在两种上下文下对比才会暴露，规则槽和运算符槽都看不见它。
     */
    private static void groupByIdentity(String sql, List<String> out) {
        String lower = sql.toLowerCase();
        for (String agg : new String[] { "max(", "min(", "sum(", "avg(", "count(", "group_concat(", " over(" }) {
            if (lower.replace(" ", "").contains(agg)) {
                return;
            }
        }
        if (!lower.contains(" from ") || lower.contains(" group by ") || lower.contains(" union ")
                || lower.contains(" having ") || !lower.trim().toLowerCase().startsWith("select")) {
            return;
        }
        int from = lower.indexOf(" from ");
        String list = sql.substring("select".length(), from).trim();
        if (list.toLowerCase().startsWith("distinct")) {
            return;
        }
        int depth = 0;
        int comma = -1;
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                comma = i;
                break;
            }
        }
        if (comma >= 0) {
            // 多列投影下追加 GROUP BY 会撞 ONLY_FULL_GROUP_BY / 隐藏列，属于我们自己的构造错误
            return;
        }
        String expr = list.trim();
        // 去掉 select 项的别名（`… AS ref2`），否则拼出来的 GROUP BY 是非法 SQL
        expr = expr.replaceAll("(?i)\\s+AS\\s+`?\\w+`?$", "").trim();
        if (expr.isEmpty() || expr.toLowerCase().contains("select")) {
            return;
        }
        String mutant = sql + " GROUP BY " + expr;
        OP_RULE_OF.put(mutant, "C5:CTX:GROUPBY_SCALAR_IDENTITY");
        out.add(mutant);
    }

    private static int matchingParen(String sql, int open) {
        int depth = 0;
        for (int i = open; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                int close = i + 1;
                while (close < sql.length() && sql.charAt(close) != '\'') {
                    close += sql.charAt(close) == '\'' ? 2 : 1;
                }
                i = close;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<String> splitTopLevel(String body) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\'') {
                int close = i + 1;
                while (close < body.length() && body.charAt(close) != '\'') {
                    close += body.charAt(close) == '\'' ? 2 : 1;
                }
                i = close;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                out.add(body.substring(start, i));
                start = i + 1;
            }
        }
        out.add(body.substring(start));
        return out;
    }

    /** 从 IN 往前取出左操作数：标识符链、函数调用、括号串、字面量。取不到就当空串（放弃改写）。 */
    private static String leftOperand(String sql, int inAt) {
        int i = inAt - 1;
        while (i >= 0 && Character.isWhitespace(sql.charAt(i))) {
            i--;
        }
        int end = i + 1;
        if (i >= 0 && sql.charAt(i) == ')') {
            int depth = 0;
            for (; i >= 0; i--) {
                char c = sql.charAt(i);
                if (c == ')') {
                    depth++;
                } else if (c == '(') {
                    depth--;
                    if (depth == 0) {
                        i--;
                        break;
                    }
                }
            }
            while (i >= 0 && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_'
                    || sql.charAt(i) == '.' || sql.charAt(i) == '`')) {
                i--;
            }
            return sql.substring(i + 1, end);
        }
        while (i >= 0 && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_' || sql.charAt(i) == '.'
                || sql.charAt(i) == '`' || sql.charAt(i) == '\'' || sql.charAt(i) == '$')) {
            i--;
        }
        String token = sql.substring(i + 1, end);
        boolean skip = token.isEmpty() || "not".equalsIgnoreCase(token);
        return skip ? "" : token;
    }

    /**
     * 前提条件。规则写成"任何时候都成立"的恒等律，遇到只在特定输入下成立的律就会造假阳性；
     * 这类律必须带前提，由这里在**实参文本**上判定（不引入额外的 SQL 包裹，免得 CASE 的类型收敛
     * 把要测的差异吃掉——早期报告 正是这种情况）。
     */
    private static boolean precondition(String when, List<String> args) {
        if (when == null || when.isEmpty()) {
            return true;
        }
        for (String token : when.split("&")) {
            if (token.startsWith("NULL_ARG_")) {
                int k;
                try {
                    k = Integer.parseInt(token.substring("NULL_ARG_".length()));
                } catch (NumberFormatException e) {
                    return false;
                }
                if (k > args.size() || !args.get(k - 1).trim().equalsIgnoreCase("NULL")) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 多参数窗口函数在 MySQL 里不接受带括号的实参：{@code LEAD((5),(6),NULL)} 直接 1064，
     * 而 {@code LEAD(5,6,NULL)} 正常。这些函数的实参按空串替换、不额外加括号。
     */
    private static final Set<String> NO_PAREN_WINDOW = new HashSet<>(Arrays.asList("LEAD", "LAG", "NTILE", "NTH_VALUE"));

    /**
     * 已判一致的那条变体自己的 fold，供 C6 放大使用：放大包的是它改写过的那个槽（3.4.2）。
     * 整表规则（slot 为 {@code *}、或整调用替换）改变了调用宽度，槽与实参的对应关系不再成立，
     * 这种变体不送放大，返回 null。
     */
    public static CockroachDB_PST_F_Folder.Fold foldOf(CockroachDB_PST_F_Folder.Fold fold, String mutant) {
        Rule rule = RULE_OF.get(mutant);
        if (rule == null || "*".equals(rule.slot) || rule.whole) {
            return null;
        }
        List<String> args = new ArrayList<>();
        for (CockroachDB_PST_F_Folder.Slot s : fold.slots) {
            args.add(s.text);
        }
        String body = substituteBody(rule, fold.func, args);
        CockroachDB_PST_F_Folder.Fold own = fold.withSlot(Integer.parseInt(rule.slot) - 1, body);
        return own != null && mutant.equals(own.sql) ? own : null;
    }

    /** 与 generate 同口径地重算子实体（含 MySQL 系的括号抑制），保证与那条变体逐字一致。 */
    private static String substituteBody(Rule rule, String func, List<String> args) {
        return substitute(rule.rewrite, args, !NO_PAREN_WINDOW.contains(func.toUpperCase(Locale.ROOT)));
    }
    /** 把 @1..@n 换成实参原文；{@code paren} 为真时加括号保证优先级不变。 */
    private static String substitute(String template, List<String> args, boolean paren) {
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
                String arg = args.get(k - 1);
                sb.replace(idx, end, paren ? "(" + arg + ")" : arg);
            }
        }
        return sb.toString();
    }
}
