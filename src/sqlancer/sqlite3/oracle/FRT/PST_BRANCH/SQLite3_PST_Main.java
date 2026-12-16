
package sqlancer.sqlite3.oracle.FRT.PST_BRANCH;

import sqlancer.common.oracle.TestOracle;
import sqlancer.sqlite3.SQLite3GlobalState;

public final class SQLite3_PST_Main implements TestOracle<SQLite3GlobalState> {

    private final SQLite3_PST_Oracle oracle;

    public SQLite3_PST_Main(SQLite3GlobalState state) {
        oracle = new SQLite3_PST_Oracle(state);
    }

    @Override
    public void check() throws Exception {
        oracle.runPSTPipeline(1);
    }
}
