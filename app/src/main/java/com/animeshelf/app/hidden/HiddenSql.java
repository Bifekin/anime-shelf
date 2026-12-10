package com.animeshelf.app.hidden;

public final class HiddenSql {
    private HiddenSql() {}

    public static String visibilityClause(String alias, String filter) {
        if ("hidden".equals(filter)) return " AND " + alias + ".hidden=1";
        return HiddenPrefs.showHiddenInApp() ? "" : " AND " + alias + ".hidden=0";
    }

    public static String notPending(String alias) {
        return " AND NOT EXISTS(SELECT 1 FROM hidden_records hr WHERE hr.media_id="
                + alias + ".id AND hr.state<>1)";
    }
}
