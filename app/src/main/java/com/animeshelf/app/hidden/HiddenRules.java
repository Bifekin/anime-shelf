package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.animeshelf.app.AppDatabase;

import java.util.ArrayList;
import java.util.List;

public final class HiddenRules {
    private HiddenRules() {}

    public record Rule(long id, String name) {}

    public static List<Rule> rules(AppDatabase db) {
        List<Rule> rules = new ArrayList<>();
        try (Cursor rows = db.getReadableDatabase().rawQuery("SELECT id,name FROM hidden_rules ORDER BY id", null)) {
            while (rows.moveToNext()) rules.add(new Rule(rows.getLong(0), rows.getString(1)));
        }
        return rules;
    }

    public static long addTagRule(AppDatabase db, long tagId, String name) {
        android.content.ContentValues values = new android.content.ContentValues();
        values.put("name", name);
        values.put("rule_type", "tag");
        values.put("expr_json", "[" + tagId + "]");
        values.put("created_at", System.currentTimeMillis());
        return db.getWritableDatabase().insertOrThrow("hidden_rules", null, values);
    }

    record Match(List<Long> ids, int videos) {
        int images() { return ids.size() - videos; }
    }

    public static List<Long> matches(AppDatabase db, long rule) {
        return matchingMedia(db, rule).ids();
    }

    static Match matchingMedia(AppDatabase db, long rule) {
        SQLiteDatabase sql = db.getReadableDatabase();
        List<Long> ids = new ArrayList<>();
        String condition;
        String[] args = null;
        try (Cursor r = sql.rawQuery("SELECT rule_type,expr_json FROM hidden_rules WHERE id=?", HiddenStore.args(rule))) {
            if (!r.moveToFirst()) return new Match(ids, 0);
            if ("rating".equals(r.getString(0))) {
                condition = "REPLACE(REPLACE(UPPER(TRIM(t.name)),'-',''),' ','') IN('R16','R18')";
            } else if ("tag".equals(r.getString(0))) {
                try {
                    args = HiddenStore.args(new org.json.JSONArray(r.getString(1)).getLong(0));
                } catch (org.json.JSONException invalid) {
                    return new Match(ids, 0);
                }
                condition = "t.id=?";
            } else {
                return new Match(ids, 0);
            }
        }
        int videos = 0;
        try (Cursor c = sql.rawQuery("SELECT m.id,m.is_video FROM media m WHERE m.deleted=0 AND m.excluded=0 AND m.offline=0"
                + " AND m.hidden=0 AND m.path<>''" + HiddenSql.notPending("m")
                + " AND (m.uri LIKE 'file:%' OR m.uri LIKE 'content://media/%'"
                + (com.animeshelf.app.StorageAccess.allFilesAccess()?" OR m.uri LIKE 'content://com.android.externalstorage.documents/%'":"")+")"
                + " AND EXISTS(SELECT 1 FROM media_tags mt JOIN tags t ON t.id=mt.tag_id"
                + " WHERE mt.media_id=m.id AND mt.confirmed=1 AND " + condition + ") ORDER BY m.id", args)) {
            while (c.moveToNext()) {
                ids.add(c.getLong(0));
                if (c.getInt(1) == 1) videos++;
            }
        }
        return new Match(ids, videos);
    }
}
