package sqlancer.sqlite3.oracle.FRT.PST_F;

import sqlancer.sqlite3.SQLite3GlobalState;

public final class SQLite3_PST_F_DataState {

    private final SQLite3GlobalState state;
    private boolean prepared;

    public SQLite3_PST_F_DataState(SQLite3GlobalState state) {
        this.state = state;
    }

    public void prepare() throws Exception {
        if (prepared) {
            return;
        }
        prepared = true;
        SQLite3_PST_F_DataEnrich.ensure(state);
    }
}
