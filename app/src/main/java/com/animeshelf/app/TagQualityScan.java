package com.animeshelf.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.CancellationSignal;

import com.animeshelf.app.TagQualitySource.Row;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockManager;
import java.util.*;
import java.util.function.Consumer;

/** One foreground catalog check. Only publish a completed instance to the UI. */
final class TagQualityScan {
    enum Type { NEAR, ALIAS, FORMAT, REFERENCE, OPTIONAL }
    record Scope(long groupId,List<Long> ids) {
        Scope {
            if (groupId<TagGroups.ALL) throw stale();
            ids=ids==null ? List.of() : List.copyOf(new LinkedHashSet<>(ids));
            for (long id:ids) if (id<=0) throw stale();
        }
    }
    record Finding(Type type,String reason,List<Long> ids,String key) {}
    record Label(long id,String name,List<String> aliases,List<String> groups) {}

    private final Context app;
    private final AppDatabase db;
    private Scope scope;
    private MappingReadAccess access;
    private Revision revision;
    private Map<Long,Row> catalog;
    private TagQualityIndex index;
    private Map<Long,Long> evidence;
    private final Map<Long,Label> labels=new LinkedHashMap<>();
    private final Map<Long,List<Finding>> single=new LinkedHashMap<>();
    private List<Finding> findings=List.of();
    private boolean incomplete,complete;

    TagQualityScan(Context context) {
        app=context.getApplicationContext();
        db=AppDatabase.get(app);
    }

    static IllegalStateException stale() { return new IllegalStateException("内容已变化，请重新检查"); }

    private record Revision(long epoch,long visibility,long names,long tagChanges,long scope,
                            String recommendation,boolean video,boolean partial) {}

    private boolean granted(String permission) {
        return app.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }

    // Android may grant the selected-media bit alongside full access. Check the
    // actual grant mode just as IntegrityLibraryAccess does before probing every ID.
    boolean partialGrant() {
        return Build.VERSION.SDK_INT>=34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                && !StorageAccess.allFilesAccess()
                && (!granted(Manifest.permission.READ_MEDIA_IMAGES) || !granted(Manifest.permission.READ_MEDIA_VIDEO));
    }

    private Revision snapshot() {
        if (AppLockManager.needsUnlock(app)) throw stale();
        var sql=db.getReadableDatabase();
        var rev=CatalogRevision.read(sql);
        long names=TagSearchIndex.readRevision(sql);
        if (names<0 || rev.library()<0) throw stale();
        return new Revision(db.fileEpoch(),HiddenPrefs.visibilityRevision(),names,rev.tags(),
                rev.forMask(0),AssistRecommendationCache.revision(sql),
                Build.VERSION.SDK_INT>=33 && granted(Manifest.permission.READ_MEDIA_VIDEO),
                partialGrant());
    }

    // This count describes definitions in the management range. It never counts media or
    // discloses how many associations are hidden. Selected IDs take priority over the group.
    static int count(Context context,Scope scope,CancellationSignal stop) {
        stop.throwIfCanceled();
        if (AppLockManager.needsUnlock(context)) throw stale();
        var sql=AppDatabase.get(context).getReadableDatabase();
        if (!scope.ids.isEmpty()) return scope.ids.size();
        String filter=scope.groupId==TagGroups.ALL ? "" : scope.groupId==TagGroups.UNGROUPED
                ? " WHERE t.id NOT IN (SELECT tag_id FROM tag_group_items WHERE tag_id IS NOT NULL)"
                : " WHERE t.id IN (SELECT tag_id FROM tag_group_items WHERE group_id=?)";
        String[] args=scope.groupId>0?new String[]{Long.toString(scope.groupId)}:null;
        try (var rows=sql.rawQuery("SELECT COUNT(*) FROM tags t"+filter,args,stop)) {
            if (!rows.moveToFirst()) throw stale();
            return rows.getInt(0);
        }
    }

    boolean current() { return current(new CancellationSignal()); }

    boolean current(CancellationSignal signal) {
        signal.throwIfCanceled();
        try {
            if (!complete || !access.current() || !revision.equals(snapshot())) return false;
            if (revision.partial) {
                var reader=new TagQualitySource(app,db.getReadableDatabase(),scope,signal,()->{});
                var live=reader.evidence(evidence.keySet());
                signal.throwIfCanceled();
                if (!live.equals(evidence)) return false;
            }
            signal.throwIfCanceled();
            return access.current() && revision.equals(snapshot());
        } catch (RuntimeException denied) {
            signal.throwIfCanceled();
            return false;
        }
    }

    void run(Scope scope,CancellationSignal signal,Consumer<String> progress) {
        run(scope,signal,progress,()->{});
    }

    void run(Scope scope,CancellationSignal signal,Consumer<String> progress,Runnable checkpoint) {
        if (revision!=null) throw new IllegalStateException("请新建检查会话");
        this.scope=scope;
        check(null,Set.of(),signal,progress,checkpoint);
    }

    TagQualityScan refresh(Collection<Long> changed,CancellationSignal signal) {
        signal.throwIfCanceled();
        if (!complete || !access.current() || changed.isEmpty() || !labels.keySet().containsAll(changed))
            throw stale();
        var next=new TagQualityScan(app);
        next.scope=scope;
        next.check(this,new LinkedHashSet<>(changed),signal,ignored->{},()->{});
        return next;
    }

    private void check(TagQualityScan prior,Set<Long> changed,CancellationSignal stop,
                       Consumer<String> progress,Runnable pause) {
        stop.throwIfCanceled();
        revision=snapshot();
        access=new MappingReadAccess(app);
        if (prior!=null) {
            Revision old=prior.revision;
            // Every name or alias write contributes equally to both counters.
            // Other changes to tag membership or visibility require a new check.
            if (old.epoch!=revision.epoch || old.visibility!=revision.visibility || old.scope!=revision.scope
                    || old.partial!=revision.partial || old.video!=revision.video
                    || old.tagChanges-revision.tagChanges!=old.names-revision.names) throw stale();
        }
        var reader=new TagQualitySource(app,db.getReadableDatabase(),scope,stop,pause);
        progress.accept("正在核对正式标签、别名和固定组");
        catalog=reader.catalog(prior==null ? null : prior.catalog,changed);
        reader.checkpoint();
        if (!catalog.keySet().containsAll(scope.ids)) throw stale();

        Set<String> dirty=null;
        if (prior==null) index=new TagQualityIndex();
        else {
            dirty=new HashSet<>();
            for (long id:changed) {
                var old=prior.catalog.get(id);
                TagQualityIndex.changedKey(old.name,dirty);
                for (String alias:old.aliases) TagQualityIndex.changedKey(alias,dirty);
            }
            index=prior.index.removing(changed,dirty,stop);
            single.putAll(prior.single);
            for (long id:changed) single.remove(id);
        }

        var targets=new ArrayList<Long>();
        int i=0;
        for (Row row:catalog.values()) {
            if ((i++&255)==0) reader.checkpoint();
            if (reader.includes(row)) targets.add(row.id);
            if (prior!=null && !changed.contains(row.id)) continue;
            index.add(row.id,row.name,false,dirty);
            for (String alias:row.aliases) index.add(row.id,alias,true,dirty);
        }
        progress.accept("正在核实标签可见范围");
        if (prior==null || revision.partial) evidence=reader.evidence(targets);
        else {
            evidence=new HashMap<>(prior.evidence);
            for (long id:changed) evidence.remove(id);
            evidence.putAll(reader.evidence(changed));
        }
        for (long id:targets) {
            if (evidence.getOrDefault(id,TagQualitySource.UNVERIFIED)==TagQualitySource.UNVERIFIED) {
                incomplete=true;
                single.remove(id);
                continue;
            }
            if (prior!=null && !changed.contains(id)) {
                Label old=prior.labels.get(id);
                if (old==null) throw stale();
                labels.put(id,old);
            } else describe(catalog.get(id));
        }
        if (prior!=null && revision.partial) {
            // Renames, aliases and fixed group edits never alter a tag's media links.
            // Losing the witness for the edited label must also invalidate this refresh.
            for (long id:targets) if (!Objects.equals(prior.evidence.get(id),evidence.get(id))) throw stale();
        }
        progress.accept("正在比较原名和别名");
        index.compare(labels.keySet(),dirty,stop,pause);
        Map<String,Finding> output=new LinkedHashMap<>();
        index.collect(output,stop);
        for (var items:single.values()) for (var item:items) output.put(item.key,item);
        int matches=0;
        for (var item:output.values()) if (item.type!=Type.OPTIONAL) matches++;
        progress.accept("已发现 "+matches+" 项建议，正在检查标签引用");
        if (scope.groupId==TagGroups.ALL && scope.ids.isEmpty()) {
            reference(reader,output,"tag_aliases","别名缺少有效的正式标签");
            reference(reader,output,"tag_group_items","固定组成员缺少有效的正式标签");
            reference(reader,output,"assist_mapping","手动映射缺少有效的正式标签");
            reference(reader,output,"assist_personal","个性化设置缺少有效的正式标签");
            // Tag edits do not touch media membership. The two revision deltas above
            // reject unrelated link changes; avoid rescanning millions of links on every edit.
            if (prior==null) reference(reader,output,"media_tags","图片与标签的关联缺少正式标签");
            else for (Finding f:prior.findings) if (f.key.equals("ref:media_tags")) output.put(f.key,f);
        }
        reader.checkpoint();
        var sorted=new ArrayList<>(output.values());
        sorted.sort(Comparator.comparing(Finding::type).thenComparingLong(f->f.ids.isEmpty()?0:f.ids.get(0))
                .thenComparing(Finding::key));
        reader.checkpoint();
        if (!access.current() || !revision.equals(snapshot())) throw stale();
        findings=List.copyOf(sorted);
        complete=true;
    }

    private void describe(Row row) {
        long id=row.id;
        labels.put(id,new Label(id,row.name,List.copyOf(row.aliases),List.copyOf(row.groups.values())));
        var issues=new ArrayList<Finding>();
        String format=TagQualityRules.format(row.name);
        if (!format.isEmpty()) issues.add(new Finding(Type.FORMAT,format,List.of(id),"format:"+id));
        for (String alias:row.aliases) {
            String problem=TagQualityRules.format(alias);
            if (!problem.isEmpty()) {
                issues.add(new Finding(Type.FORMAT,"别名"+problem,List.of(id),"alias-format:"+id));
                break;
            }
        }
        if (row.brokenGroup)
            issues.add(new Finding(Type.REFERENCE,"固定成员引用的标签组已失效",List.of(id),"group:"+id));
        boolean empty=evidence.get(id)==TagQualitySource.EMPTY;
        boolean ungrouped=row.groups.isEmpty() && !row.brokenGroup;
        if (empty || ungrouped) {
            String reason=empty ? ungrouped ? "暂无图片关联 · 未加入正式组" : "暂无图片关联" : "未加入正式组";
            issues.add(new Finding(Type.OPTIONAL,reason,List.of(id),"optional:"+id));
        }
        if (!issues.isEmpty()) single.put(id,List.copyOf(issues));
    }

    private static void reference(TagQualitySource reader,Map<String,Finding> out,String table,String reason) {
        if (reader.missing(table)) {
            String key="ref:"+table;
            out.put(key,new Finding(Type.REFERENCE,reason,List.of(),key));
        }
    }

    int checked() { return complete ? labels.size() : 0; }
    int total() { return checked(); }
    int limited() { return complete && incomplete ? 1 : 0; }
    List<Finding> findings() { return complete ? findings : List.of(); }
    Label label(long id) { return complete ? labels.get(id) : null; }
    boolean inScope(long id) { return label(id)!=null; }

    String title(Finding f) {
        if (f.ids.isEmpty()) return f.reason;
        var item=label(f.ids.get(0));
        String text=item==null || item.name.trim().isEmpty() ? "名称为空" : item.name;
        return f.ids.size()>1 ? text+" 等 "+f.ids.size()+" 个标签" : text;
    }

    String description(Finding f) {
        if (f.ids.isEmpty()) return switch(f.key) {
            case "ref:assist_mapping", "ref:assist_personal" -> "请核对模型推荐设置和标签映射。原归属不明，不自动重建。";
            case "ref:media_tags" -> "请从元数据完整性检查核对图片关联，不自动删除记录。";
            default -> "请核对标签管理中的别名或固定分组。无法确认原归属，不自动清理。";
        };
        if (f.type==Type.FORMAT) {
            Label tag=label(f.ids.get(0));
            if (tag==null) return "当前范围已变化，请重新检查。";
            String raw=tag.name;
            if (f.key.startsWith("alias-format:"))
                for (String alias:tag.aliases) if (!TagQualityRules.format(alias).isEmpty()) {
                    raw=alias;
                    break;
                }
            String suggested=TagQualityRules.suggestion(raw);
            return f.reason+(suggested.isEmpty() ? " · 请核对原文" : " · 建议「"+suggested+"」");
        }
        return f.reason;
    }
}
