package com.animeshelf.app;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.os.Build;
import android.os.CancellationSignal;

import com.animeshelf.app.security.AppLockManager;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-use, foreground-only tag edits. No media, model or XMP writes on the preview path. */
final class TagQualityEdit {
    enum Kind { RENAME, ADD_ALIAS, REMOVE_ALIAS, JOIN }

    record Request(Kind kind, List<Long> ids, String value, boolean keepOld, long groupId, long scopeGroup) {
        Request(Kind kind,List<Long> ids,String value,boolean keepOld,long groupId) {
            this(kind,ids,value,keepOld,groupId,TagGroups.ALL);
        }

        Request {
            if (kind==null || ids==null || ids.isEmpty() || scopeGroup<TagGroups.ALL
                    || kind==Kind.JOIN && groupId<=0) throw stale();
            var unique=new LinkedHashSet<Long>();
            for (Long id:ids) {
                if (id==null || id<=0) throw stale();
                unique.add(id);
            }
            ids=List.copyOf(unique);
            if (kind!=Kind.JOIN && ids.size()!=1)
                throw new IllegalArgumentException("一次只能修改一个标签");
            // An existing malformed alias must be removable by its exact spelling.
            if (kind==Kind.JOIN) value="";
            else if (kind==Kind.REMOVE_ALIAS) {
                if (value==null) throw stale();
            } else {
                value=value==null ? "" : value.trim();
                if (value.length()>65_536) throw new IllegalArgumentException("名称超出检查上限");
                if (value.isEmpty() || value.codePoints().allMatch(c->Character.isWhitespace(c)
                        || Character.isSpaceChar(c) || Character.getType(c)==Character.FORMAT))
                    throw new IllegalArgumentException("名称不能为空");
                if (value.codePoints().anyMatch(c->Character.isISOControl(c) || c==0xfffe || c==0xffff
                        || Character.getType(c)==Character.SURROGATE))
                    throw new IllegalArgumentException("请去除名称中的控制字符或无效字符");
            }
        }

        @Override public String toString() { return "标签调整 · "+kind; }
    }

    private record Stamp(AssistRecommendationCache.ReviewRevision revision,int permissions) {}
    private record Effect(String original,String message,int changes,TagQualityEditMedia.Impact media) {}

    static final class Preview {
        private final Request request;
        private final Stamp stamp;
        private final Effect effect;
        private final CancellationSignal source;
        private final AtomicBoolean used=new AtomicBoolean();

        private Preview(Request request,Stamp stamp,Effect effect,CancellationSignal source) {
            this.request=request;
            this.stamp=stamp;
            this.effect=effect;
            this.source=source;
        }

        Request request() { return request; }
        String message() { return effect.message; }
        int changes() { return effect.changes; }
    }

    private final Context app;
    private final AppDatabase db;
    private final AssistStore store;

    TagQualityEdit(Context context) {
        app=context.getApplicationContext();
        db=AppDatabase.get(app);
        store=new AssistStore(db);
    }

    private boolean allowed(String permission) {
        return app.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }

    private int permissions() {
        if (StorageAccess.allFilesAccess()) return 8;
        if (Build.VERSION.SDK_INT<33) return allowed(Manifest.permission.READ_EXTERNAL_STORAGE) ? 3 : 0;
        return (allowed(Manifest.permission.READ_MEDIA_IMAGES)?1:0)
                | (allowed(Manifest.permission.READ_MEDIA_VIDEO)?2:0)
                | (Build.VERSION.SDK_INT>=34 && allowed(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)?4:0);
    }

    private Stamp stamp() {
        if (AppLockManager.needsUnlock(app) || db!=AppDatabase.get(app)) throw stale();
        return new Stamp(AssistRecommendationCache.reviewRevision(store),permissions());
    }

    private static IllegalStateException stale() {
        return new IllegalStateException("内容已变化，请重新核对");
    }

    Preview preview(Request request,CancellationSignal signal) {
        signal.throwIfCanceled();
        try {
            Stamp before=stamp();
            Effect effect=inspect(request,signal);
            if (!before.equals(stamp())) throw stale();
            signal.throwIfCanceled();
            return new Preview(request,before,effect,signal);
        } catch (SQLiteException | SecurityException problem) {
            throw new IllegalStateException("暂时无法核实影响范围，请重新检查");
        }
    }

    int commit(Preview preview,CancellationSignal signal) {
        if (preview==null || !preview.used.compareAndSet(false,true)) throw stale();
        Request request=preview.request;
        signal.throwIfCanceled();
        preview.source.throwIfCanceled();
        // Match file-queue creation and sidecar commits: lock first, then the library writer.
        synchronized (SidecarManager.LOCK) {
            signal.throwIfCanceled();
            preview.source.throwIfCanceled();
            try {
                SQLiteDatabase sql=db.getWritableDatabase();
                sql.beginTransactionNonExclusive();
                try {
                    if (!preview.stamp.equals(stamp())) throw stale();
                    Effect current=inspect(request,signal);
                    if (!preview.effect.equals(current) || !preview.stamp.equals(stamp())) throw stale();
                    // Last cancellation boundary. Once mutation starts, finish or roll back as a unit.
                    preview.source.throwIfCanceled();
                    signal.throwIfCanceled();
                    if (current.changes>0) apply(sql,request,current);
                    if (AppLockManager.needsUnlock(app) || !preview.stamp.revision.sameVisibility(store)
                            || preview.stamp.permissions!=permissions()) throw stale();
                    sql.setTransactionSuccessful();
                } finally {
                    sql.endTransaction();
                }
            } catch (SQLiteException | SecurityException problem) {
                throw new IllegalStateException("标签调整未完成，请重新核对");
            }
        }
        if (preview.changes()>0) {
            if (request.kind!=Kind.JOIN) TagSearchIndex.invalidate();
            TagCatalogCache.invalidate();
        }
        return preview.changes();
    }

    private static String value(SQLiteDatabase sql,String query,CancellationSignal signal,String... args) {
        try (var c=sql.rawQuery(query,args,signal)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    private static String owner(SQLiteDatabase sql,String alias,CancellationSignal signal) {
        return value(sql,"SELECT tag_id FROM tag_aliases WHERE alias=?",signal,alias);
    }

    private Effect inspect(Request r,CancellationSignal signal) {
        SQLiteDatabase sql=db.getReadableDatabase();
        if (!"0".equals(value(sql,"SELECT value FROM library_settings WHERE key='sync_import'",signal)))
            throw new IllegalStateException("图库正在同步，请稍后重试");
        if (r.scopeGroup>0 && value(sql,"SELECT name FROM tag_groups WHERE id=?",signal,
                Long.toString(r.scopeGroup))==null) throw stale();
        if (r.scopeGroup==TagGroups.UNGROUPED) {
            // The group index begins with group_id. Check this scope only once, not once per tag.
            var wanted=new HashSet<>(r.ids);
            try (var c=sql.rawQuery("SELECT tag_id FROM tag_group_items",null,signal)) {
                while (c.moveToNext()) {
                    if ((c.getPosition()&255)==0) signal.throwIfCanceled();
                    if (wanted.contains(c.getLong(0))) throw stale();
                }
            }
        }
        if (r.kind!=Kind.RENAME) {
            // Alias/group edits never touch media. As on the results page, a tag with
            // physical owners needs an accessible witness before its name can be shown.
            var scope=new TagQualityScan.Scope(r.scopeGroup,r.ids);
            var source=new TagQualitySource(app,sql,scope,signal,()->{});
            var visible=source.evidence(r.ids);
            if (visible.size()!=r.ids.size() || visible.containsValue(TagQualitySource.UNVERIFIED))
                throw new IllegalStateException("访问范围已变化，请重新检查");
        }
        if (r.kind==Kind.JOIN) return group(sql,r,signal);

        long tag=r.ids.get(0);
        String id=Long.toString(tag);
        String original=value(sql,"SELECT name FROM tags WHERE id=?",signal,id);
        if (original==null || r.scopeGroup>0 && value(sql,
                "SELECT 1 FROM tag_group_items WHERE group_id=? AND tag_id=?",signal,
                Long.toString(r.scopeGroup),id)==null) throw stale();
        String alias=owner(sql,r.value,signal);
        if (r.kind==Kind.REMOVE_ALIAS) {
            if (!id.equals(alias)) throw stale();
        } else if (value(sql,"SELECT 1 FROM tags WHERE name=?",signal,r.value)!=null
                || alias!=null && (r.kind!=Kind.RENAME || !alias.equals(id))) {
            throw new IllegalArgumentException("名称已被正式标签或别名占用");
        }

        String mappings=value(sql,"SELECT COUNT(*) FROM assist_mapping WHERE tag_id=?",signal,id);
        boolean personal=value(sql,"SELECT 1 FROM assist_personal WHERE tag_id=?",signal,id)!=null;
        String info="手动映射 "+mappings+" 项"+(personal?"，保留个性化配置":"")+"。自动匹配、个性化推荐资格和文字搜索结果可能改变。";
        if (r.kind!=Kind.RENAME) {
            String action=r.kind==Kind.ADD_ALIAS ? "添加" : "移除";
            return new Effect(original,"「"+original+"」\n"+action+"别名「"+r.value+"」\n\n"
                    +info+"不会新增待保存任务。",1,null);
        }
        String oldOwner=owner(sql,original,signal);
        if (r.keepOld && oldOwner!=null && !oldOwner.equals(id))
            throw new IllegalArgumentException("旧名已被其他标签占用，无法保留为别名。请取消勾选或先核对归属。");
        TagQualityEditMedia.Impact impact=TagQualityEditMedia.inspect(app,sql,tag,db.fileEpoch(),signal);
        String note=r.keepOld ? "保留旧名为别名，近似候选可能继续出现。" : "不保留旧名为别名。";
        if (alias!=null) note+="新名称将从本标签的别名转为正式名。";
        if (AssistRank.artistPrefix(original)!=AssistRank.artistPrefix(r.value)
                || !java.util.Objects.equals(AssistRank.ratingLevel(original),AssistRank.ratingLevel(r.value)))
            note+="画师或分级识别规则会变化，可能影响个性化推荐资格。";
        String files="关联 "+impact.total()+" 项媒体，其中 "+impact.pending()+" 项已待保存。"
                +"改名后全部待保存，不直接写入 XMP。";
        if (r.keepOld && impact.total()>0) files+="写回前采用含旧名的外部 XMP，可能重新创建旧标签。";
        return new Effect(original,"「"+original+"」 → 「"+r.value+"」\n"+note+"\n\n"+files+"\n"+info,1,impact);
    }

    private static Effect group(SQLiteDatabase sql,Request r,CancellationSignal signal) {
        String target=Long.toString(r.groupId);
        String name=value(sql,"SELECT name FROM tag_groups WHERE id=?",signal,target);
        if (name==null) throw stale();
        int total=0, existing=0;
        for (int i=0;i<r.ids.size();i+=IntegrityLibrary.BATCH) {
            signal.throwIfCanceled();
            var page=r.ids.subList(i,Math.min(i+IntegrityLibrary.BATCH,r.ids.size()));
            String where=r.scopeGroup>0 ?
                    " AND EXISTS(SELECT 1 FROM tag_group_items s WHERE s.group_id="+r.scopeGroup+" AND s.tag_id=t.id)" : "";
            String query="SELECT COUNT(*),COUNT(m.tag_id) FROM tags t"
                    +" LEFT JOIN tag_group_items m ON m.group_id="+r.groupId+" AND m.tag_id=t.id"
                    +" WHERE t.id IN ("+BulkMetadataEdit.marks(page.size())+")"+where;
            try (var rows=sql.rawQuery(query,StackRepository.args(page),signal)) {
                if (!rows.moveToFirst() || rows.getInt(0)!=page.size()) throw stale();
                total+=rows.getInt(0);
                existing+=rows.getInt(1);
            }
        }
        String extra=switch(name.trim().toLowerCase(Locale.ROOT)) {
            case "画师","作者","插画师","artist","artists","角色","character","characters" ->
                    "加入画师或角色组后，推荐类型和个性化资格可能变化，原映射与配置保留。";
            default -> "";
        };
        return new Effect(name,"加入「"+name+"」\n新增 "+(total-existing)+" 个标签，已有 "+existing+" 个。"
                +"\n\n其他分组保留，引用本组的智能相册可能变化。不会新增待保存任务。"+extra,total-existing,null);
    }

    private void apply(SQLiteDatabase sql,Request r,Effect current) {
        String id=Long.toString(r.ids.get(0));
        switch (r.kind) {
            case JOIN -> {
                if (new TagGroups(db).addTagsToGroup(r.groupId,r.ids)!=current.changes) throw stale();
            }
            case REMOVE_ALIAS -> {
                if (sql.delete("tag_aliases","tag_id=? AND alias=?",new String[]{id,r.value})!=1) throw stale();
            }
            case ADD_ALIAS -> {
                ContentValues alias=new ContentValues();
                alias.put("alias",r.value);
                alias.put("tag_id",r.ids.get(0));
                if (sql.insertOrThrow("tag_aliases",null,alias)<0) throw stale();
            }
            case RENAME -> {
                // UPDATE fires dirty_tag_name. Do not suspend import guards, mark jobs
                // a second time, or replace another tag/alias on a uniqueness conflict.
                sql.delete("tag_aliases","alias=? AND tag_id=?",new String[]{r.value,id});
                ContentValues name=new ContentValues();
                name.put("name",r.value);
                if (sql.update("tags",name,"id=? AND name=?",new String[]{id,current.original})!=1) throw stale();
                if (!r.keepOld)
                    sql.delete("tag_aliases","alias=? AND tag_id=?",new String[]{current.original,id});
                if (id.equals(owner(sql,current.original,null))!=r.keepOld
                        || owner(sql,r.value,null)!=null) throw stale();
                TagQualityEditMedia.verify(sql,r.ids.get(0),current.media);
            }
        }
    }
}
