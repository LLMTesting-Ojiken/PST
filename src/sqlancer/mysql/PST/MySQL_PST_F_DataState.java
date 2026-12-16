package sqlancer.mysql.PST;

import sqlancer.mysql.MySQLGlobalState;

public final class MySQL_PST_F_DataState {

    private final MySQLGlobalState state;
    private boolean prepared;

    public MySQL_PST_F_DataState(MySQLGlobalState state) {
        this.state = state;
    }

    public void prepare() throws Exception {
        if (prepared) {
            return;
        }
        prepared = true;
        MySQL_PST_F_DataEnrich.ensure(state);
    }
}
