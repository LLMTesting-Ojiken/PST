package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterConstraint;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterRole;
import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_FPSMRegistry.ParameterSpec;

/**
 * Compositional, property-aware expression-tree complexifier for PST parameters.
 *
 * <p>This is deliberately not a catalogue of complete SQL templates.  Every production owns one
 * local AST operation and accepts another expression tree as its child.  Productions can therefore
 * be combined at arbitrary (bounded) depth.  The original parameter is represented by a leaf and
 * is projected unchanged through every accepted production.</p>
 */
public final class SQLite3_PST_AstComplexifier {
    private static final int MAX_VARIANTS = boundedProperty("pst.sqlite.astVariants", 4, 1, 32);
    private static final int MIN_DEPTH = boundedProperty("pst.sqlite.astMinDepth", 3, 1, 8);
    private static final int MAX_DEPTH = boundedProperty("pst.sqlite.astMaxDepth", 5, MIN_DEPTH, 10);
    private static final int MAX_NODES = boundedProperty("pst.sqlite.astMaxNodes", 64, 4, 256);
    private static final int MAX_QUERY_BLOCKS = boundedProperty("pst.sqlite.astMaxQueryBlocks", 12, 1, 24);
    private static final AtomicLong GENERATION = new AtomicLong();

    private SQLite3_PST_AstComplexifier() {
    }

    public enum Property {
        VALUE, NULLNESS, STORAGE_CLASS, SCALAR_CARDINALITY, DETERMINISTIC, SINGLE_EVALUATION,
        COLLATION, JSON_SUBTYPE
    }

    public enum MutationContract {
        VALUE_PRESERVING, TRUTH_PRESERVING, NULLNESS_PRESERVING, TYPE_PRESERVING,
        FREE_UNCONSUMED, FREE_EVALUATED_SAFE, STRICT_NULL
    }

    public enum Production {
        DERIVED_PROJECT(2, 7), CTE_PROJECT(2, 8), CASE_PARTITION(1, 8), EXISTS_GUARD(2, 10),
        SINGLETON_JOIN(3, 11), DISTINCT_COLLAPSE(2, 10), ORDERED_LIMIT(2, 9),
        SINGLETON_AGGREGATE(2, 9), FILTERED_AGGREGATE(2, 13), NULL_FALLBACK(1, 7),
        VALUES_PROJECT(2, 8), DEAD_UNION_BRANCH(3, 12), SINGLETON_WINDOW(2, 11),
        RECURSIVE_SINGLETON_CTE(3, 14);

        final int queryBlocks;
        final int nodes;

        Production(int blocks, int nodeCost) {
            queryBlocks = blocks;
            nodes = nodeCost;
        }
    }

    public static final class Variant {
        public final String ruleSuffix;
        public final String sourceKind;
        public final String scalarExpression;
        public final String proof;
        public final int depth;
        public final int nodeCount;
        public final int queryBlocks;
        public final String productionSequence;
        public final String structureFingerprint;
        public final EnumSet<Property> preservedProperties;
        public final String contractId;

        private Variant(Node node) {
            this(node, MutationContract.VALUE_PRESERVING, node.fingerprint());
        }

        private Variant(Node node, MutationContract contract, String fingerprint) {
            ruleSuffix = "AST_" + node.sequence().replace('>', '_');
            scalarExpression = node.render();
            depth = node.depth();
            nodeCount = node.nodeCount();
            queryBlocks = node.queryBlocks();
            productionSequence = node.sequence();
            structureFingerprint = fingerprint;
            preservedProperties = node.properties();
            contractId = contractId(preservedProperties);
            sourceKind = (contract == MutationContract.FREE_UNCONSUMED
                    ? "CONSUMPTION_FREE_AST_" : contract == MutationContract.TRUTH_PRESERVING
                    ? "CONDITION_TRUTH_AST_" : contract == MutationContract.NULLNESS_PRESERVING
                    ? "AST_COMPOSED_NULLNESS_" : contract == MutationContract.TYPE_PRESERVING
                    ? "AST_COMPOSED_TYPE_" : contract == MutationContract.FREE_EVALUATED_SAFE
                    ? "AST_COMPOSED_EVALUATED_FREE_" : contract == MutationContract.STRICT_NULL
                    ? "AST_COMPOSED_STRICT_NULL_" : "AST_COMPOSED_") + "D" + node.depth()
                    + "_N" + node.nodeCount() + "_Q"
                    + node.queryBlocks() + "_C_" + contractId + "_SEQ_"
                    + node.sequence().replace('>', '~');
            proof = (contract == MutationContract.FREE_UNCONSUMED
                    ? "PST semantic AST; parameter proven unconsumed; replacement may be non-equivalent; productions="
                    : contract == MutationContract.TRUTH_PRESERVING
                    ? "PST semantic AST; controller normalized while preserving true/false/NULL state; productions="
                    : contract == MutationContract.NULLNESS_PRESERVING
                    ? "PST semantic AST; concrete value may change while NULL/non-NULL state is preserved; productions="
                    : contract == MutationContract.TYPE_PRESERVING
                    ? "PST semantic AST; concrete value may change while SQLite storage class is preserved; productions="
                    : contract == MutationContract.FREE_EVALUATED_SAFE
                    ? "PST semantic AST; value is irrelevant but expression may be evaluated; bounded deterministic and error-free leaf; productions="
                    : contract == MutationContract.STRICT_NULL
                    ? "PST semantic AST; argument remains the constant SQL NULL required by the function scenario; productions="
                    : "compositional AST; original parameter projected unchanged; productions=")
                    + productionSequence + "; depth=" + depth + "; nodes=" + nodeCount
                    + "; queryBlocks=" + queryBlocks + "; preserved=" + preservedProperties;
        }
    }

    /**
     * Generate several structurally different trees.  The ordinal is supplied by the caller so
     * generation remains reproducible within a run while successive calls explore different
     * production orders and dynamically generated witnesses.
     */
    public static List<Variant> generate(String expression, ParameterSpec parameter, int argument) {
        return generateValuePreserving(expression,parameter,argument,false);
    }

    /** Registry-produced P' expressions already carry a scalar-cardinality proof. */
    public static List<Variant> generateProvenScalar(String expression,ParameterSpec parameter,int argument) {
        return generateValuePreserving(expression,parameter,argument,true);
    }

    private static List<Variant> generateValuePreserving(String expression,ParameterSpec parameter,
            int argument,boolean provenScalar) {
        ExpressionContract contract = ExpressionContract.analyze(expression);
        if(provenScalar)contract.properties.add(Property.SCALAR_CARDINALITY);
        if (!applicable(expression, parameter, contract)) {
            return Collections.emptyList();
        }
        long generation = GENERATION.getAndIncrement();
        List<Variant> result = new ArrayList<>();
        Set<String> fingerprints = new LinkedHashSet<>();
        int span = Math.max(1, MAX_DEPTH - MIN_DEPTH + 1);
        for (int variant = 0; variant < MAX_VARIANTS; variant++) {
            int requestedDepth = MIN_DEPTH + Math.floorMod((int) (generation + argument + variant), span);
            GenerationContext context = new GenerationContext(generation, argument, variant,
                    new Budget(requestedDepth, MAX_NODES, MAX_QUERY_BLOCKS));
            Node tree = new Leaf(expression, contract.properties);
            Production previous = null;
            for (int layer = 0; layer < requestedDepth; layer++) {
                List<Production> candidates = applicableProductions(context, tree, previous);
                if (candidates.isEmpty()) {
                    break;
                }
                Production selected = candidates.get(Math.floorMod(
                        mix(context.seed, layer, tree.fingerprint().hashCode()), candidates.size()));
                Node next = new Transform(selected, tree, context.nextAlias(), context.dynamicSalt(layer));
                if (!context.budget.consume(selected)) {
                    break;
                }
                tree = next;
                previous = selected;
            }
            // A multi-layer candidate must actually contain at least two independently composed
            // operations.  Shallower legacy shapes continue to be supplied by SourceRule.
            if (tree.depth() < MIN_DEPTH || tree.nodeCount() > MAX_NODES
                    || tree.queryBlocks() > MAX_QUERY_BLOCKS || !fingerprints.add(tree.fingerprint())) {
                continue;
            }
            result.add(new Variant(tree));
        }
        return result;
    }

    /** Generate bounded, multi-layer, non-value-preserving ASTs for a proven dead argument. */
    public static List<Variant> generateUnconsumed(String original, int argument, String function) {
        return generateSemantic(original, argument, function, MutationContract.FREE_UNCONSUMED);
    }

    /** Preserve SQLite three-valued control semantics without requiring the exact input value. */
    public static List<Variant> generateTruthPreserving(String original,int argument,String function) {
        return generateSemantic(original,argument,function,MutationContract.TRUTH_PRESERVING);
    }

    public static List<Variant> generateNullnessPreserving(String original,int argument,String function) {
        return generateSemantic(original,argument,function,MutationContract.NULLNESS_PRESERVING);
    }

    public static List<Variant> generateTypePreserving(String original,int argument,String function) {
        return generateSemantic(original,argument,function,MutationContract.TYPE_PRESERVING);
    }

    /** Map the rule-owned argument role directly to the AST contract for P' -> P*. */
    public static List<Variant> generateForSemanticContract(String expression,ParameterSpec parameter,
            int argument,String function,SQLite3_PST_FPSMRegistry.MutationRole role) {
        switch(role) {
        case NOT_EVALUATED:
            return generateSemantic(expression,argument,function,MutationContract.FREE_UNCONSUMED);
        case VALUE_FREE_EVALUATED:
            return generateSemantic(expression,argument,function,MutationContract.FREE_EVALUATED_SAFE,parameter);
        case PRESERVE_NULL:
            return generateSemantic(expression,argument,function,MutationContract.STRICT_NULL);
        case PRESERVE_NULLNESS:
            return generateSemantic(expression,argument,function,MutationContract.NULLNESS_PRESERVING);
        case PRESERVE_SELECTION:
            return generateSemantic(expression,argument,function,MutationContract.TRUTH_PRESERVING);
        case PRESERVE_TYPE:
            return generateSemantic(expression,argument,function,MutationContract.TYPE_PRESERVING);
        case PRESERVE_VALUE:
        case PRESERVE_NON_NULL:
        case JOINT_RELATION:
            // A joint relation cannot receive an independent non-value rewrite.  Exact-value
            // decoration of one participant is safe and retains the registered relation.
            return generateProvenScalar(expression,parameter,argument);
        default:
            return Collections.emptyList();
        }
    }

    private static List<Variant> generateSemantic(String original,int argument,String function,
            MutationContract contract) {
        return generateSemantic(original,argument,function,contract,null);
    }

    /** True when the expression is the constant SQL NULL, possibly wrapped in parentheses. */
    private static boolean isLiteralNull(String expression) {
        if (expression == null) {
            return false;
        }
        String text = expression.trim();
        while (text.length() > 1 && text.charAt(0) == '(' && text.charAt(text.length() - 1) == ')'
                && enclosesWholeExpression(text)) {
            text = text.substring(1, text.length() - 1).trim();
        }
        return text.equalsIgnoreCase("null");
    }

    private static boolean enclosesWholeExpression(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && i < text.length() - 1) {
                    return false;
                }
            }
        }
        return depth == 0;
    }

    private static List<Variant> generateSemantic(String original,int argument,String function,
            MutationContract contract,ParameterSpec parameter) {
        // STRICT_NULL replaces the argument with the constant NULL, which only restates the
        // registered template where that position *is* NULL.  Applied to a live expression it
        // turns a non-NULL row value into NULL and the function result with it.
        if (contract == MutationContract.STRICT_NULL && !isLiteralNull(original)) {
            return Collections.emptyList();
        }
        long generation = GENERATION.getAndIncrement();
        List<Variant> result = new ArrayList<>();
        Set<String> fingerprints = new LinkedHashSet<>();
        int span = Math.max(1, MAX_DEPTH - MIN_DEPTH + 1);
        for (int variant = 0; variant < MAX_VARIANTS; variant++) {
            int requestedDepth = MIN_DEPTH + Math.floorMod((int) (generation + argument + variant), span);
            GenerationContext context = new GenerationContext(generation ^ function.hashCode(), argument,
                    variant, new Budget(requestedDepth, MAX_NODES, MAX_QUERY_BLOCKS));
            int leafSalt=context.dynamicSalt(-1);
            String leaf=contract==MutationContract.FREE_UNCONSUMED
                    ?freeLeaf(leafSalt,variant)
                    :contract==MutationContract.FREE_EVALUATED_SAFE
                    ?evaluatedFreeLeaf(leafSalt,variant,parameter)
                    :contract==MutationContract.STRICT_NULL
                    ?"NULL"
                    :contract==MutationContract.TRUTH_PRESERVING
                    ?truthLeaf(original,leafSalt,argument,variant)
                    :contract==MutationContract.NULLNESS_PRESERVING
                    ?nullnessLeaf(original,leafSalt,argument)
                    :typeLeaf(original,leafSalt,argument);
            Node tree = new Leaf(leaf,
                    EnumSet.allOf(Property.class));
            Production previous = null;
            for (int layer = 0; layer < requestedDepth; layer++) {
                List<Production> candidates = applicableProductions(context, tree, previous);
                if (candidates.isEmpty()) break;
                Production selected = candidates.get(Math.floorMod(
                        mix(context.seed, layer, tree.fingerprint().hashCode()), candidates.size()));
                if (!context.budget.consume(selected)) break;
                tree = new Transform(selected, tree, context.nextAlias(), context.dynamicSalt(layer));
                previous = selected;
            }
            if (tree.depth() < MIN_DEPTH || tree.nodeCount() > MAX_NODES
                    || tree.queryBlocks() > MAX_QUERY_BLOCKS) continue;
            String fingerprint = (contract==MutationContract.FREE_UNCONSUMED?"FREE_"
                    :contract==MutationContract.FREE_EVALUATED_SAFE?"EVALUATED_FREE_"
                    :contract==MutationContract.STRICT_NULL?"STRICT_NULL_"
                    :contract==MutationContract.TRUTH_PRESERVING?"TRUTH_"
                    :contract==MutationContract.NULLNESS_PRESERVING?"NULLNESS_":"TYPE_")
                    + variant % 5 + "_" + tree.fingerprint();
            if (fingerprints.add(fingerprint))
                result.add(new Variant(tree, contract, fingerprint));
        }
        return result;
    }

    static void resetForTests() {
        GENERATION.set(0);
    }

    static Variant singleProductionForTests(Production production,String expression,int salt) {
        ExpressionContract contract=ExpressionContract.analyze(expression);
        return new Variant(new Transform(production,new Leaf(expression,contract.properties),"__pst_ast_test",salt));
    }

    private static boolean applicable(String expression, ParameterSpec parameter, ExpressionContract contract) {
        if (expression == null || expression.trim().isEmpty() || parameter == null) {
            return false;
        }
        if (parameter.constraints.contains(ParameterConstraint.LITERAL_ONLY)
                || parameter.constraints.contains(ParameterConstraint.GROUP_CONSTANT)) {
            return false;
        }
        if (!contract.safeForScalarBoundary()) {
            return false;
        }
        ParameterRole role = parameter.role;
        // A scalar query boundary can discard SQLite auxiliary metadata (notably JSON subtype and
        // collation).  Those roles remain owned by their function-specific semantic rules.
        return role != ParameterRole.FORMAT && role != ParameterRole.TIME_VALUE
                && role != ParameterRole.MODIFIER && role != ParameterRole.JSON_DOCUMENT
                && role != ParameterRole.JSON_KEY && role != ParameterRole.JSON_VALUE
                && role != ParameterRole.JSON_PATH;
    }

    private static List<Production> applicableProductions(GenerationContext context, Node child,
            Production previous) {
        List<Production> result = new ArrayList<>();
        for (Production production : Production.values()) {
            if (production == previous) {
                continue; // prevent meaningless SELECT(SELECT(SELECT(...))) runs
            }
            if (!context.budget.canConsume(production)) {
                continue;
            }
            if (!accepts(production, child.properties())) {
                continue;
            }
            // DISTINCT and ORDER/LIMIT deliberately appear only after another production.  This
            // makes them relational composition operators instead of shallow template aliases.
            if ((production == Production.DISTINCT_COLLAPSE || production == Production.ORDERED_LIMIT)
                    && child.depth() == 0) {
                continue;
            }
            result.add(production);
            // The two relational-composition productions sit behind an extra depth gate, so a plain
            // one-entry-per-production pool samples them several times less often than the shallow
            // templates.  Weighting the eligible pool (not the acceptance rules) keeps every
            // precondition intact while giving DISTINCT/ORDER/LIMIT a fair share of the variants.
            if (production == Production.DISTINCT_COLLAPSE) {
                result.add(production);
                result.add(production);
                result.add(production);
            } else if (production == Production.ORDERED_LIMIT) {
                result.add(production);
                result.add(production);
            }
        }
        return result;
    }

    private static boolean accepts(Production production, EnumSet<Property> child) {
        if (!child.contains(Property.VALUE) || !child.contains(Property.NULLNESS)
                || !child.contains(Property.STORAGE_CLASS)
                || !child.contains(Property.SCALAR_CARDINALITY)
                || !child.contains(Property.DETERMINISTIC)) {
            return false;
        }
        // The only duplicating production has a stronger explicit precondition. Other nodes
        // evaluate their child exactly once and can accept a child that was duplicated earlier.
        return production != Production.DISTINCT_COLLAPSE
                || child.contains(Property.SINGLE_EVALUATION);
    }

    private static String contractId(EnumSet<Property> properties) {
        StringBuilder result=new StringBuilder();
        for(Property property:Property.values())if(properties.contains(property)) {
            if(result.length()>0)result.append('-');
            switch(property) {
            case VALUE:result.append("VAL");break;
            case NULLNESS:result.append("NULL");break;
            case STORAGE_CLASS:result.append("TYPE");break;
            case SCALAR_CARDINALITY:result.append("CARD");break;
            case DETERMINISTIC:result.append("DET");break;
            case SINGLE_EVALUATION:result.append("ONCE");break;
            case COLLATION:result.append("COLL");break;
            case JSON_SUBTYPE:result.append("JSONSUB");break;
            default:throw new AssertionError(property);
            }
        }
        return result.toString();
    }

    private interface Node {
        String render();

        int depth();

        int nodeCount();

        int queryBlocks();

        String sequence();

        String fingerprint();

        EnumSet<Property> properties();
    }

    private static final class Leaf implements Node {
        private final String expression;
        private final EnumSet<Property> properties;

        Leaf(String value, EnumSet<Property> guaranteed) {
            expression = value;
            properties = guaranteed.clone();
        }

        @Override
        public String render() {
            return expression;
        }

        @Override
        public int depth() {
            return 0;
        }

        @Override
        public int nodeCount() {
            return 1;
        }

        @Override
        public int queryBlocks() {
            return 0;
        }

        @Override
        public String sequence() {
            return "LEAF";
        }

        @Override
        public String fingerprint() {
            return "L"; // values do not create artificial structural diversity
        }

        @Override
        public EnumSet<Property> properties() {
            return properties.clone();
        }
    }

    private static final class Transform implements Node {
        private final Production production;
        private final Node child;
        private final String alias;
        private final int salt;

        Transform(Production kind, Node input, String generatedAlias, int dynamicSalt) {
            production = kind;
            child = input;
            alias = generatedAlias;
            salt = dynamicSalt;
        }

        @Override
        public String render() {
            String input = child.render();
            String value = alias + ".v";
            String total = totalPredicate(value, salt);
            switch (production) {
            case DERIVED_PROJECT:
                return "(SELECT " + value + " FROM (SELECT " + input + " AS v) AS " + alias
                        + " WHERE " + total + ")";
            case CTE_PROJECT:
                return "(WITH " + alias + "(v) AS (SELECT " + input + ") SELECT v FROM " + alias
                        + " WHERE " + totalPredicate("v", salt + 1) + ")";
            case CASE_PARTITION:
                return "(SELECT CASE WHEN " + partitionPredicate(value, salt) + " THEN " + value
                        + " ELSE " + value + " END FROM (SELECT " + input + " AS v) AS " + alias + ")";
            case EXISTS_GUARD:
                return "(SELECT " + value + " FROM (SELECT " + input + " AS v) AS " + alias
                        + " WHERE EXISTS (SELECT 1 FROM (SELECT " + witness(salt) + " AS w) AS "
                        + alias + "_w WHERE " + totalPredicate(alias + "_w.w", salt + 2) + "))";
            case SINGLETON_JOIN:
                return "(SELECT " + value + " FROM (SELECT " + input + " AS v) AS " + alias
                        + " JOIN (SELECT " + witness(salt) + " AS k) AS " + alias + "_one ON "
                        + totalPredicate(alias + "_one.k", salt + 3) + ")";
            case DISTINCT_COLLAPSE:
                return "(SELECT DISTINCT v FROM (SELECT " + input + " AS v UNION ALL SELECT " + input
                        + ") AS " + alias + ")";
            case ORDERED_LIMIT:
                return "(SELECT " + value + " FROM (SELECT " + input + " AS v) AS " + alias
                        + " ORDER BY CASE WHEN " + partitionPredicate(value, salt) + " THEN "
                        + orderKey(salt) + " ELSE " + orderKey(salt) + " END LIMIT 1 OFFSET 0)";
            case SINGLETON_AGGREGATE:
                return "(SELECT MAX(v) FROM (SELECT " + input + " AS v) AS " + alias + ")";
            case FILTERED_AGGREGATE:
                return "(SELECT MAX(v) FILTER (WHERE live=" + witnessInteger(salt) + ") FROM (SELECT "
                        + input + " AS v," + witnessInteger(salt) + " AS live UNION ALL SELECT NULL,"
                        + witnessInteger(salt + 1) + ") AS " + alias + ")";
            case NULL_FALLBACK:
                return "COALESCE((SELECT " + witness(salt) + " WHERE "
                        + guaranteedFalsePredicate(witness(salt), salt) + ")," + input + ")";
            case VALUES_PROJECT:
                return "(SELECT * FROM (VALUES(" + input + ")))";
            case DEAD_UNION_BRANCH:
                return "(SELECT v FROM (SELECT " + input + " AS v UNION ALL SELECT "
                        + witness(salt) + " AS v WHERE "
                        + guaranteedFalsePredicate(witness(salt + 1), salt) + ") AS " + alias + ")";
            case SINGLETON_WINDOW:
                return "(SELECT first_value(v) OVER (ORDER BY k ROWS BETWEEN UNBOUNDED PRECEDING "
                        + "AND UNBOUNDED FOLLOWING) FROM (SELECT " + input + " AS v,"
                        + orderKey(salt) + " AS k) AS " + alias + ")";
            case RECURSIVE_SINGLETON_CTE:
                return "(WITH RECURSIVE " + alias + "(v,n) AS (SELECT " + input
                        + ",0 UNION ALL SELECT v,n+1 FROM " + alias
                        + " WHERE n<0) SELECT v FROM " + alias + " WHERE n=0)";
            default:
                throw new AssertionError(production);
            }
        }

        @Override
        public int depth() {
            return child.depth() + 1;
        }

        @Override
        public int nodeCount() {
            return child.nodeCount() + production.nodes;
        }

        @Override
        public int queryBlocks() {
            return child.queryBlocks() + production.queryBlocks;
        }

        @Override
        public String sequence() {
            return child.depth() == 0 ? production.name() : child.sequence() + ">" + production.name();
        }

        @Override
        public String fingerprint() {
            return production.name() + "(" + child.fingerprint() + ")";
        }

        @Override
        public EnumSet<Property> properties() {
            EnumSet<Property> result=child.properties().clone();
            // Every current production crosses at least one scalar SELECT/expression boundary.
            // SQLite does not promise that auxiliary collation or JSON subtype metadata survives.
            result.remove(Property.COLLATION);
            result.remove(Property.JSON_SUBTYPE);
            // DISTINCT_COLLAPSE deliberately evaluates its child twice. It is legal only because
            // ExpressionContract admits deterministic, side-effect-free leaves, but it cannot
            // advertise the stronger single-evaluation property to a later composition stage.
            if (production==Production.DISTINCT_COLLAPSE)result.remove(Property.SINGLE_EVALUATION);
            return result;
        }
    }

    /** Conservative executable contract for expressions entering generic AST composition. */
    private static final class ExpressionContract {
        private static final Pattern VOLATILE=Pattern.compile("(?i)\\b(?:RANDOM|RANDOMBLOB|CHANGES|TOTAL_CHANGES|LAST_INSERT_ROWID|SQLITE_OFFSET)\\s*\\(");
        private static final Pattern METADATA=Pattern.compile("(?i)\\bCOLLATE\\b|\\bJSONB?[_A-Z0-9]*\\s*\\(");
        private static final Pattern RELATIONAL=Pattern.compile("(?i)\\b(?:SELECT|WITH|OVER|FILTER)\\b");
        final EnumSet<Property> properties;

        private ExpressionContract(EnumSet<Property> guaranteed) {
            properties=guaranteed;
        }

        static ExpressionContract analyze(String expression) {
            String value=expression==null?"":expression;
            EnumSet<Property> result=EnumSet.of(Property.VALUE,Property.NULLNESS,
                    Property.STORAGE_CLASS,Property.SCALAR_CARDINALITY,Property.SINGLE_EVALUATION);
            if(!VOLATILE.matcher(value).find())result.add(Property.DETERMINISTIC);
            if(!METADATA.matcher(value).find()) {
                result.add(Property.COLLATION);
                result.add(Property.JSON_SUBTYPE);
            }
            if(RELATIONAL.matcher(value).find())result.remove(Property.SCALAR_CARDINALITY);
            return new ExpressionContract(result);
        }

        boolean safeForScalarBoundary() {
            return properties.contains(Property.DETERMINISTIC)
                    && properties.contains(Property.SCALAR_CARDINALITY)
                    && properties.contains(Property.COLLATION)
                    && properties.contains(Property.JSON_SUBTYPE);
        }
    }

    private static final class Budget {
        int remainingDepth;
        int remainingNodes;
        int remainingQueryBlocks;

        Budget(int depth, int nodes, int blocks) {
            remainingDepth = depth;
            remainingNodes = nodes;
            remainingQueryBlocks = blocks;
        }

        boolean canConsume(Production production) {
            return remainingDepth > 0 && remainingNodes >= production.nodes
                    && remainingQueryBlocks >= production.queryBlocks;
        }

        boolean consume(Production production) {
            if (!canConsume(production)) {
                return false;
            }
            remainingDepth--;
            remainingNodes -= production.nodes;
            remainingQueryBlocks -= production.queryBlocks;
            return true;
        }
    }

    private static final class GenerationContext {
        final long seed;
        final int argument;
        final int variant;
        final Budget budget;
        int aliases;

        GenerationContext(long generation, int targetArgument, int variantIndex, Budget generationBudget) {
            seed = generation * 0x9E3779B97F4A7C15L + targetArgument * 131L + variantIndex * 17L;
            argument = targetArgument;
            variant = variantIndex;
            budget = generationBudget;
        }

        String nextAlias() {
            return "__pst_ast_" + argument + "_" + variant + "_" + aliases++;
        }

        int dynamicSalt(int layer) {
            return mix(seed, layer, argument + variant);
        }
    }

    private static String totalPredicate(String value, int salt) {
        switch (Math.floorMod(salt, 6)) {
        case 0:
            return "(" + value + " IS NULL OR " + value + " IS NOT NULL)";
        case 1:
            return "typeof(" + value + ") IN ('null','integer','real','text','blob')";
        case 2:
            return "(CASE WHEN " + value + " IS NULL THEN " + witness(salt)
                    + " ELSE " + witness(salt) + " END)=" + witness(salt);
        default:
            if (Math.floorMod(salt, 6) == 4) {
                return "length(quote(" + value + "))>=1";
            }
            return "(typeof(" + value + ")='null' OR length(CAST(" + value + " AS BLOB))>=0)";
        }
    }

    private static String partitionPredicate(String value, int salt) {
        switch (Math.floorMod(salt, 3)) {
        case 0:
            return value + " IS NULL";
        case 1:
            return "typeof(" + value + ") IN ('integer','real')";
        default:
            return "length(quote(" + value + "))%" + (2 + Math.floorMod(salt, 5)) + "=0";
        }
    }

    /** Dynamic scalar leaves used only under a FREE_UNCONSUMED contract. */
    private static String freeLeaf(int salt, int shape) {
        String a = witness(salt), b = witness(salt + 17);
        String alias = "__pst_free_" + Integer.toUnsignedString(salt, 36);
        switch (Math.floorMod(shape, 5)) {
        case 0:
            return "(CASE WHEN " + partitionPredicate(a, salt) + " THEN " + b + " ELSE " + a + " END)";
        case 1:
            return "(SELECT v FROM (SELECT " + a + " AS v UNION ALL SELECT " + b + ") AS "
                    + alias + " ORDER BY length(quote(v)),typeof(v) LIMIT 1)";
        case 2:
            return "(WITH " + alias + "(v) AS (SELECT " + a + " UNION ALL SELECT " + b
                    + ") SELECT max(v) FROM " + alias + ")";
        case 3:
            return "(SELECT CASE WHEN count(*)>0 THEN " + a + " ELSE " + b
                    + " END FROM (SELECT 1 UNION ALL SELECT 2) AS " + alias + ")";
        default:
            return "(SELECT " + a + " FROM (SELECT " + witness(salt + 31) + " AS k) AS "
                    + alias + " WHERE " + totalPredicate(alias + ".k", salt) + ")";
        }
    }

    /** A value-free but evaluated argument remains subject to the consumer's input domain. */
    private static String evaluatedFreeLeaf(int salt,int shape,ParameterSpec parameter) {
        String a=domainWitness(parameter,salt),b=domainWitness(parameter,salt+17);
        String alias="__pst_eval_free_"+Integer.toUnsignedString(salt,36);
        switch(Math.floorMod(shape,5)) {
        case 0:return "(CASE WHEN "+totalPredicate(a,salt)+" THEN "+b+" ELSE "+a+" END)";
        case 1:return "(SELECT v FROM (SELECT "+a+" AS v UNION ALL SELECT "+b+") AS "
                +alias+" ORDER BY length(quote(v)),typeof(v) LIMIT 1)";
        case 2:return "(WITH "+alias+"(v) AS (SELECT "+a+" UNION ALL SELECT "+b
                +") SELECT min(v) FROM "+alias+")";
        case 3:return "(SELECT CASE WHEN count(*)>0 THEN "+a+" ELSE "+b
                +" END FROM (SELECT 1 UNION ALL SELECT 2) AS "+alias+")";
        default:return "(SELECT "+a+" FROM (SELECT "+witnessInteger(salt+31)+" AS k) AS "
                +alias+" WHERE "+totalPredicate(alias+".k",salt)+")";
        }
    }

    private static String domainWitness(ParameterSpec parameter,int salt) {
        SQLite3_PST_FPSMRegistry.ParameterRole role=parameter==null
                ?SQLite3_PST_FPSMRegistry.ParameterRole.VALUE:parameter.role;
        int positive=1+Math.floorMod(salt,97);
        switch(role) {
        case JSON_DOCUMENT:return "'{\"pst\":"+positive+"}'";
        case JSON_PATH:return "'$.pst_"+Integer.toUnsignedString(salt,36)+"'";
        case JSON_KEY:return "'pst_"+Integer.toUnsignedString(salt,36)+"'";
        case JSON_VALUE:return Math.floorMod(salt,3)==0?Integer.toString(positive)
                :Math.floorMod(salt,3)==1?Double.toString(positive+0.25)
                :"'pst_value_"+Integer.toUnsignedString(salt,36)+"'";
        case FORMAT:return "'%s'";
        case PATTERN:return "'%pst_"+Integer.toUnsignedString(salt,36)+"%'";
        case ESCAPE:return "'!'";
        case TIME_VALUE:return "'2000-01-"+String.format("%02d",1+Math.floorMod(salt,27))+"'";
        case MODIFIER:return "'"+(Math.floorMod(salt,2)==0?"+":"-")+positive+" days'";
        case PROBABILITY:case PERCENTILE:return Double.toString(Math.floorMod(salt,101)/100.0);
        case START:case LENGTH:case OFFSET:case POSITION:case BUCKET_COUNT:case FLAGS:
            return Integer.toString(positive);
        default:return Math.floorMod(salt,3)==0?Integer.toString(witnessInteger(salt))
                :Math.floorMod(salt,3)==1?Double.toString(positive+0.5)
                :"'pst_eval_"+Integer.toUnsignedString(salt,36)+"'";
        }
    }

    private static String truthLeaf(String original,int salt,int argument,int shape) {
        String alias="__pst_truth_"+argument+"_"+Integer.toUnsignedString(salt,36);
        int trueValue=1+Math.floorMod(salt,1_000_003);
        if((shape&1)==1)trueValue=-trueValue;
        // The derived table evaluates the controller once.  The CASE deliberately changes its
        // value representation while retaining SQLite's TRUE/FALSE/NULL partition.
        return "(SELECT CASE WHEN "+alias+".v THEN "+trueValue+" WHEN "+alias
                +".v IS NULL THEN NULL ELSE 0 END FROM (SELECT ("+original+") AS v) AS "+alias+")";
    }

    private static String nullnessLeaf(String original,int salt,int argument) {
        String alias="__pst_nullness_"+argument+"_"+Integer.toUnsignedString(salt,36);
        return "(SELECT CASE WHEN "+alias+".v IS NULL THEN NULL ELSE "+witness(salt)
                +" END FROM (SELECT ("+original+") AS v) AS "+alias+")";
    }

    private static String typeLeaf(String original,int salt,int argument) {
        // The storage-class law constrains the class the argument arrives in, never its value, so
        // the wrapper only re-projects the operand.  Casting added a per-row conversion to every
        // deep tree and halved the fuzzing rate, while a witness constant silently replaced the
        // operand (SIGN(0) became SIGN(875515.5)).
        return "(SELECT ("+original+"))";
    }

    private static String witness(int salt) {
        long magnitude = 2L + Math.floorMod((long) salt * 1103515245L + 12345L, 1_000_003L);
        switch (Math.floorMod(salt, 7)) {
        case 0:
            return Long.toString(magnitude);
        case 1:
            return Long.toString(-magnitude);
        case 2:
            return Double.toString((magnitude % 100_003L + 0.5) / (2 + Math.floorMod(salt, 97)));
        case 3:
            return "'pst_" + Long.toUnsignedString(magnitude, 36) + "_" + Math.floorMod(salt, 257) + "'";
        case 5:
            // Boundaries are the only place where SQLite arithmetic and comparison differ.
            return "-9223372036854775808";
        case 6:
            return Math.floorMod(salt, 2) == 0 ? "9007199254740993" : "-0.0";
        default:
            // BLOB witnesses were retired: dropped into a JSON value position they make SQLite
            // raise "JSON cannot hold BLOB values", which is a generator defect, not an engine bug.
            return "'pst_b_" + Long.toUnsignedString(magnitude, 36) + "'";
        }
    }

    private static int witnessInteger(int salt) {
        return 2 + Math.floorMod(salt, 1_000_003);
    }

    private static String guaranteedFalsePredicate(String value, int salt) {
        switch (Math.floorMod(salt, 3)) {
        case 0:
            return "(" + value + " IS NULL AND " + value + " IS NOT NULL)";
        case 1:
            return "typeof(" + value + ") NOT IN ('null','integer','real','text','blob')";
        default:
            return "CASE WHEN " + value + " IS NULL THEN 0 ELSE 0 END";
        }
    }

    private static int orderKey(int salt) {
        return 1 + Math.floorMod(salt, 31);
    }

    private static int mix(long seed, int left, int right) {
        long value = seed ^ ((long) left << 32) ^ right;
        value ^= value >>> 33;
        value *= 0xff51afd7ed558ccdl;
        value ^= value >>> 33;
        return (int) (value ^ value >>> 32);
    }

    private static int boundedProperty(String name, int defaultValue, int minimum, int maximum) {
        int value = Integer.getInteger(name, defaultValue);
        return Math.max(minimum, Math.min(maximum, value));
    }
}
