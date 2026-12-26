package com.animeshelf.app;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;

import com.animeshelf.app.TagQualityScan.Scope;
import java.util.*;

/** Bounded catalog reads. No lookup here creates a tag, repairs a reference, or opens a media file. */
final class TagQualitySource {
    private static final int PAGE=256;
    private static final int MAX_ENTRIES=400_000, MAX_CHARS=10_000_000;
    private final Context context;
    private final SQLiteDatabase sql;
    private final CancellationSignal stop;
    private final Runnable pause;
    private int entries;
    private long characters;
    private final long group;
    private final Set<Long> picked;

    TagQualitySource(Context context,SQLiteDatabase sql,Scope scope,CancellationSignal stop,Runnable pause) {
        this.context=context;
        this.sql=sql;
        this.stop=stop;
        this.pause=pause;
        group=scope.groupId();
        picked=new HashSet<>(scope.ids());
    }

    static final class Row {
        final long id,created;
        final String name;
        List<String> aliases=List.of();
        Map<Long,String> groups=Map.of();
        boolean brokenGroup;

        Row(long id,String name,long created) { this.id=id; this.name=name; this.created=created; }

        boolean same(Row prior) {
            return prior!=null && prior.created==created && prior.name.equals(name)
                    && prior.aliases.equals(aliases) && prior.groups.equals(groups)
                    && prior.brokenGroup==brokenGroup;
        }
    }

    boolean includes(Row item) {
        if (!picked.isEmpty()) return picked.contains(item.id);
        if (group==TagGroups.ALL) return true;
        return group==TagGroups.UNGROUPED ? item.groups.isEmpty() && !item.brokenGroup : item.groups.containsKey(group);
    }

    private void budget(String name) {
        characters+=name.length();
        if (++entries>MAX_ENTRIES || characters>MAX_CHARS || name.length()>65_536)
            throw new IllegalStateException("名称或关联超出本次检查预算，尚未完成检查");
    }

    void checkpoint() {
        stop.throwIfCanceled();
        pause.run();
        stop.throwIfCanceled();
    }

    // Reuse a prior immutable row only after comparing original spelling and fixed group IDs.
    Map<Long,Row> catalog(Map<Long,Row> prior,Set<Long> changed) {
        if (group>0 && picked.isEmpty()) {
            try (var row=sql.rawQuery("SELECT 1 FROM tag_groups WHERE id=?",new String[]{""+group},stop)) {
                if (!row.moveToFirst()) throw new IllegalStateException("标签组已变化，请重新选择");
            }
        }
        Map<Long,Row> result=new LinkedHashMap<>();
        long after=0;
        while (true) {
            checkpoint();
            Map<Long,Row> page=new LinkedHashMap<>();
            try (var rows=sql.rawQuery("SELECT id,name,created_at FROM tags WHERE id>? ORDER BY id LIMIT "+PAGE,
                    new String[]{Long.toString(after)},stop)) {
                while (rows.moveToNext()) {
                    after=rows.getLong(0);
                    String name=rows.getString(1);
                    budget(name);
                    page.put(after,new Row(after,name,rows.getLong(2)));
                }
            }
            if (page.isEmpty()) break;
            String[] ids=page.keySet().stream().map(String::valueOf).toArray(String[]::new);
            String filter=" IN ("+BulkMetadataEdit.marks(ids.length)+")";
            try (var rows=sql.rawQuery("SELECT tag_id,alias FROM tag_aliases WHERE tag_id"+filter
                    +" ORDER BY tag_id,alias",ids,stop)) {
                while (rows.moveToNext()) {
                    if ((rows.getPosition()&127)==0) stop.throwIfCanceled();
                    Row item=page.get(rows.getLong(0));
                    String alias=rows.getString(1);
                    budget(alias);
                    if (item.aliases.isEmpty()) item.aliases=new ArrayList<>(2);
                    item.aliases.add(alias);
                }
            }
            result.putAll(page);
            if (page.size()<PAGE) break;
        }
        memberships(result);
        if (prior!=null) {
            if (!prior.keySet().equals(result.keySet())) throw TagQualityScan.stale();
            for (var entry:result.entrySet()) {
                if (changed.contains(entry.getKey())) continue;
                Row old=prior.get(entry.getKey());
                if (!entry.getValue().same(old)) throw TagQualityScan.stale();
                entry.setValue(old);
            }
        }
        return result;
    }

    // The composite primary key exists even when an older database lacks the
    // reverse membership index. Never rescan all groups for each page of tags.
    private void memberships(Map<Long,Row> catalog) {
        String query="SELECT i.group_id,i.tag_id,g.name FROM tag_group_items i"
                +" LEFT JOIN tag_groups g ON g.id=i.group_id WHERE (i.group_id,i.tag_id)>(?,?)"
                +" AND i.tag_id IS NOT NULL ORDER BY i.group_id,i.tag_id LIMIT "+PAGE;
        long groupId=Long.MIN_VALUE,tagId=Long.MIN_VALUE;
        while (true) {
            checkpoint();
            String[] args={Long.toString(groupId),Long.toString(tagId)};
            try (var rows=sql.rawQuery(query,args,stop)) {
                while (rows.moveToNext()) {
                    groupId=rows.getLong(0);
                    tagId=rows.getLong(1);
                    Row item=catalog.get(tagId);
                    if (item==null) continue;
                    if (rows.isNull(2)) { item.brokenGroup=true; continue; }
                    String name=rows.getString(2);
                    budget(name);
                    if (item.groups.isEmpty()) item.groups=new LinkedHashMap<>();
                    item.groups.put(groupId,name);
                }
                if (rows.getCount()<PAGE) break;
            }
        }
        // A composite primary key in a legacy rowid table may contain NULL.
        try (var rows=sql.rawQuery("SELECT tag_id FROM tag_group_items WHERE group_id IS NULL",null,stop)) {
            while (rows.moveToNext()) {
                stop.throwIfCanceled();
                Row item=catalog.get(rows.getLong(0));
                if (item!=null) item.brokenGroup=true;
            }
        }
    }

    static final long EMPTY=0, UNVERIFIED=-1;

    // A zero means no physical media_tags row. Only a positive, readable witness may
    // disclose an attached tag. An unavailable association must never look like an empty tag.
    Map<Long,Long> evidence(Collection<Long> ids) {
        Map<Long,Long> proofs=new HashMap<>();
        var page=new ArrayList<String>(PAGE);
        for (Long id:ids) {
            page.add(id.toString());
            if (page.size()==PAGE) {
                checkPage(page,proofs);
                page.clear();
            }
        }
        if (!page.isEmpty()) checkPage(page,proofs);
        return proofs;
    }

    private void checkPage(List<String> page,Map<Long,Long> proofs) {
        checkpoint();
        String query="SELECT t.id,EXISTS(SELECT 1 FROM media_tags mt WHERE mt.tag_id=t.id),"
                +"w.id,w.uri,w.is_video FROM tags t LEFT JOIN media w ON w.id=("
                +"SELECT mt.media_id FROM media_tags mt CROSS JOIN media m ON m.id=mt.media_id"
                +" WHERE mt.tag_id=t.id AND m.offline=0 AND "+IntegrityLibrary.VISIBLE+" LIMIT 1)"
                +" WHERE t.id IN ("+BulkMetadataEdit.marks(page.size())+")";
        var access=new IntegrityLibraryAccess(context);
        Map<Long,Boolean> readable=new HashMap<>();
        var witnesses=new HashMap<Long,Long>();
        try (var rows=sql.rawQuery(query,page.toArray(new String[0]),stop)) {
            while (rows.moveToNext()) {
                long id=rows.getLong(0),media=rows.getLong(2);
                if (rows.getInt(1)==0) proofs.put(id,EMPTY);
                else if (media>0 && access.accept(media,rows.getString(3),rows.getInt(4)!=0)) {
                    readable.put(media,true);
                    witnesses.put(id,media);
                } else proofs.put(id,UNVERIFIED);
            }
        }
        access.filter(readable,stop);
        witnesses.forEach((id,media)->proofs.put(id,readable.containsKey(media)?media:UNVERIFIED));
    }

    boolean missing(String table) {
        checkpoint();
        // A corrupt tag may have millions of references. Probe distinct tag keys only,
        // and report the class of damage rather than a count, name, or suggested deletion.
        String query="SELECT 1 FROM (SELECT DISTINCT tag_id FROM "+table+") r"
                +" LEFT JOIN tags t ON t.id=r.tag_id WHERE t.id IS NULL LIMIT 1";
        try (var rows=sql.rawQuery(query,null,stop)) {
            return rows.moveToFirst();
        }
    }
}
