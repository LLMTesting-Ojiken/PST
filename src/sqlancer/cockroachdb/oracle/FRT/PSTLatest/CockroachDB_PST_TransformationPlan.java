package sqlancer.cockroachdb.oracle.FRT.PSTLatest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Explicit transformation evidence carried from construction through selection and replay. */
public final class CockroachDB_PST_TransformationPlan {
    public final String ruleId, expectedRelation, sourceKind, guard, fallback;
    public final List<Integer> targetArguments;
    public final List<String> ruleIds, sourceKinds;
    public final String derivedSQL;

    public CockroachDB_PST_TransformationPlan(String ruleId, String expectedRelation, String sourceKind,
            String guard, String fallback, List<Integer> targets, String derivedSQL) {
        this(ruleId, expectedRelation, sourceKind, guard, fallback, targets, derivedSQL,
                Collections.singletonList(ruleId), Collections.singletonList(sourceKind));
    }

    public CockroachDB_PST_TransformationPlan(String ruleId, String expectedRelation, String sourceKind,
            String guard, String fallback, List<Integer> targets, String derivedSQL,
            List<String> rules, List<String> sources) {
        this.ruleId = ruleId;
        this.expectedRelation = expectedRelation;
        this.sourceKind = sourceKind;
        this.guard = guard;
        this.fallback = fallback;
        this.targetArguments = Collections.unmodifiableList(new ArrayList<>(targets));
        this.ruleIds = Collections.unmodifiableList(new ArrayList<>(rules));
        this.sourceKinds = Collections.unmodifiableList(new ArrayList<>(sources));
        this.derivedSQL = derivedSQL;
    }

    public boolean isCombination() { return targetArguments.size() > 1; }
    public String combinationId() { return isCombination() ? ruleId + "@" + targetArguments : ""; }
    public String ruleAt(int index) { return ruleIds.get(Math.min(index, ruleIds.size() - 1)); }
    public String sourceAt(int index) { return sourceKinds.get(Math.min(index, sourceKinds.size() - 1)); }

    @Override
    public String toString() {
        return "rule=" + ruleId + "; args=" + targetArguments + "; source=" + sourceKind
                + "; guard=" + guard + "; fallback=" + fallback + "; expected=" + expectedRelation;
    }
}
