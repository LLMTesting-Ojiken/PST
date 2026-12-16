package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;

import sqlancer.IgnoreMeException;
import sqlancer.sqlite3.SQLite3GlobalState;
import sqlancer.sqlite3.SQLite3Visitor;
import sqlancer.sqlite3.ast.SQLite3Aggregate;
import sqlancer.sqlite3.ast.SQLite3Constant;
import sqlancer.sqlite3.ast.SQLite3Expression;
import sqlancer.sqlite3.ast.SQLite3Expression.SQLite3ColumnName;
import sqlancer.sqlite3.ast.SQLite3Select;
import sqlancer.sqlite3.ast.SQLite3Select.SelectType;
import sqlancer.sqlite3.ast.SQLite3SetClause;
import sqlancer.sqlite3.ast.SQLite3SetClause.SQLite3ClauseType;
import sqlancer.sqlite3.gen.SQLite3Common;
import sqlancer.sqlite3.gen.SQLite3ExpressionGenerator;
import sqlancer.sqlite3.schema.SQLite3Schema;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Column;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Tables;
import sqlancer.sqlite3.schema.SQLite3Schema.SQLite3Table;

/**
 * Structural seed profile for PST.
 *
 * <p>
 * SQLancer's native synthesizer draws every structural clause with
 * {@code getBooleanWithRatherLowProbability()} (1/10), so roughly two thirds of the seeds are a flat
 * single-table projection with an optional WHERE clause. The clauses are decided here instead, with
 * their own probabilities, so a bigger share of seeds carries GROUP BY / HAVING / ORDER BY + LIMIT /
 * JOIN / set operations for the mutation stages to work on.
 *
 * <p>
 * The seed is assembled from the SQLancer SQLite3 AST (no text splicing), and only the clauses that
 * the PST injection path accepts are emitted: LIMIT never appears without an ORDER BY at the same
 * level, projections always contain a real {@code table.column} reference, and under GROUP BY the
 * projection is restricted to group terms plus aggregates.
 *
 * <p>
 * Disabled by default; enable with {@code -Dpst.sqlite.seedProfile=structural}. Every probability is
 * a system property, so an A/B run needs no rebuild.
 */
public final class SQLite3_PST_StructuralSeedGenerator {

    private SQLite3_PST_StructuralSeedGenerator() {
    }

    private static final String PROFILE = System.getProperty("pst.sqlite.seedProfile", "native").trim()
            .toLowerCase(java.util.Locale.ROOT);

    private static final int SHARE = percent("pst.sqlite.structuralSeedPercent", 100);
    private static final int P_GROUP_BY = percent("pst.sqlite.seedGroupBy", 55);
    private static final int P_HAVING = percent("pst.sqlite.seedHaving", 50);
    private static final int P_ORDER_BY = percent("pst.sqlite.seedOrderBy", 30);
    private static final int P_LIMIT = percent("pst.sqlite.seedLimit", 25);
    private static final int P_JOIN = percent("pst.sqlite.seedJoin", 40);
    private static final int P_WHERE = percent("pst.sqlite.seedWhere", 55);
    private static final int P_WHERE_DUAL = percent("pst.sqlite.seedWhereDualPercent", 60);
    private static final int P_HAVING_DUAL = percent("pst.sqlite.seedHavingDualPercent", 0);
    private static final int P_SET_OP = percent("pst.sqlite.seedSetOp", 12);
    private static final int P_DISTINCT = percent("pst.sqlite.seedDistinct", 20);
    private static final int P_EXPR_PROJECTION = percent("pst.sqlite.seedExprProjection", 50);
    private static final int MAX_COLUMN_PROJECTIONS = percent("pst.sqlite.seedMaxProjections", 1);
    private static final int MAX_GROUP_TERMS = percent("pst.sqlite.seedMaxGroupTerms", 3);
    private static final int MAX_AGGREGATES = Math.max(1, Integer.getInteger("pst.sqlite.seedMaxAggregates", 1));

    private static final LongAdder DRAWS = new LongAdder();
    private static final LongAdder EMITTED = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder GROUP_BY = new LongAdder();
    private static final LongAdder HAVING = new LongAdder();
    private static final LongAdder HAVING_DUAL = new LongAdder();
    private static final LongAdder AGGREGATE = new LongAdder();
    private static final LongAdder ORDER_BY = new LongAdder();
    private static final LongAdder LIMIT = new LongAdder();
    private static final LongAdder JOIN = new LongAdder();
    private static final LongAdder WHERE = new LongAdder();
    private static final LongAdder WHERE_DUAL = new LongAdder();
    private static final LongAdder SET_OP = new LongAdder();
    private static final LongAdder DISTINCT = new LongAdder();
    private static final LongAdder CLAUSES = new LongAdder();

    private static int percent(String key, int fallback) {
        return Math.max(0, Math.min(100, Integer.getInteger(key, fallback)));
    }

    public static boolean enabled() {
        return "structural".equals(PROFILE) || "both".equals(PROFILE);
    }

    /** Whether this seed should come from the structural profile rather than the native synthesizer. */
    public static boolean draw() {
        return enabled() && ThreadLocalRandom.current().nextInt(100) < SHARE;
    }

    /**
     * Builds one structural seed. Returns {@code null} when the schema cannot supply it or the AST
     * refuses a draw; the caller falls back to the native synthesizer for that attempt.
     */
    public static String next(SQLite3GlobalState state) {
        DRAWS.increment();
        try {
            SQLite3Schema schema = state.getSchema();
            SQLite3Tables tables = schema.getRandomTableNonEmptyTables();
            List<SQLite3Column> columns = tables.getColumns();
            if (tables.getTables().isEmpty() || columns.isEmpty()) {
                FAILED.increment();
                return null;
            }
            SQLite3ExpressionGenerator gen = new SQLite3ExpressionGenerator(state).setColumns(columns);
            SQLite3ExpressionGenerator aggGen = new SQLite3ExpressionGenerator(state).setColumns(columns)
                    .allowAggregateFunctions();
            SQLite3Select select = new SQLite3Select();
            int clauses = 0;
            if (percentHit(P_DISTINCT)) {
                select.setSelectType(SelectType.DISTINCT);
                DISTINCT.increment();
                clauses++;
            } else {
                select.setSelectType(SelectType.ALL);
            }
            boolean groupBy = percentHit(P_GROUP_BY);
            if (groupBy) {
                // Group terms come first and the aggregates are built over the group columns only:
                // the injection path rejects an aggregate whose argument is a sibling (non-grouped) column.
                List<SQLite3Column> groupColumns = new ArrayList<>();
                int groupSize = 1 + ThreadLocalRandom.current().nextInt(Math.min(MAX_GROUP_TERMS, columns.size()));
                while (groupColumns.size() < groupSize) {
                    SQLite3Column candidate = randomColumn(columns);
                    // Repeating a group column produces "GROUP BY rt0.c1, rt0.c1" and a duplicated
                    // projection, which only wastes the draw and can make later rewrites ambiguous.
                    if (!groupColumns.contains(candidate)) {
                        groupColumns.add(candidate);
                    }
                }
                List<SQLite3Expression> groupTerms = new ArrayList<>();
                for (SQLite3Column column : groupColumns) {
                    groupTerms.add(columnRef(column));
                }
                select.setGroupByClause(groupTerms);
                GROUP_BY.increment();
                clauses++;
                List<SQLite3Expression> projections = new ArrayList<>(groupTerms);
                boolean randomAggregates = "random".equals(System.getProperty("pst.sqlite.seedAggregateSource",
                        "random").trim().toLowerCase(java.util.Locale.ROOT));
                for (int i = 0; i < 1 + ThreadLocalRandom.current().nextInt(MAX_AGGREGATES); i++) {
                    // aggGen.getAggregateFunction is not usable here: it draws its argument through the
                    // expression generator, which itself allows aggregates, and "AVG(... MIN(...) ...)"
                    // is refused by SQLite as misuse of an aggregate function. The argument therefore
                    // comes from the scalar-only generator, which keeps the pool "any expression" this
                    // variant relies on without ever nesting an aggregate.
                    SQLite3Expression aggregate = randomAggregates ? aggregateOverExpression(gen)
                            : aggregateOver(groupColumns);
                    if (aggregate != null) {
                        projections.add(aggregate);
                        AGGREGATE.increment();
                    }
                }
                select.setFetchColumns(projections);
                if (percentHit(P_HAVING)) {
                    SQLite3Expression having = aggGen.generateExpression();
                    // A random HAVING predicate can eliminate every group, which turns the whole seed
                    // into an empty result and gets it refused by the non-empty probe. OR-ing a second
                    // aggregate predicate keeps both sides value-carrying while making it much more
                    // likely that at least one group survives.
                    if (having != null && percentHit(P_HAVING_DUAL)) {
                        SQLite3Expression alternative = aggGen.generateExpression();
                        if (alternative != null) {
                            having = new SQLite3Expression.Sqlite3BinaryOperation(having, alternative,
                                    SQLite3Expression.Sqlite3BinaryOperation.BinaryOperator.OR);
                            HAVING_DUAL.increment();
                        }
                    }
                    if (having != null) {
                        select.setHavingClause(having);
                        HAVING.increment();
                        clauses++;
                    }
                }
            } else {
                // Wide column projection, as in the TiDB PST generator: more column-valued slots means
                // fewer injections land on an expression-only slot and get refused for being columnless.
                List<SQLite3Expression> projections = new ArrayList<>();
                int width = 1 + ThreadLocalRandom.current().nextInt(Math.min(MAX_COLUMN_PROJECTIONS, columns.size()));
                for (int i = 0; i < width; i++) {
                    projections.add(columnRef(randomColumn(columns)));
                }
                if (percentHit(P_EXPR_PROJECTION)) {
                    SQLite3Expression scalar = gen.generateExpression();
                    if (scalar != null) {
                        projections.add(scalar);
                    }
                }
                select.setFetchColumns(projections);
            }
            // The from list and the join chain must not mention the same table twice: a table that
            // appears both in the comma list and as a join target makes every qualified reference to
            // it ambiguous ("ambiguous column name: rt0.c1") and the seed never even plans.
            List<SQLite3Table> fromTables = new ArrayList<>(tables.getTables());
            if (tables.getTables().size() > 1 && percentHit(P_JOIN)) {
                List<SQLite3Expression.Join> joins = gen.getRandomJoinClauses(tables.getTables());
                if (!joins.isEmpty()) {
                    List<SQLite3Table> joinedTables = new ArrayList<>();
                    for (SQLite3Expression.Join join : joins) {
                        joinedTables.add(join.getTable());
                    }
                    List<SQLite3Table> remaining = new ArrayList<>(tables.getTables());
                    remaining.removeAll(joinedTables);
                    if (!remaining.isEmpty()) {
                        fromTables = remaining;
                        select.setJoinClauses(joins);
                        JOIN.increment();
                        clauses++;
                    }
                }
            }
            select.setFromList(SQLite3Common.getTableRefs(fromTables, schema));
            // A grouped seed with a selective WHERE goes empty far more often than a flat one, and
            // an empty seed is dropped by the non-empty probe, so the grouped draw gets half the rate.
            if (percentHit(groupBy ? Math.max(1, P_WHERE / 2) : P_WHERE)) {
                SQLite3Expression where = gen.generateExpression();
                // A single random predicate is an AND of every condition it contains, so it tends
                // to match nothing. OR-ing in a second independent predicate keeps both parameters
                // value-carrying while cutting the chance that the whole seed returns zero rows.
                if (where != null && percentHit(P_WHERE_DUAL)) {
                    SQLite3Expression alternative = gen.generateExpression();
                    if (alternative != null) {
                        where = new SQLite3Expression.Sqlite3BinaryOperation(where, alternative,
                                SQLite3Expression.Sqlite3BinaryOperation.BinaryOperator.OR);
                        WHERE_DUAL.increment();
                    }
                }
                if (where != null) {
                    select.setWhereClause(where);
                    WHERE.increment();
                    clauses++;
                }
            }
            boolean orderBy = percentHit(P_ORDER_BY);
            if (orderBy) {
                select.setOrderByClauses(gen.generateOrderBys());
                ORDER_BY.increment();
                clauses++;
            }
            // LIMIT only with an ORDER BY on the same level: the PST injection path rejects an
            // unordered LIMIT because the first row would be plan dependent.
            if (orderBy && percentHit(P_LIMIT)) {
                select.setLimitClause(SQLite3Constant.createIntConstant(1 + ThreadLocalRandom.current().nextInt(200)));
                LIMIT.increment();
                clauses++;
                if (percentHit(50)) {
                    select.setOffsetClause(SQLite3Constant.createIntConstant(ThreadLocalRandom.current().nextInt(50)));
                }
            }
            SQLite3Expression expression = select;
            if (!groupBy && !orderBy && percentHit(P_SET_OP)) {
                SQLite3Select right = new SQLite3Select();
                List<SQLite3Expression> rightProjection = new ArrayList<>();
                rightProjection.add(columnRef(randomColumn(columns)));
                right.setFetchColumns(rightProjection);
                right.setFromList(SQLite3Common.getTableRefs(tables.getTables(), schema));
                expression = new SQLite3SetClause(select, right, SQLite3ClauseType.getRandom());
                SET_OP.increment();
                clauses++;
            }
            CLAUSES.add(clauses);
            EMITTED.increment();
            return SQLite3Visitor.asString(expression) + ";";
        } catch (IgnoreMeException ignored) {
            FAILED.increment();
            return null;
        } catch (RuntimeException ignored) {
            FAILED.increment();
            return null;
        }
    }

    private static boolean percentHit(int percentage) {
        return percentage > 0 && ThreadLocalRandom.current().nextInt(100) < percentage;
    }

    private static SQLite3Column randomColumn(List<SQLite3Column> columns) {
        return columns.get(ThreadLocalRandom.current().nextInt(columns.size()));
    }

    private static SQLite3Expression columnRef(SQLite3Column column) {
        return new SQLite3ColumnName(column, null);
    }

    /**
     * An aggregate whose only argument is one of the group columns. Ordered aggregates
     * (GROUP_CONCAT / STRING_AGG / JSON_GROUP_*) are deliberately excluded: the planner skips them as
     * order-sensitive, so drawing them would only produce seeds that get skipped later.
     */
    private static SQLite3Expression aggregateOver(List<SQLite3Column> groupColumns) {
        SQLite3Aggregate.SQLite3AggregateFunction[] functions = { SQLite3Aggregate.SQLite3AggregateFunction.COUNT,
                SQLite3Aggregate.SQLite3AggregateFunction.MIN, SQLite3Aggregate.SQLite3AggregateFunction.MAX,
                SQLite3Aggregate.SQLite3AggregateFunction.SUM, SQLite3Aggregate.SQLite3AggregateFunction.AVG,
                SQLite3Aggregate.SQLite3AggregateFunction.COUNT_ALL };
        SQLite3Aggregate.SQLite3AggregateFunction func = functions[ThreadLocalRandom.current().nextInt(functions.length)];
        List<SQLite3Expression> args = new ArrayList<>();
        if (func != SQLite3Aggregate.SQLite3AggregateFunction.COUNT_ALL) {
            args.add(columnRef(randomColumn(groupColumns)));
        }
        return new SQLite3Aggregate(args, func);
    }

    /**
     * Same whitelist, but the argument is a scalar expression instead of one column. A bare column
     * aggregate folds to a single value that rarely moves, while an expression keeps every referenced
     * column live; the argument must not itself contain an aggregate, so the scalar-only generator is
     * used rather than the aggregate one (whose argument pool allows aggregates and produces
     * "misuse of aggregate function" seeds).
     */
    private static SQLite3Expression aggregateOverExpression(SQLite3ExpressionGenerator scalarGenerator) {
        SQLite3Aggregate.SQLite3AggregateFunction[] functions = { SQLite3Aggregate.SQLite3AggregateFunction.COUNT,
                SQLite3Aggregate.SQLite3AggregateFunction.MIN, SQLite3Aggregate.SQLite3AggregateFunction.MAX,
                SQLite3Aggregate.SQLite3AggregateFunction.SUM, SQLite3Aggregate.SQLite3AggregateFunction.AVG,
                SQLite3Aggregate.SQLite3AggregateFunction.COUNT_ALL };
        SQLite3Aggregate.SQLite3AggregateFunction func = functions[ThreadLocalRandom.current().nextInt(functions.length)];
        List<SQLite3Expression> args = new ArrayList<>();
        if (func != SQLite3Aggregate.SQLite3AggregateFunction.COUNT_ALL) {
            SQLite3Expression argument = scalarGenerator.generateExpression();
            args.add(argument);
        }
        return new SQLite3Aggregate(args, func);
    }

    /** One-line counter dump; appended to the PST oracle's statistics line. */
    public static String stats() {
        long emitted = EMITTED.sum();
        long clauses = CLAUSES.sum();
        return String.format(java.util.Locale.ROOT, "[draws:%d emitted:%d failed:%d avgClauses:%.2f groupBy:%d having:%d havingDual:%d aggregate:%d orderBy:%d limit:%d join:%d where:%d whereDual:%d setOp:%d distinct:%d]",
                DRAWS.sum(), emitted, FAILED.sum(), emitted == 0 ? 0.0 : (double) clauses / emitted,
                GROUP_BY.sum(), HAVING.sum(), HAVING_DUAL.sum(), AGGREGATE.sum(), ORDER_BY.sum(), LIMIT.sum(), JOIN.sum(), WHERE.sum(),
                WHERE_DUAL.sum(), SET_OP.sum(), DISTINCT.sum());
    }

    public static void reset() {
        DRAWS.reset();
        EMITTED.reset();
        FAILED.reset();
        GROUP_BY.reset();
        HAVING.reset();
        HAVING_DUAL.reset();
        AGGREGATE.reset();
        ORDER_BY.reset();
        LIMIT.reset();
        JOIN.reset();
        WHERE.reset();
        WHERE_DUAL.reset();
        SET_OP.reset();
        DISTINCT.reset();
        CLAUSES.reset();
    }
}
