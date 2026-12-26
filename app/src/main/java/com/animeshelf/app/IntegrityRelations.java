package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.Integrity.*;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/** Read the original links, not the filtered rows displayed by a browser or a folded grid. */
final class IntegrityRelations {
    private IntegrityRelations() {}

    // The primary keys (media_id,tag_id) and (media_id) already enforce unique tag and stack links.
    // An incomplete stack reconciliation is a normal transient state. Sort order may contain gaps.
    static final String CHECKS = "CASE"
            + " WHEN m.tag_count<0 OR m.tag_count<>(SELECT CASE WHEN COUNT(*)=COUNT(t.id) THEN COUNT(*) ELSE -1 END"
            + " FROM media_tags mt LEFT JOIN tags t ON t.id=mt.tag_id WHERE mt.media_id=m.id)"
            + " THEN '标签数量或关联异常'"
            + " WHEN m.rating NOT BETWEEN 0 AND 5 OR m.favorite NOT IN (0,1) THEN '评分或收藏值异常'"
            + " WHEN COALESCE(j.revision,0)<0 OR COALESCE(j.status,'') NOT IN ('','SAVED','PENDING','WAITING_FILE','FAILED','CONFLICT')"
            + " THEN '元数据任务状态异常'"
            + " WHEN m.stack_id<>COALESCE((SELECT i.stack_id FROM media_stack_items i WHERE i.media_id=m.id),0)"
            + " AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)"
            + " THEN '堆叠成员与图库记录不一致'"
            + " WHEN m.stack_id>0 AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)"
            + " AND NOT EXISTS(SELECT 1 FROM media_stacks s JOIN media_stack_items i ON i.media_id=s.cover_media_id"
            + " AND i.stack_id=s.id JOIN media cover ON cover.id=i.media_id WHERE s.id=m.stack_id)"
            + " THEN '堆叠主图或成员引用异常'"
            + " ELSE '' END";

    static void inspect(AppDatabase db, Control control, Scope scope, BiConsumer<Long, String> issue) {
        control.check();
        SQLiteDatabase sql = db.getReadableDatabase();
        if (scope.kind() == Kind.ALBUM) {
            var album = AlbumRules.definition(db, Long.parseLong(scope.key()));
            if (album == null) issue.accept(0L, "相册引用已失效");
            else {
                if (album.smart && !AlbumRules.compile(db, album.id, null).valid)
                    issue.accept(0L, "智能相册条件或引用已失效");
                checkAlbum(sql, control, album.id, issue);
            }
            return;
        }
        if (scope.kind() != Kind.ALL) return;

        // Unattached links have no visible media ID. Report only a category, never the
        // names, paths or counts of other members. A hidden or offline row still exists.
        checkAlbum(sql, control, 0, issue);
        missing(sql, control, issue, "堆叠存在失效引用",
                "media_stack_items i LEFT JOIN media m ON m.id=i.media_id"
                        + " LEFT JOIN media_stacks s ON s.id=i.stack_id WHERE m.id IS NULL OR s.id IS NULL");
        missing(sql, control, issue, "堆叠主图关联已失效",
                "media_stacks s LEFT JOIN media_stack_items i ON i.media_id=s.cover_media_id AND i.stack_id=s.id"
                        + " WHERE i.media_id IS NULL AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=s.id)");
        missing(sql, control, issue, "标签存在失效媒体引用",
                "(SELECT DISTINCT media_id FROM media_tags) t LEFT JOIN media m ON m.id=t.media_id WHERE m.id IS NULL");
        missing(sql, control, issue, "元数据任务存在失效媒体引用",
                "sidecar_jobs j LEFT JOIN media m ON m.id=j.media_id WHERE m.id IS NULL");
        missing(sql, control, issue, "写入回执存在失效引用",
                "sidecar_receipts r LEFT JOIN media m ON m.id=r.media_id LEFT JOIN sidecar_jobs j ON j.media_id=r.media_id"
                        + " WHERE m.id IS NULL OR r.revision<0 OR r.revision>COALESCE(j.revision,0)");
        missing(sql, control, issue, "元数据任务存在待复核记录",
                "metadata_save_runs b CROSS JOIN metadata_save_items i LEFT JOIN media m ON m.id=i.media_id"
                        + " WHERE i.run_id=b.id AND b.status IN ('READY','RUNNING','PAUSED')"
                        + " AND i.status='PENDING' AND m.id IS NULL");
        // Validate definitions once, without materializing any album's matching media.
        Map<Long, Models.Album> definitions = new HashMap<>();
        for (var album : AlbumRules.definitions(db)) definitions.put(album.id, album);
        for (var album : definitions.values()) {
            control.check();
            if (album.smart && !AlbumRules.compile(db, album.id, definitions).valid) {
                issue.accept(0L, "智能相册条件或引用已失效");
                break;
            }
        }
    }

    private static void checkAlbum(SQLiteDatabase sql, Control control, long id, BiConsumer<Long, String> issue) {
        missing(sql, control, issue, "相册存在失效成员引用",
                "album_items i LEFT JOIN media m ON m.id=i.media_id LEFT JOIN albums a ON a.id=i.album_id"
                        + " WHERE (m.id IS NULL OR a.id IS NULL)" + (id > 0 ? " AND i.album_id=" + id : ""));
        missing(sql, control, issue, "相册固定封面已失效",
                "albums a LEFT JOIN media m ON m.id=a.cover_media_id WHERE a.cover_media_id>0 AND m.id IS NULL"
                        + (id > 0 ? " AND a.id=" + id : ""));
    }

    private static void missing(SQLiteDatabase sql, Control control, BiConsumer<Long, String> issue,
                                String reason, String from) {
        control.check();
        try (var c = sql.rawQuery("SELECT 1 FROM " + from + " LIMIT 1", null, control.signal())) {
            if (c.moveToFirst()) issue.accept(0L, reason);
        }
    }
}
