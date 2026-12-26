package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.Integrity.*;
import java.util.*;
import java.util.function.Consumer;

/** Read the original links, not the filtered rows displayed by a browser or a folded grid. */
final class IntegrityRelations {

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

    /** A relation with no safe media row to display. Never retain names, paths or album rules. */
    enum Type {
        ALBUM("相册引用已失效"),
        SMART("智能相册条件或引用已失效"),
        MEMBER("相册存在失效成员引用", "i.album_id", "i.media_id",
                "album_items i LEFT JOIN media m ON m.id=i.media_id LEFT JOIN albums a ON a.id=i.album_id",
                "m.id IS NULL OR a.id IS NULL"),
        COVER("相册固定封面已失效", "a.id", "a.cover_media_id",
                "albums a LEFT JOIN media m ON m.id=a.cover_media_id", "a.cover_media_id>0 AND m.id IS NULL"),
        STACK_MEMBER("堆叠存在失效引用", "i.stack_id", "i.media_id",
                "media_stack_items i LEFT JOIN media m ON m.id=i.media_id"
                        + " LEFT JOIN media_stacks s ON s.id=i.stack_id", "m.id IS NULL OR s.id IS NULL"),
        STACK_COVER("堆叠主图关联已失效", "s.id", "s.cover_media_id",
                "media_stacks s LEFT JOIN media_stack_items i ON i.media_id=s.cover_media_id AND i.stack_id=s.id",
                "i.media_id IS NULL AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=s.id)"),
        TAG("标签存在失效媒体引用", "t.media_id", "t.tag_id",
                "media_tags t LEFT JOIN media m ON m.id=t.media_id", "m.id IS NULL"),
        JOB("元数据任务存在失效媒体引用", "j.media_id", "j.revision",
                "sidecar_jobs j LEFT JOIN media m ON m.id=j.media_id", "m.id IS NULL"),
        RECEIPT("写入回执存在失效引用", "r.media_id", "r.revision",
                "sidecar_receipts r LEFT JOIN media m ON m.id=r.media_id LEFT JOIN sidecar_jobs j ON j.media_id=r.media_id",
                "m.id IS NULL OR r.revision<0 OR r.revision>COALESCE(j.revision,0)"),
        TASK("元数据任务存在待复核记录", "i.run_id", "i.media_id",
                "metadata_save_items i JOIN metadata_save_runs b ON b.id=i.run_id LEFT JOIN media m ON m.id=i.media_id",
                "b.status IN ('READY','RUNNING','PAUSED') AND i.status='PENDING' AND m.id IS NULL");

        final String reason, owner, linked, from, condition;
        Type(String reason) { this(reason,null,null,null,null); }
        Type(String reason, String owner, String linked, String from, String condition) {
            this.reason=reason;
            this.owner=owner;
            this.linked=linked;
            this.from=from;
            this.condition=condition;
        }
    }

    record Target(Type type, long id, long linkedId, long created, String ruleStamp) {
        Target(Type type, long id, long linkedId) { this(type, id, linkedId, -1, ""); }
        static Target smart(Models.Album album) {
            return new Target(Type.SMART, album.id, 0, album.createdAt,
                    IntegrityDirectory.digest(album.parentId + "\n" + album.ruleJson));
        }
        String reason() { return type.reason; }
    }

    static final int MAX_TARGETS = 8192;
    private final AppDatabase db;
    private final SQLiteDatabase sql;
    private final Control control;
    private final Consumer<Target> found;
    private int count;

    IntegrityRelations(AppDatabase db, Control control, Consumer<Target> found) {
        this.db=db;
        this.sql=db.getReadableDatabase();
        this.control=control;
        this.found=found;
    }

    void inspect(Scope scope, Set<Target> previous) {
        control.check();
        if ((previous!=null && previous.isEmpty()) || scope.kind()!=Kind.ALL && scope.kind()!=Kind.ALBUM) return;
        long album=scope.kind()==Kind.ALBUM ? Long.parseLong(scope.key()) : 0;
        if (scope.kind()==Kind.ALBUM && album<=0) throw new IllegalArgumentException("相册范围已变化");
        if (previous!=null) {
            retry(previous,album);
            return;
        }
        if (album!=0) {
            if (AlbumRules.definition(db,album)==null) {
                emit(new Target(Type.ALBUM,album,0));
                return;
            }
            smart(album);
            first(Type.MEMBER,album);
            first(Type.COVER,album);
            return;
        }
        for (Type type : Type.values()) if (type.from!=null) first(type,0);
        // Resolve definitions without materializing their matching media or retaining all JSON.
        Map<Long, Models.Album> definitions=new HashMap<>();
        try (var rows=sql.rawQuery("SELECT a.*,0 AS cnt,0 AS child_cnt FROM albums a WHERE is_smart=1",
                null,control.signal())) {
            while (rows.moveToNext()) {
                control.check();
                var definition=db.readAlbum(rows);
                if (definitions.size()>=IntegrityLibrary.BATCH) definitions.clear();
                definitions.put(definition.id,definition);
                if (!AlbumRules.compile(db,definition.id,definitions).valid)
                    emit(Target.smart(definition));
            }
        }
    }

    private void smart(long id) {
        control.check();
        var definition=AlbumRules.definition(db,id);
        if (definition!=null && definition.smart && !AlbumRules.compile(db,id,null).valid)
            emit(Target.smart(definition));
    }

    private void emit(Target target) {
        if (++count>MAX_TARGETS) throw new IntegrityFindings.Limit();
        found.accept(target);
    }

    private void first(Type type,long album) {
        // Probe each distinct media only once in dense tag libraries. Join back to individual
        // tag links only for missing media so the retry has a complete composite identity.
        String from=type==Type.TAG
                ? "(SELECT DISTINCT media_id FROM media_tags) d LEFT JOIN media m ON m.id=d.media_id"
                        + " CROSS JOIN media_tags t ON t.media_id=d.media_id"
                : type.from;
        String query="SELECT " + type.owner + "," + type.linked + stampColumn(type) + " FROM " + from + " WHERE (" + type.condition + ")"
                + (album==0 ? "" : " AND " + type.owner + "=?") + " LIMIT " + (MAX_TARGETS-count+1);
        read(type,query,album==0 ? null : new String[]{Long.toString(album)});
    }

    private void retry(Set<Target> previous,long album) {
        if (previous.size()>MAX_TARGETS) throw new IntegrityFindings.Limit();
        Map<Type,List<Target>> groups=new EnumMap<>(Type.class);
        for (Target target : previous) {
            control.check();
            Type type=target.type;
            if (album!=0 && (album!=target.id || type!=Type.MEMBER && type!=Type.COVER
                    && type!=Type.SMART && type!=Type.ALBUM)) continue;
            if (type==Type.ALBUM) {
                if (album!=0 && AlbumRules.definition(db,album)==null) emit(target);
            } else if (type==Type.SMART) smart(target.id);
            else groups.computeIfAbsent(type, ignored->new ArrayList<>()).add(target);
        }
        groups.forEach((type,rows)->{
            for (int start=0;start<rows.size();start+=IntegrityLibrary.BATCH) {
                int n=Math.min(IntegrityLibrary.BATCH,rows.size()-start);
                String[] args=new String[2*n];
                for (int i=0;i<n;i++) {
                    Target target=rows.get(start+i);
                    args[2*i]=Long.toString(target.id);
                    args[2*i+1]=Long.toString(target.linkedId);
                }
                // Always start from the frozen keys. Never select the whole relation and
                // filter afterwards, not even when another issue has the same reason.
                String query="WITH wanted(owner,linked) AS (VALUES "
                        + String.join(",", Collections.nCopies(n,"(?,?)")) + ") SELECT w.owner,w.linked" + stampColumn(type)
                        + " FROM wanted w CROSS JOIN " + type.from + " WHERE " + type.owner + "=w.owner AND "
                        + type.linked + "=w.linked AND (" + type.condition + ")";
                read(type,query,args);
            }
        });
    }

    // A restored or replaced object must never inherit the old object's navigation target.
    private static String stampColumn(Type type) {
        return switch (type) {
            case MEMBER, COVER -> ",COALESCE(a.created_at,0)";
            case STACK_MEMBER, STACK_COVER -> ",COALESCE(s.created_at,0)";
            default -> "";
        };
    }

    private void read(Type type,String query,String[] args) {
        control.check();
        try (var rows=sql.rawQuery(query,args,control.signal())) {
            while (rows.moveToNext()) {
                control.check();
                emit(new Target(type,rows.getLong(0),rows.getLong(1),
                        rows.getColumnCount() == 3 ? rows.getLong(2) : -1, ""));
            }
        }
    }
}
