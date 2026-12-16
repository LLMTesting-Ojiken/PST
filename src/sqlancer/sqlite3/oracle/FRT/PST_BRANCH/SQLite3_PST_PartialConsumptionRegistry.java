package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/** Function-specific rules that alter only input regions proven invisible to the function result. */
public final class SQLite3_PST_PartialConsumptionRegistry {
    private static final Pattern UNSAFE_SOURCE=Pattern.compile(
            "(?i)\\b(?:RANDOM|RANDOMBLOB|CHANGES|TOTAL_CHANGES|LAST_INSERT_ROWID|SELECT|WITH|OVER|FILTER)\\b");
    private static final Pattern POSITIVE_INTEGER=Pattern.compile("[1-9][0-9]{0,8}");

    public static final class Variant {
        public final int argument;
        public final String expression;
        public final String ruleId;
        public final String sourceKind;
        public final String proof;

        private Variant(String function,String replacement,String suffixKind,int ordinal,String evidence) {
            argument=0;expression=replacement;
            ruleId="R_PARTIAL_SUFFIX_"+function+"_V"+ordinal+"@p0";
            sourceKind="PARTIAL_CONSUMED_"+function+"_TEXT_SUFFIX_"+suffixKind;
            proof=evidence;
        }
    }

    private SQLite3_PST_PartialConsumptionRegistry() {
    }

    public static List<Variant> variants(ParameterFoldResult fold) {
        if(fold==null||fold.funcName==null)return Collections.emptyList();
        String function=fold.funcName.toUpperCase(Locale.ROOT);
        if("UNICODE".equals(function))return unicodeVariants(fold);
        if("INSTR".equals(function))return instrVariants(fold);
        if(fold.paramPlaceholders.size()!=3)return Collections.emptyList();
        if(!"SUBSTR".equals(function)&&!"SUBSTRING".equals(function))return Collections.emptyList();
        String source=value(fold,0),startText=strip(value(fold,1)),lengthText=strip(value(fold,2));
        if(source==null||UNSAFE_SOURCE.matcher(SQLite3_PST_ParameterFolder.maskSQL(source)).find()
                ||!POSITIVE_INTEGER.matcher(startText).matches()
                ||!POSITIVE_INTEGER.matcher(lengthText).matches())return Collections.emptyList();
        long start=Long.parseLong(startText),length=Long.parseLong(lengthText),end=start+length-1;
        if(end<=0||end>1_000_000_000L)return Collections.emptyList();
        int salt=31*source.hashCode()+17*(int)start+(int)length;
        List<String> suffixes=dynamicTextSuffixes(function,salt);
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<suffixes.size();i++) {
            String replacement="(CASE WHEN typeof("+source+")='text' AND length("+source+")>="+end
                    +" THEN ("+source+")||("+suffixes.get(i)+") ELSE ("+source+") END)";
            result.add(new Variant(function,replacement,i==0?"LITERAL":"AST",i,
                    "positive start/length consume text characters only through index "+end
                    +"; guarded suffix begins after that boundary; non-TEXT, NULL and short inputs are unchanged"));
        }
        return result;
    }

    private static List<Variant> unicodeVariants(ParameterFoldResult fold) {
        if(fold.paramPlaceholders.size()!=1)return Collections.emptyList();
        String source=value(fold,0);
        if(source==null||UNSAFE_SOURCE.matcher(SQLite3_PST_ParameterFolder.maskSQL(source)).find())
            return Collections.emptyList();
        int salt=37*source.hashCode()+0x51f15e;
        List<String> suffixes=dynamicTextSuffixes("UNICODE",salt);
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<suffixes.size();i++) {
            String replacement="(CASE WHEN typeof("+source+")='text' AND length("+source+")>=1"
                    +" THEN substr(("+source+"),1,1)||("+suffixes.get(i)+") ELSE ("+source+") END)";
            result.add(new Variant("UNICODE",replacement,i==0?"LITERAL":"AST",i,
                    "UNICODE consumes only the first text character; the first character is preserved and the guarded tail is arbitrary; NULL, empty and non-TEXT inputs are unchanged"));
        }
        return result;
    }

    private static List<Variant> instrVariants(ParameterFoldResult fold) {
        if(fold.paramPlaceholders.size()!=2)return Collections.emptyList();
        String source=value(fold,0),needle=value(fold,1);
        if(source==null||needle==null||UNSAFE_SOURCE.matcher(SQLite3_PST_ParameterFolder.maskSQL(source)).find()
                ||UNSAFE_SOURCE.matcher(SQLite3_PST_ParameterFolder.maskSQL(needle)).find())
            return Collections.emptyList();
        int salt=47*source.hashCode()+needle.hashCode();
        List<String> suffixes=dynamicTextSuffixes("INSTR",salt);
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<suffixes.size();i++) {
            String replacement="(CASE WHEN typeof("+source+")='text' AND instr(("+source+"),("
                    +needle+"))>0 THEN ("+source+")||("+suffixes.get(i)+") ELSE ("+source+") END)";
            result.add(new Variant("INSTR",replacement,i==0?"LITERAL":"AST",i,
                    "when the needle already occurs, appending a guarded suffix cannot change the first occurrence position; other storage classes, NULL and no-match rows remain unchanged"));
        }
        return result;
    }

    private static List<String> dynamicTextSuffixes(String function,int salt) {
        String fallback="'pst_tail_"+Integer.toUnsignedString(salt,36)+"'";
        List<String> suffixes=new ArrayList<>();suffixes.add(fallback);
        List<SQLite3_PST_AstComplexifier.Variant> ast=
                SQLite3_PST_AstComplexifier.generateUnconsumed(fallback,0,function+"_TAIL");
        for(int i=0;i<Math.min(2,ast.size());i++)
            suffixes.add("COALESCE(CAST("+ast.get(i).scalarExpression+" AS TEXT),"+fallback+")");
        return suffixes;
    }

    private static String value(ParameterFoldResult fold,int argument) {
        return fold.paramMap.get(fold.paramPlaceholders.get(argument));
    }

    private static String strip(String expression) {
        String value=expression==null?"":expression.trim();
        while(value.length()>1&&value.charAt(0)=='('
                &&SQLite3_PST_ParameterFolder.findMatchingParen(value,0)==value.length()-1)
            value=value.substring(1,value.length()-1).trim();
        return value;
    }
}
