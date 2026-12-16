package sqlancer.cockroachdb.PST;

import java.util.ArrayList;
import java.util.List;

/**
 * C4：把 S_f 中那个函数调用的实参槽精确折叠出来，产出可无损还原的 S_f_fold。
 * 只做结构提取，不做变异（变异与判定留给 C5）。
 */
public final class CockroachDB_PST_F_Folder {

    /** 一个实参槽。区间坐标以 S_f 全文为基准，左闭右开。 */
    public static final class Slot {
        public final int index;
        public final String text;
        public final int start;
        public final int end;
        public final String kind;
        public final String law;

        Slot(int index, String text, int start, int end, String kind, String law) {
            this.index = index;
            this.text = text;
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.law = law;
        }

        @Override
        public String toString() {
            return index + ":" + kind + "/" + law + "=" + text;
        }
    }

    /** 折叠结果。 */
    public static final class Fold {
        public final String sql;
        public final String func;
        public final int callStart;
        public final int callEnd;
        public final List<Slot> slots;

        Fold(String sql, String func, int callStart, int callEnd, List<Slot> slots) {
            this.sql = sql;
            this.func = func;
            this.callStart = callStart;
            this.callEnd = callEnd;
            this.slots = slots;
        }


        /** 把第 index 个槽替换成 text，其余字节不动（C5 的入口）。 */
        public String replace(int index, String text) {
            Slot slot = slots.get(index);
            return sql.substring(0, slot.start) + text + sql.substring(slot.end);
        }

        /**
         * 以“第 index 个槽被替换成 text”为前提，返回一条新的 fold：sql 做同样的替换，
         * 该槽的 end 随新文本长度移动，其后各槽的区间整体平移。
         * C6 放大必须落在“已判一致的那条变体”上（3.4.2），需要那条变体自己的槽区间，入口在此。
         * 越界或区间异常返回 null，调用方跳过放大即可。
         */
        public Fold withSlot(int index, String text) {
            Slot target = slots.get(index);
            if (target.start < 0 || target.end > sql.length() || target.end < target.start) {
                return null;
            }
            int delta = text.length() - (target.end - target.start);
            List<Slot> moved = new ArrayList<>(slots.size());
            for (Slot s : slots) {
                int start = s.start;
                int end = s.end;
                String body = s.text;
                if (s.index == target.index) {
                    end = start + text.length();
                    body = text;
                } else if (s.start >= target.end) {
                    start += delta;
                    end += delta;
                }
                moved.add(new Slot(s.index, body, start, end, s.kind, s.law));
            }
            StringBuilder sb = new StringBuilder(sql);
            sb.replace(target.start, target.end, text);
            int callEndMoved = callEnd >= target.end ? callEnd + delta : callEnd;
            return new Fold(sb.toString(), func, callStart, callEndMoved, moved);
        }
    }

    private CockroachDB_PST_F_Folder() {
    }

    /** 折叠失败（定位不到调用、实参切分与注入器不一致）返回 null。 */
    public static Fold fold(CockroachDB_PST_F_Injector.Injection injection) {
        if (injection == null || injection.call == null || injection.args == null) {
            return null;
        }
        String sql = injection.sql;
        int callStart = injection.callStart;
        int callEnd = injection.callEnd;
        if (callStart < 0 || callEnd > sql.length() || callEnd <= callStart) {
            return null;
        }
        if (!sql.substring(callStart, callEnd).equals(injection.call)) {
            return null;
        }
        int open = sql.indexOf('(', callStart);
        if (open < 0 || open >= callEnd) {
            return null;
        }
        String name = sql.substring(callStart, open).trim();
        if (!name.equals(injection.func)) {
            return null;
        }
        int close = matchingParen(sql, open, callEnd);
        if (close < 0) {
            return null;
        }
        List<int[]> spans = splitArguments(sql, open + 1, close);
        if (spans.size() != injection.args.size()) {
            return null;
        }
        List<Slot> slots = new ArrayList<>();
        for (int i = 0; i < spans.size(); i++) {
            int[] span = spans.get(i);
            String text = sql.substring(span[0], span[1]);
            if (!text.equals(injection.args.get(i))) {
                return null;
            }
            int slot = i + 1;
            slots.add(new Slot(slot, text, span[0], span[1], CockroachDB_PST_F_Ranges.kind(injection.func, slot),
                    CockroachDB_PST_F_Ranges.law(injection.func, slot)));
        }
        StringBuilder foldView = new StringBuilder(sql);
        for (int i = slots.size() - 1; i >= 0; i--) {
            Slot slot = slots.get(i);
            foldView.replace(slot.start, slot.end, "[[" + slot.index + ":" + slot.text + "]]");
        }
        return new Fold(sql, injection.func, callStart, callEnd, slots);
    }

    /** 从 open 处的 '(' 找到配对的 ')'，不超过 limit。 */
    private static int matchingParen(String sql, int open, int limit) {
        int depth = 0;
        for (int i = open; i < limit; i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipQuoted(sql, i, limit);
                continue;
            }
            if (depth == 0 && c == '[') {
                i = skipBracket(sql, i, limit);
                continue;
            }
            if (c == '(') {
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

    /** 按顶层逗号切实参，返回各段 [start,end)（已去掉首尾空白）。 */
    private static List<int[]> splitArguments(String sql, int from, int to) {
        List<int[]> spans = new ArrayList<>();
        int depth = 0;
        int start = from;
        for (int i = from; i < to; i++) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipQuoted(sql, i, to);
                continue;
            }
            if (depth == 0 && c == '[') {
                i = skipBracket(sql, i, to);
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                spans.add(trim(sql, start, i));
                start = i + 1;
            }
        }
        spans.add(trim(sql, start, to));
        return spans;
    }

    private static int[] trim(String sql, int from, int to) {
        int start = from;
        int end = to;
        while (start < end && Character.isWhitespace(sql.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(sql.charAt(end - 1))) {
            end--;
        }
        return new int[] { start, end };
    }

    /** 跳过引号串（'' 转义沿用 SQL 规则），返回收尾引号的位置。 */
    private static int skipQuoted(String sql, int from, int limit) {
        char quote = sql.charAt(from);
        for (int i = from + 1; i < limit; i++) {
            char c = sql.charAt(i);
            if (c == quote) {
                if (i + 1 < limit && sql.charAt(i + 1) == quote) {
                    i++;
                    continue;
                }
                return i;
            }
        }
        return limit - 1;
    }

    /** 跳过 [标识符]，返回 ']' 的位置。 */
    private static int skipBracket(String sql, int from, int limit) {
        for (int i = from + 1; i < limit; i++) {
            if (sql.charAt(i) == ']') {
                return i;
            }
        }
        return limit - 1;
    }
}
