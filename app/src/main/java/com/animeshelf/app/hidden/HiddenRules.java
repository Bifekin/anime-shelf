package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.animeshelf.app.AppDatabase;

import java.util.ArrayList;
import java.util.List;

public final class HiddenRules {
    private HiddenRules() {}

    public record Rule(long id, String name, String type) {}

    public static List<Rule> rules(AppDatabase db) {
        List<Rule> rules = new ArrayList<>();
        try (Cursor rows = db.getReadableDatabase().rawQuery("SELECT id,name,rule_type FROM hidden_rules ORDER BY id", null)) {
            while (rows.moveToNext()) rules.add(new Rule(rows.getLong(0), rows.getString(1), rows.getString(2)));
        }
        return rules;
    }

    public static long addTagRule(AppDatabase db, long tagId, String name) {
        SQLiteDatabase sql = db.getWritableDatabase();
        String expression = "[" + tagId + "]";
        sql.beginTransactionNonExclusive();
        try {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put("name", name);
            long existing = 0;
            try (Cursor rows = sql.rawQuery("SELECT id FROM hidden_rules WHERE rule_type='tag' AND expr_json=? ORDER BY id LIMIT 1",
                    new String[]{expression})) {
                if (rows.moveToFirst()) existing = rows.getLong(0);
            }
            long id = existing;
            if (existing != 0) {
                sql.update("hidden_rules", values, "id=?", HiddenStore.args(existing));
            } else {
                values.put("rule_type", "tag");
                values.put("expr_json", expression);
                values.put("created_at", System.currentTimeMillis());
                id = sql.insertOrThrow("hidden_rules", null, values);
            }
            sql.setTransactionSuccessful();
            return id;
        } finally {
            sql.endTransaction();
        }
    }

    public static boolean deleteTagRule(AppDatabase db, long ruleId) {
        return db.getWritableDatabase().delete("hidden_rules", "id=? AND rule_type='tag'",
                HiddenStore.args(ruleId)) > 0;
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
                + " AND m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.confirmed=1"
                + " AND mt.tag_id IN(SELECT t.id FROM tags t WHERE " + condition + ")) ORDER BY m.id", args)) {
            while (c.moveToNext()) {
                ids.add(c.getLong(0));
                if (c.getInt(1) == 1) videos++;
            }
        }
        return new Match(ids, videos);
    }
}
