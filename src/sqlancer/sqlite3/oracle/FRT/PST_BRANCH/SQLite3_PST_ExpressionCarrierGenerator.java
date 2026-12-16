package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Declarative carrier diversification shared by every FPSM function rule. A rule contributes
 * required properties through its templates/restriction; this class chooses an expression shape
 * satisfying those properties without dispatching on the function name.
 */
public final class SQLite3_PST_ExpressionCarrierGenerator {
    public enum CarrierContract {
        BOUNDED_INTEGER, SAFE_INCREMENT_INTEGER, SAFE_NEGATABLE_INTEGER, NON_NULL_INTEGER,
        BOUNDED_TEXT, NON_NULL_TEXT, NULLABLE_TEXT, BOUNDED_BLOB, NON_NULL_DYNAMIC,
        CONDITION_TRUE, CONDITION_FALSE, NATIVE_DYNAMIC, CONTROLLED_LITERAL
    }

    public static final class CarrierPair {
        public final String baseline,mutated,trace;
        CarrierPair(String a,String b,String t){baseline=a;mutated=b;trace=t;}
    }

    private static final Pattern INTEGER_CARRIER=Pattern.compile(
            "COALESCE\\(CAST\\(p0\\.c AS INTEGER\\)%([0-9]+),0\\)",Pattern.CASE_INSENSITIVE);
    private static final Pattern TEXT_CARRIER=Pattern.compile(
            "COALESCE\\(SUBSTR\\(COALESCE\\(CAST\\(p0\\.c AS TEXT\\),'fallback'\\),1,32\\),''\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOB_CARRIER=Pattern.compile(
            "COALESCE\\(SUBSTR\\(CAST\\(COALESCE\\(p0\\.c,''\\) AS BLOB\\),1,32\\),ZEROBLOB\\(0\\)\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_INTEGER_CARRIER=Pattern.compile(
            "COALESCE\\(CAST\\(p0\\.c AS INTEGER\\),0\\)",Pattern.CASE_INSENSITIVE);
    private static final Pattern JSON_TEXT_CARRIER=Pattern.compile(
            "COALESCE\\(CAST\\(p0\\.c AS TEXT\\),'null'\\)",Pattern.CASE_INSENSITIVE);
    private static final Pattern DYNAMIC_CARRIER=Pattern.compile(
            "COALESCE\\(p0\\.c,''\\)",Pattern.CASE_INSENSITIVE);
    private static final Pattern RAW_TEXT_CARRIER=Pattern.compile(
            "CAST\\(p0\\.c AS TEXT\\)",Pattern.CASE_INSENSITIVE);
    private static final Pattern TRUE_CONDITION=Pattern.compile(
            "\\(p0\\.c IS NULL OR p0\\.c IS NOT NULL\\)",Pattern.CASE_INSENSITIVE);
    private static final Pattern FALSE_CONDITION=Pattern.compile(
            "\\(p0\\.c IS NULL AND p0\\.c IS NOT NULL\\)",Pattern.CASE_INSENSITIVE);

    private SQLite3_PST_ExpressionCarrierGenerator() {
    }

    public static CarrierPair diversify(SQLite3_PST_FPSMRegistry.SemanticRule rule,String a,String b) {
        Matcher left=INTEGER_CARRIER.matcher(a),right=INTEGER_CARRIER.matcher(b);
        String baseline=a,mutated=b;
        StringBuilder trace=new StringBuilder();
        if(left.find()&&right.find()) {
            int shape=ThreadLocalRandom.current().nextInt(4);
            int modulus=Integer.parseInt(left.group(1));
            CarrierContract contract=infer(rule,a,b);
            String carrier=integerCarrier(contract,modulus,shape);
            baseline=INTEGER_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
            mutated=INTEGER_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
            appendTrace(trace,contract,shape,contract==CarrierContract.BOUNDED_INTEGER?"bounded":"wide");
        }
        Matcher textLeft=TEXT_CARRIER.matcher(a),textRight=TEXT_CARRIER.matcher(b);
        boolean boundedText=textLeft.find()&&textRight.find();
        if(boundedText) {
            int shape=ThreadLocalRandom.current().nextInt(4);
            String carrier=shape("COALESCE(SUBSTR(CAST(p0.c AS TEXT),1,32),'')",shape);
            baseline=TEXT_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
            mutated=TEXT_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
            appendTrace(trace,CarrierContract.BOUNDED_TEXT,shape,"mixed-text");
        }
        Matcher blobLeft=BLOB_CARRIER.matcher(a),blobRight=BLOB_CARRIER.matcher(b);
        if(blobLeft.find()&&blobRight.find()) {
            int shape=ThreadLocalRandom.current().nextInt(4);
            String carrier=shape("COALESCE(SUBSTR(CAST(COALESCE(p0.c,'') AS BLOB),1,32),ZEROBLOB(0))",shape);
            baseline=BLOB_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
            mutated=BLOB_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
            appendTrace(trace,CarrierContract.BOUNDED_BLOB,shape,"mixed-blob");
        }
        Matcher rawIntLeft=RAW_INTEGER_CARRIER.matcher(a),rawIntRight=RAW_INTEGER_CARRIER.matcher(b);
        if(rawIntLeft.find()&&rawIntRight.find()) {
            int shape=ThreadLocalRandom.current().nextInt(4);
            String carrier=shape("COALESCE(CAST(p0.c AS INTEGER),0)",shape);
            baseline=RAW_INTEGER_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
            mutated=RAW_INTEGER_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
            appendTrace(trace,CarrierContract.NON_NULL_INTEGER,shape,"wide");
        }
        Matcher jsonTextLeft=JSON_TEXT_CARRIER.matcher(a),jsonTextRight=JSON_TEXT_CARRIER.matcher(b);
        if(jsonTextLeft.find()&&jsonTextRight.find()) {
            int shape=ThreadLocalRandom.current().nextInt(4);
            String carrier=shape("COALESCE(CAST(p0.c AS TEXT),'null')",shape);
            baseline=JSON_TEXT_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
            mutated=JSON_TEXT_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
            appendTrace(trace,CarrierContract.NON_NULL_TEXT,shape,"json-scalar-text");
        }
        Matcher dynamicLeft=DYNAMIC_CARRIER.matcher(a),dynamicRight=DYNAMIC_CARRIER.matcher(b);
        if(dynamicLeft.find()&&dynamicRight.find()) {
            int shape=ThreadLocalRandom.current().nextInt(4);
            String carrier=shape("COALESCE(p0.c,'')",shape);
            baseline=DYNAMIC_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
            mutated=DYNAMIC_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
            appendTrace(trace,CarrierContract.NON_NULL_DYNAMIC,shape,"mixed-storage-class");
        }
        if(!boundedText) {
            Matcher rawTextLeft=RAW_TEXT_CARRIER.matcher(a),rawTextRight=RAW_TEXT_CARRIER.matcher(b);
            if(rawTextLeft.find()&&rawTextRight.find()) {
                int shape=ThreadLocalRandom.current().nextInt(4);
                String carrier=shape("CAST(p0.c AS TEXT)",shape);
                baseline=RAW_TEXT_CARRIER.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier));
                mutated=RAW_TEXT_CARRIER.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier));
                appendTrace(trace,CarrierContract.NULLABLE_TEXT,shape,"wide-text");
            }
        }
        String[] truePair=replaceConditionPair(a,b,baseline,mutated,TRUE_CONDITION,
                CarrierContract.CONDITION_TRUE,trace);
        baseline=truePair[0];mutated=truePair[1];
        String[] falsePair=replaceConditionPair(a,b,baseline,mutated,FALSE_CONDITION,
                CarrierContract.CONDITION_FALSE,trace);
        baseline=falsePair[0];mutated=falsePair[1];
        if(trace.length()==0) {
            String upper=(a+' '+b).toUpperCase(java.util.Locale.ROOT);
            CarrierContract nativeContract=upper.contains("P0.C")||upper.contains("Q.K")
                    ?CarrierContract.NATIVE_DYNAMIC:CarrierContract.CONTROLLED_LITERAL;
            appendTrace(trace,nativeContract,-1,nativeContract==CarrierContract.NATIVE_DYNAMIC
                    ?"rule-defined":"proof-required");
        }
        return new CarrierPair(baseline,mutated,trace.toString());
    }

    private static String[] replaceConditionPair(String originalA,String originalB,String baseline,String mutated,
            Pattern pattern,CarrierContract contract,StringBuilder trace) {
        if(!pattern.matcher(originalA).find()||!pattern.matcher(originalB).find())
            return new String[]{baseline,mutated};
        int shape=ThreadLocalRandom.current().nextInt(4);
        String literal=contract==CarrierContract.CONDITION_TRUE?"1":"0";
        String carrier=shape("CAST("+literal+" AS INTEGER)",shape);
        appendTrace(trace,contract,shape,"boolean");
        return new String[]{pattern.matcher(baseline).replaceAll(Matcher.quoteReplacement(carrier)),
                pattern.matcher(mutated).replaceAll(Matcher.quoteReplacement(carrier))};
    }

    private static void appendTrace(StringBuilder trace,CarrierContract contract,int shape,String domain) {
        if(trace.length()>0)trace.append(';');
        trace.append("carrier=").append(contract);
        if(shape>=0)trace.append("/shape=").append(shape);
        trace.append("/domain=").append(domain);
    }

    private static CarrierContract infer(SQLite3_PST_FPSMRegistry.SemanticRule rule,String a,String b) {
        String templates=(a+" "+b).toUpperCase(java.util.Locale.ROOT);
        String requirements=(rule.proof+" "+rule.restriction).toUpperCase(java.util.Locale.ROOT);
        String token="COALESCE(CAST(P0.C AS INTEGER)%";
        if(templates.contains(token)&&Pattern.compile("\\)\\s*\\+\\s*1(?:\\D|$)")
                .matcher(templates).find()&&!requirements.contains("SMALL")&&!requirements.contains("有界整数"))
            return CarrierContract.SAFE_INCREMENT_INTEGER;
        if((templates.contains("ABS(")||templates.contains("-(COALESCE(CAST(P0.C AS INTEGER)"))
                &&!requirements.contains("SMALL")&&!requirements.contains("有界整数"))
            return CarrierContract.SAFE_NEGATABLE_INTEGER;
        if(requirements.contains("有界")||requirements.contains("SMALL")
                ||templates.contains("%32")||templates.contains("ZEROBLOB(")
                ||templates.contains("+0.")||templates.contains("*Q.K"))
            return CarrierContract.BOUNDED_INTEGER;
        return CarrierContract.NON_NULL_INTEGER;
    }

    private static String integerCarrier(CarrierContract contract,int modulus,int shape) {
        String cast="CAST(p0.c AS INTEGER)";
        String value;
        switch(contract) {
        case SAFE_INCREMENT_INTEGER:
            value="SELECT CASE WHEN __pst_carrier_raw.v IS NULL THEN 0 WHEN __pst_carrier_raw.v"
                    +"=9223372036854775807 THEN 9223372036854775806 ELSE __pst_carrier_raw.v END "
                    +"FROM (SELECT "+cast+" AS v) AS __pst_carrier_raw";
            value="("+value+")";
            break;
        case SAFE_NEGATABLE_INTEGER:
            value="SELECT CASE WHEN __pst_carrier_raw.v IS NULL THEN 0 WHEN __pst_carrier_raw.v"
                    +"=-9223372036854775808 THEN -9223372036854775807 ELSE __pst_carrier_raw.v END "
                    +"FROM (SELECT "+cast+" AS v) AS __pst_carrier_raw";
            value="("+value+")";
            break;
        case NON_NULL_INTEGER:
            value="COALESCE("+cast+",0)";
            break;
        default:
            value="COALESCE("+cast+"%"+modulus+",0)";
            break;
        }
        return shape(value,shape);
    }

    private static String shape(String value,int shape) {
        switch(shape) {
        case 1:return "(SELECT ("+value+") FROM (SELECT 1) AS __pst_carrier_project)";
        case 2:return "(SELECT ("+value+") FROM (SELECT 1) AS __pst_carrier_one)";
        case 3:return "(WITH __pst_carrier(v) AS (SELECT ("+value+")) SELECT v FROM __pst_carrier)";
        default:return "("+value+")";
        }
    }
}
