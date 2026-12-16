package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import sqlancer.sqlite3.oracle.FRT.PST_BRANCH.SQLite3_PST_ParameterFolder.ParameterFoldResult;

/** Function-specific relations in which one parameter's safe mutation depends on another. */
public final class SQLite3_PST_CrossArgumentRegistry {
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
            ruleId="R_CROSS_"+relation+"_"+function+"_V"+ordinal+"@p"+target;
            sourceKind="CROSS_ARGUMENT_"+function+"_"+relation+"_"+shape;
            proof=evidence;
        }
    }

    private SQLite3_PST_CrossArgumentRegistry() {
    }

    public static List<Variant> variants(ParameterFoldResult fold) {
        if(fold==null||fold.funcName==null)return Collections.emptyList();
        String function=fold.funcName.toUpperCase(Locale.ROOT);
        if("REPLACE".equals(function))return replaceVariants(fold);
        if("LIKE".equals(function)&&fold.paramPlaceholders.size()==3)return likeEscapeVariants(fold);
        if(fold.paramPlaceholders.size()!=2)return Collections.emptyList();
        if(!"TRIM".equals(function)&&!"LTRIM".equals(function)&&!"RTRIM".equals(function))
            return Collections.emptyList();
        String source=value(fold,0),characters=value(fold,1);
        if(source==null||characters==null||unsafe(source)||unsafe(characters))return Collections.emptyList();
        int salt=43*source.hashCode()+characters.hashCode()+function.hashCode();
        List<String> candidates=new ArrayList<>();
        candidates.add("char("+(65+Math.floorMod(salt,26))+")");
        List<SQLite3_PST_AstComplexifier.Variant> free=SQLite3_PST_AstComplexifier.generateUnconsumed(
                Integer.toString(65+Math.floorMod(salt+11,26)),1,function+"_TRIM_CHARACTER");
        if(!free.isEmpty())candidates.add("char(COALESCE(65+abs(CAST("
                +free.get(0).scalarExpression+" AS INTEGER))%26,65))");
        String trimmed=function+"(("+source+"),("+characters+"))";
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<candidates.size();i++) {
            String z=candidates.get(i);
            String boundary;
            if("LTRIM".equals(function))boundary="instr(substr("+trimmed+",1,1),"+z+")=0";
            else if("RTRIM".equals(function))boundary="instr(substr("+trimmed+",-1,1),"+z+")=0";
            else boundary="instr(substr("+trimmed+",1,1),"+z+")=0 AND instr(substr("
                    +trimmed+",-1,1),"+z+")=0";
            String replacement="(CASE WHEN typeof("+characters+")='text' AND ("+boundary+")"
                    +" THEN ("+characters+")||("+z+") ELSE ("+characters+") END)";
            result.add(new Variant(function,1,"TRIM_SET",replacement,i==0?"SCALAR":"AST",i,
                    "candidate character is added to the trim-set only when it is absent from every relevant boundary of the result already trimmed by the original set; therefore no additional character can be removed"));
        }
        return result;
    }

    private static List<Variant> replaceVariants(ParameterFoldResult fold) {
        if(fold.paramPlaceholders.size()!=3)return Collections.emptyList();
        String source=value(fold,0),needle=value(fold,1),replacement=value(fold,2);
        if(source==null||needle==null||replacement==null||unsafe(source)||unsafe(needle)||unsafe(replacement))
            return Collections.emptyList();
        int salt=53*source.hashCode()+needle.hashCode()+replacement.hashCode();
        String fallback="'pst_replacement_"+Integer.toUnsignedString(salt,36)+"'";
        List<String> alternatives=new ArrayList<>();alternatives.add(fallback);
        List<SQLite3_PST_AstComplexifier.Variant> free=
                SQLite3_PST_AstComplexifier.generateUnconsumed(fallback,2,"REPLACE_UNUSED");
        if(!free.isEmpty())alternatives.add(free.get(0).scalarExpression);
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<alternatives.size();i++) {
            String changed="(CASE WHEN instr(("+source+"),("+needle+"))=0 AND ("+replacement+") IS NOT NULL THEN ("
                    +alternatives.get(i)+") ELSE ("+replacement+") END)";
            result.add(new Variant("REPLACE",2,"NO_MATCH_REPLACEMENT",changed,
                    i==0?"SCALAR":"AST",i,"when the search string is absent, REPLACE observes no value from its replacement argument; otherwise the original argument is retained"));
        }
        return result;
    }

    private static List<Variant> likeEscapeVariants(ParameterFoldResult fold) {
        String pattern=value(fold,0),escape=value(fold,2);
        if(pattern==null||escape==null||unsafe(pattern)||unsafe(escape))return Collections.emptyList();
        int salt=59*pattern.hashCode()+escape.hashCode();
        List<String> escapes=new ArrayList<>();
        escapes.add("char("+(65+Math.floorMod(salt,26))+")");
        List<SQLite3_PST_AstComplexifier.Variant> free=SQLite3_PST_AstComplexifier.generateUnconsumed(
                Integer.toString(65+Math.floorMod(salt+5,26)),2,"LIKE_ESCAPE");
        if(!free.isEmpty())escapes.add("char(COALESCE(65+abs(CAST("
                +free.get(0).scalarExpression+" AS INTEGER))%26,65))");
        List<Variant> result=new ArrayList<>();
        for(int i=0;i<escapes.size();i++) {
            String z=escapes.get(i);
            String changed="(CASE WHEN typeof("+escape+")='text' AND length("+escape+")=1"
                    +" AND instr(("+pattern+"),("+escape+"))=0 AND instr(("+pattern+"),("+z
                    +"))=0 THEN ("+z+") ELSE ("+escape+") END)";
            result.add(new Variant("LIKE",2,"UNUSED_ESCAPE",changed,i==0?"SCALAR":"AST",i,
                    "when neither the original nor candidate one-character escape occurs in the pattern, changing the escape parameter cannot change pattern interpretation"));
        }
        return result;
    }

    private static String value(ParameterFoldResult fold,int argument) {
        return fold.paramMap.get(fold.paramPlaceholders.get(argument));
    }

    private static boolean unsafe(String expression) {
        return UNSAFE.matcher(SQLite3_PST_ParameterFolder.maskSQL(expression)).find();
    }
}
