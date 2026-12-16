package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/** Parameter values may differ while the target function's own normalization remains equal. */
public final class SQLite3_PST_NormalizationRegistry {
    private static final Pattern UNSAFE=Pattern.compile(
            "(?i)\\b(?:RANDOM|RANDOMBLOB|CHANGES|TOTAL_CHANGES|LAST_INSERT_ROWID|SELECT|WITH|OVER|FILTER)\\b");

    public static final class Variant {
        public final int argument;
        public final String expression;
        public final String ruleId;
        public final String sourceKind;
        public final String proof;

        private Variant(String function,int target,String relation,String replacement,String shape,
                int ordinal,String evidence) {
            argument=target;expression=replacement;
            ruleId="R_NORMALIZED_"+relation+"_"+function+"_V"+ordinal+"@p"+target;
            sourceKind="NORMALIZED_ARGUMENT_"+function+"_"+relation+"_"+shape;
            proof=evidence;
        }
    }

    private SQLite3_PST_NormalizationRegistry() {
    }

    public static List<Variant> variants(ParameterFoldResult fold) {
        if(fold==null||fold.funcName==null)return Collections.emptyList();
        String function=fold.funcName.toUpperCase(Locale.ROOT);
        if(("LIKE".equals(function)&&fold.paramPlaceholders.size()==2)||"GLOB".equals(function))
            return wildcardVariants(fold,function);
        if(fold.paramPlaceholders.size()!=1)return Collections.emptyList();
        if(!"LENGTH".equals(function)&&!"OCTET_LENGTH".equals(function))return Collections.emptyList();
        String source=fold.paramMap.get(fold.paramPlaceholders.get(0));
        if(source==null||UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(source)).find())
            return Collections.emptyList();
        int salt=41*source.hashCode()+function.hashCode();
        List<String> characterCodes=new ArrayList<>();
        characterCodes.add(Integer.toString(65+Math.floorMod(salt,26)));
        String fallback=Integer.toString(65+Math.floorMod(salt+7,26));
        List<SQLite3_PST_AstComplexifier.Variant> free=
                SQLite3_PST_AstComplexifier.generateUnconsumed(fallback,0,function+"_CHARACTER");
        if(!free.isEmpty())characterCodes.add("COALESCE(65+abs(CAST("
                +free.get(0).scalarExpression+" AS INTEGER))%26,"+fallback+")");
        String measure="LENGTH".equals(function)?"length":"octet_length";
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<characterCodes.size();i++) {
            String n=measure+"("+source+")";
            String generated="printf('%.*c',"+n+","+characterCodes.get(i)+")";
            // printf's precision is a CHARACTER count, so the same expression preserves LENGTH in
            // every database encoding but preserves OCTET_LENGTH only when one character is one
            // byte (UTF-8).  Guard the substitution with the measure it is supposed to keep: when
            // the database encoding is UTF-16 the generated text has more bytes than the source
            // and the variant falls back to the untouched argument instead of changing the
            // observable.  This keeps the rewrite encoding-agnostic without a PRAGMA probe.
            String replacement="(CASE WHEN typeof("+source+")='text' AND "+n+">0"
                    +" AND "+measure+"("+generated+")="+n
                    +" THEN "+generated
                    +" WHEN typeof("+source+")='blob' AND "+n+">0 THEN zeroblob("+n+")"
                    +" ELSE ("+source+") END)";
            result.add(new Variant(function,0,"LENGTH_CLASS",replacement,i==0?"SCALAR":"AST",i,
                    ("LENGTH".equals(function)?"text character count/blob byte count":"text/blob byte count")
                    +" is preserved while content changes; the substitution self-checks the measured"
                    +" length and degrades to the untouched argument when the database encoding makes"
                    +" character count differ from byte count; NULL, empty and numeric inputs remain unchanged"));
        }
        return result;
    }

    private static List<Variant> wildcardVariants(ParameterFoldResult fold,String function) {
        if(fold.paramPlaceholders.size()!=2)return Collections.emptyList();
        String pattern=fold.paramMap.get(fold.paramPlaceholders.get(0));
        if(pattern==null||UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(pattern)).find())
            return Collections.emptyList();
        String repeated="LIKE".equals(function)?"'%%'":"'**'";
        String single="LIKE".equals(function)?"'%'":"'*'";
        String replacement="replace(("+pattern+"),"+repeated+","+single+")";
        return Collections.singletonList(new Variant(function,0,"WILDCARD_COLLAPSE",replacement,
                "DYNAMIC",0,"adjacent all-sequence wildcards denote the same language as one wildcard; collapsing one layer preserves LIKE/GLOB truth and NULL behavior"));
    }
}
