package com.animeshelf.app.hidden;

public final class HiddenSql {
    private HiddenSql() {}

    public static String visibilityClause(String alias, String filter) {
        if ("hidden".equals(filter)) return " AND " + alias + ".hidden=1";
        return HiddenPrefs.showHiddenInApp() ? "" : " AND " + alias + ".hidden=0";
    }

    // A folded index examines the entire scope. Collect pending IDs once,
    // while small ID windows still probe the primary key directly.
    public static String pendingExclusion(String alias) {
        return " AND "+alias+".id NOT IN(SELECT media_id FROM hidden_records WHERE state<>1)";
    }

    public static String notPending(String alias) {
        return " AND NOT EXISTS(SELECT 1 FROM hidden_records hr WHERE hr.media_id="
                + alias + ".id AND hr.state<>1)";
    }
}
