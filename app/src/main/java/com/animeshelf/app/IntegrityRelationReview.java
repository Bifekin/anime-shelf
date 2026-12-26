package com.animeshelf.app;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.IntegrityRelations.Target;
import com.animeshelf.app.IntegrityRelations.Type;
import com.animeshelf.app.security.AppLockManager;

import java.util.*;

/** Session-local structural results. No album name, media URI or navigation grant is cached. */
final class IntegrityRelationReview {
    private final Context app;
    private final List<Target> targets;
    private final long epoch;

    IntegrityRelationReview(Context context, List<Target> targets, long epoch) {
        this.app = context.getApplicationContext();
        this.targets = targets;
        this.epoch = epoch;
    }

    static long id(int index) {
        if (index < 0 || index >= IntegrityRelations.MAX_TARGETS) throw new IntegrityFindings.Limit();
        return Long.MIN_VALUE + 1 + index;
    }

    static boolean isRelation(long id) {
        return id > Long.MIN_VALUE && id <= Long.MIN_VALUE + IntegrityRelations.MAX_TARGETS;
    }

    private Target target(long id) {
        if (!isRelation(id)) return null;
        int index = (int)(id - Long.MIN_VALUE - 1);
        return index < targets.size() ? targets.get(index) : null;
    }

    private boolean valid(IntegrityLibrary lib) {
        return lib.epoch() == epoch && !AppLockManager.needsUnlock(app);
    }

    // Selected-photos grants do not establish access to an entire album or a rule's scope.
    private boolean fullAccess() {
        if (StorageAccess.allFilesAccess()) return true;
        if (Build.VERSION.SDK_INT < 33) return granted(Manifest.permission.READ_EXTERNAL_STORAGE);
        return granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO);
    }

    private boolean granted(String permission) {
        return app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private record Album(String title, boolean smart, long cover, long created) {
        boolean matches(Target t) {
            return t.created() == created
                    && (t.type() != Type.SMART || smart)
                    && (t.type() != Type.COVER || cover == t.linkedId());
        }
    }

    private static boolean album(Type type) {
        return type == Type.COVER || type == Type.MEMBER || type == Type.SMART;
    }

    private Map<Long,Album> albums(long[] ids, Control control) {
        var names = new HashMap<Long,Album>();
        if (!fullAccess()) return names;
        Set<String> wanted = new LinkedHashSet<>();
        for (long id : ids) {
            Target t = target(id);
            if (t != null && t.id() > 0 && album(t.type())) wanted.add(Long.toString(t.id()));
        }
        if (wanted.isEmpty()) return names;
        var sql = AppDatabase.get(app).getReadableDatabase();
        String[] keys = wanted.toArray(new String[0]);
        for (int first = 0; first < keys.length; first += IntegrityLibrary.BATCH) {
            control.check();
            String[] args = Arrays.copyOfRange(keys, first, Math.min(keys.length, first + IntegrityLibrary.BATCH));
            String query = "SELECT id,name,is_smart,cover_media_id,created_at FROM albums"
                    + " WHERE id IN (" + BulkMetadataEdit.marks(args.length) + ") AND length(name) BETWEEN 1 AND 512";
            try (var rows = sql.rawQuery(query, args, control.signal())) {
                while (rows.moveToNext()) {
                    control.check();
                    String title = rows.getString(1).replace('\n',' ').replace('\r',' ').trim();
                    if (!title.isEmpty()) names.put(rows.getLong(0),
                            new Album(title, rows.getInt(2) != 0, rows.getLong(3), rows.getLong(4)));
                }
            }
        }
        return names;
    }

    Map<Long,Issue> page(long[] ids, IntegrityLibrary lib, Control control) {
        control.check();
        if (!valid(lib)) return Map.of();
        var names = albums(ids, control);
        if (!fullAccess()) names.clear();
        var result = new LinkedHashMap<Long,Issue>();
        for (long id : ids) {
            control.check();
            Target t = target(id);
            if (t == null) continue;
            Album owner = names.get(t.id());
            result.put(id, describe(id, t, owner != null && album(t.type()) && owner.matches(t) ? owner : null, ""));
        }
        return valid(lib) ? result : Map.of();
    }

    private static Issue describe(long id, Target t, Album owner, String action) {
        String kind = switch (t.type()) {
            case SMART -> "智能相册";
            case ALBUM, COVER, MEMBER -> owner != null && owner.smart ? "智能相册" : "相册";
            case STACK_MEMBER, STACK_COVER -> "堆叠";
            case TAG -> "标签关联";
            case JOB, TASK -> "元数据任务";
            case RECEIPT -> "写入回执";
        };
        String title = kind + (owner == null ? "" : "「" + owner.title + "」") + " · 第 " + (id - Long.MIN_VALUE) + " 项";
        String cause = switch (t.type()) {
            case SMART -> "条件无法解析，或引用的对象已失效。";
            case ALBUM -> "原相册已不可用。";
            case COVER -> "固定封面指向的图片已不在图库中。";
            case MEMBER -> "成员引用的相册或图片已不在图库中。";
            case STACK_COVER -> "主图不在当前堆叠成员中。";
            case STACK_MEMBER -> "成员引用的堆叠或图片已失效。";
            case TAG -> "标签关联的图片已不在图库中。";
            case JOB -> "保存任务关联的图片已不在图库中。";
            case TASK -> "待处理记录关联的图片已不在图库中。";
            case RECEIPT -> "回执引用的图片已失效，或修订号与任务不一致。";
        };
        if (action.isEmpty() && owner == null) cause += "请使用「复查异常」核实。";
        return new Issue(id, t.reason(), title, action, cause, State.REVIEW, Flag.RELATION);
    }

    private record Link(Issue issue, String mode) {}

    Issue detail(long id, IntegrityLibrary lib, Control control) {
        Link link = resolve(id, lib, control);
        return link == null ? null : link.issue;
    }

    Intent destination(Issue compared, IntegrityLibrary lib, Control control) {
        if (compared == null || compared.folder().isEmpty()) return null;
        Link fresh = resolve(compared.id(), lib, control);
        if (fresh == null || !fresh.issue.equals(compared) || fresh.mode.isEmpty()) return null;
        long owner = target(compared.id()).id();
        boolean rule = "rule".equals(fresh.mode);
        var intent = new Intent(app, rule ? SmartAlbumActivity.class : GalleryActivity.class)
                .putExtra(IntegrityReviewUi.FROM_REVIEW, true).putExtra("id", owner);
        if (!rule) intent.putExtra("mode", fresh.mode)
                .putExtra("title", "stack".equals(fresh.mode) ? "图片堆叠" : "相册");
        return intent;
    }

    private Link resolve(long id, IntegrityLibrary lib, Control control) {
        control.check();
        Target t = target(id);
        if (t == null || !valid(lib)) return null;
        if (!fullAccess()) return new Link(describe(id, t, null, ""), "");
        // A reason alone cannot distinguish two broken covers or two receipts on one media.
        Scope scope = t.type() == Type.ALBUM
                ? new Scope(Kind.ALBUM, Long.toString(t.id()), false, null, "") : Scope.all();
        Set<Target> current = new HashSet<>();
        lib.inspectTargets(scope, Set.of(t), current::add);
        if (!current.contains(t)) return null;
        Album owner = null;
        String mode = "", action = "";
        if (t.id() > 0) {
            if (album(t.type())) {
                owner = albums(new long[]{id}, control).get(t.id());
                if (owner == null) return new Link(describe(id, t, null, ""), "");
                if (!owner.matches(t)) return null;
                if (t.type() == Type.SMART) {
                    mode = "rule";
                    action = "查看条件";
                } else if (owner.smart ? AlbumRules.compile(AppDatabase.get(app), t.id(), null).valid
                        : accessible(t, false, lib, control)) {
                    mode = owner.smart ? "smart" : "album";
                    action = "查看相册";
                }
            } else if (t.type() == Type.STACK_COVER && accessible(t, true, lib, control)) {
                mode = "stack";
                action = "查看堆叠";
            }
        }
        control.check();
        if (!valid(lib)) return null;
        if (!fullAccess()) return new Link(describe(id, t, null, ""), "");
        return new Link(describe(id, t, owner, action), mode);
    }

    // Only the chosen object is probed. A missing album member cannot be shown by the gallery.
    // A stack requires at least two accessible, consistent members and a safe cover reference.
    private boolean accessible(Target t, boolean stack, IntegrityLibrary lib, Control control) {
        String owner = Long.toString(t.id());
        String query = "SELECT m.id,m.uri,m.is_video,(" + IntegrityLibrary.VISIBLE
                + " AND m.offline=0 AND NOT " + IntegrityLibrary.BUSY
                + (stack ? " AND m.stack_id=i.stack_id" : "") + ") FROM "
                + (stack ? "media_stack_items i LEFT JOIN media m ON m.id=i.media_id WHERE i.stack_id=?"
                         : "album_items i JOIN media m ON m.id=i.media_id WHERE i.album_id=?");
        var access = new IntegrityLibraryAccess(app);
        Map<Long,Boolean> page = new HashMap<>();
        int count = 0;
        try (var rows = AppDatabase.get(app).getReadableDatabase().rawQuery(query, new String[]{owner}, control.signal())) {
            while (rows.moveToNext()) {
                control.check();
                if (rows.getInt(3) == 0 || !access.accept(rows.getLong(0), rows.getString(1), rows.getInt(2) != 0))
                    return false;
                page.put(rows.getLong(0), Boolean.TRUE);
                count++;
                if (page.size() == IntegrityLibrary.BATCH) {
                    access.filter(page, control.signal());
                    if (page.size() != IntegrityLibrary.BATCH) return false;
                    page.clear();
                }
            }
        }
        int expected = page.size();
        access.filter(page, control.signal());
        if (page.size() != expected || !fullAccess()) return false;
        if (!stack) return true;
        if (count < 2 || t.linkedId() <= 0) return false;
        var cover = lib.verify(new long[]{t.linkedId()}).get(t.linkedId());
        return cover != null && !cover.offline() && !cover.busy();
    }
}
