package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import sqlancer.Randomly;
import sqlancer.cockroachdb.CockroachDBProvider.CockroachDBGlobalState;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBColumn;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBDataType;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTables;
import sqlancer.cockroachdb.CockroachDBSchema.CockroachDBTable;
import sqlancer.cockroachdb.ast.CockroachDBColumnReference;
import sqlancer.cockroachdb.ast.CockroachDBExpression;
import sqlancer.cockroachdb.ast.CockroachDBJoin;
import sqlancer.cockroachdb.ast.CockroachDBConstant;
import sqlancer.cockroachdb.ast.CockroachDBSelect;
import sqlancer.cockroachdb.ast.CockroachDBTableReference;
import sqlancer.cockroachdb.gen.CockroachDBExpressionGenerator;
import sqlancer.cockroachdb.oracle.tlp.CockroachDBTLPBase;

/**
 * Builds PST baseline SELECTs. The generator deliberately does not claim that
 * ORDER BY makes a query deterministic: ties, volatile expressions and window
 * functions still require checks in the oracle.
 */
public final class CockroachDB_PST_SelectGenerator {

    private CockroachDB_PST_SelectGenerator() {
    }

    public static CockroachDBSelect generateComplexSelect(CockroachDBGlobalState state) {
        List<CockroachDBTable> populated = new ArrayList<>();
        for (CockroachDBTable table : state.getSchema().getDatabaseTables()) {
            try {
                if (table.getNrRows(state) > 0) populated.add(table);
            } catch (RuntimeException ignored) {
                // Keep generation available when a view or table cannot be counted.
            }
        }
        CockroachDBTables sampled = populated.isEmpty()
                ? state.getSchema().getRandomTableNonEmptyTables()
                : new CockroachDBTables(Randomly.nonEmptySubset(populated));
        List<CockroachDBTable> selected = new ArrayList<>(sampled.getTables());
        Collections.shuffle(selected);
        int normalMax = Math.max(1, Integer.getInteger("pst.cockroachdb.maxTables", 2));
        int complexMax = Math.max(normalMax, Integer.getInteger("pst.cockroachdb.complexMaxTables", 3));
        int complexPercent = Math.max(0, Math.min(100,
                Integer.getInteger("pst.cockroachdb.complexTablePercent", 10)));
        int multiTablePercent = Math.max(0, Math.min(100,
                Integer.getInteger("pst.cockroachdb.multiTablePercent", 30)));
        int configuredLimit = Randomly.getNotCachedInteger(0, 100) < complexPercent ? complexMax : normalMax;
        int limit = Randomly.getNotCachedInteger(0, 100) < multiTablePercent ? configuredLimit : 1;
        if (selected.size() > limit) selected = new ArrayList<>(selected.subList(0, limit));
        CockroachDBTables tables = new CockroachDBTables(selected);
        int orderPercent = Math.max(0, Math.min(100,
                Integer.getInteger("pst.cockroachdb.orderByPercent", 10)));
        boolean includeOrdering = Randomly.getNotCachedInteger(0, 100) < orderPercent;
        List<CockroachDBColumn> columns = tables.getColumns();
        CockroachDBSelect select = new CockroachDBSelect();

        List<CockroachDBExpression> from = tables.getTables().stream()
                .map(CockroachDBTableReference::new)
                .collect(Collectors.toCollection(ArrayList::new));
        // getJoins consumes elements from the supplied list. Pass a mutable copy
        // and use its remainder as the FROM list to avoid duplicate table aliases.
        if (from.size() > 1 && Randomly.getBoolean()) {
            List<CockroachDBExpression> remaining = new ArrayList<>(from);
            try {
                List<CockroachDBExpression> joins = CockroachDBTLPBase.getJoins(remaining, state);
                // Random schemas reuse c0/c1 names across incompatible types.
                // NATURAL JOIN implicitly compares all such names and can also
                // merge distinct input fields. Use explicit joins for PST.
                for (CockroachDBExpression expression : joins) {
                    if (expression instanceof CockroachDBJoin) {
                        CockroachDBJoin join = (CockroachDBJoin) expression;
                        if (join.getJoinType() == CockroachDBJoin.JoinType.NATURAL) {
                            join.setJoinType(CockroachDBJoin.JoinType.INNER);
                            join.setOnClause(CockroachDBConstant.createBooleanConstant(true));
                        }
                    }
                }
                select.setJoinList(joins);
                from = remaining;
            } catch (Exception | AssertionError ignored) {
                // Keep the original FROM list if join generation fails.
            }
        }
        select.setFromList(from);

        // Keep enough direct inputs for mixed reuse, without projecting every
        // column from a wide schema. Prefer a second primitive type when possible.
        int inputMax = Math.max(2, Integer.getInteger("pst.cockroachdb.maxInputColumns", 4));
        List<CockroachDBColumn> inputColumns = new ArrayList<>(Randomly.nonEmptySubset(columns));
        Collections.shuffle(inputColumns);
        if (inputColumns.size() > inputMax) {
            inputColumns = new ArrayList<>(inputColumns.subList(0, inputMax));
        }
        CockroachDBColumn first = inputColumns.get(0);
        CockroachDBColumn differentType = null;
        for (CockroachDBColumn column : columns) {
            if (column.getType().getPrimitiveDataType() != first.getType().getPrimitiveDataType()) {
                differentType = column;
                break;
            }
        }
        if (differentType != null && !inputColumns.contains(differentType)) {
            if (inputColumns.size() == inputMax) inputColumns.set(inputColumns.size() - 1, differentType);
            else inputColumns.add(differentType);
        }
        for (CockroachDBColumn column : columns) {
            if (inputColumns.size() >= Math.min(2, columns.size())) break;
            if (!inputColumns.contains(column)) inputColumns.add(column);
        }
        List<CockroachDBExpression> refs = inputColumns.stream()
                .map(CockroachDBColumnReference::new)
                .collect(Collectors.toCollection(ArrayList::new));
        // Injector's window ORDER BY covers these direct projections. Extra
        // expressions must use the same inputs, so ordering ties cannot conceal
        // different input values in another projected expression.
        CockroachDBExpressionGenerator gen = new CockroachDBExpressionGenerator(state).setColumns(inputColumns);

        boolean grouped = Randomly.getBoolean() && !refs.isEmpty();
        if (grouped) {
            // Every projected expression is a grouping key. Do not inject
            // arbitrary scalar expressions or HAVING here: they can reference
            // ungrouped columns and cause avoidable SQL errors.
            List<CockroachDBExpression> keys = new ArrayList<>(refs);
            Collections.shuffle(keys);
            int minimum = Math.min(keys.size(), Math.max(1,
                    Integer.getInteger("pst.cockroachdb.groupMinColumns", 2)));
            int count = (int) Randomly.getNotCachedInteger(minimum, keys.size() + 1);
            keys = new ArrayList<>(keys.subList(0, count));
            select.setGroupByExpressions(keys);
            select.setFetchColumns(new ArrayList<>(keys));
            if (includeOrdering) select.setOrderByClauses(new ArrayList<>(keys));
        } else {
            List<CockroachDBExpression> projections = new ArrayList<>(refs);
            int extra = (int) Randomly.getNotCachedInteger(1, 4);
            for (int i = 0; i < extra; i++) {
                try {
                    projections.add(gen.generateExpression(
                            sqlancer.cockroachdb.CockroachDBSchema.CockroachDBCompositeDataType.getRandom()));
                } catch (Exception | AssertionError ignored) {
                    // Expression generation is best-effort.
                }
            }
            select.setFetchColumns(projections);
            int wherePercent = Math.max(0, Math.min(100,
                    Integer.getInteger("pst.cockroachdb.wherePercent", 25)));
            if (Randomly.getNotCachedInteger(0, 100) < wherePercent) {
                try {
                    select.setWhereClause(gen.generateExpression(CockroachDBDataType.BOOL.get()));
                } catch (Exception | AssertionError ignored) {
                }
            }
            // Sample sorting paths; multiset comparison does not require sorting.
            List<CockroachDBExpression> ordering = new ArrayList<>();
            for (CockroachDBColumn col : columns) {
                ordering.add(new CockroachDBColumnReference(col));
            }
            if (includeOrdering && !ordering.isEmpty()) {
                select.setOrderByClauses(ordering);
            }
        }
        // No LIMIT/OFFSET: a non-unique order would select arbitrary rows.
        return select;
    }
}
