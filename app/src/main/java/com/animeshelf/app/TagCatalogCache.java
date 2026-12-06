package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.text.CollationKey;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight resident in-memory catalog of tag definitions, groups, and fixed group memberships.
 * Holds only id/name/color (no per-tag media counts) so quick-tagging sheets open and switch groups
 * without scanning media_tags or joining tag_groups on every open.
 */
final class TagCatalogCache {
    static final class Snapshot {
        final String dbPath;
        final long tagRevision;
        final long localGeneration;
        final List<TagGroups.Group> groups;
        final Map<Long, TagGroups.Group> groupsById;
        final List<Models.Tag> allTags;
        final Map<Long, Models.Tag> tagsById;
        final Map<Long, Integer> tagOrder;
        final Map<Long, List<Models.Tag>> fixedGroupTags;
        final Map<Long, Set<Long>> fixedGroupTagIds;
        final Map<Long, String> groupNamesByTagId;
        private volatile Map<Long, CollationKey> cachedCollationKeys;

        Snapshot(String dbPath,
                 long tagRevision,
                 long localGeneration,
                 List<TagGroups.Group> groups,
                 Map<Long, TagGroups.Group> groupsById,
                 List<Models.Tag> allTags,
                 Map<Long, Models.Tag> tagsById,
                 Map<Long, Integer> tagOrder,
                 Map<Long, List<Models.Tag>> fixedGroupTags,
                 Map<Long, Set<Long>> fixedGroupTagIds,
                 Map<Long, String> groupNamesByTagId) {
            this.dbPath = dbPath;
            this.tagRevision = tagRevision;
            this.localGeneration = localGeneration;
            this.groups = groups;
            this.groupsById = groupsById;
            this.allTags = allTags;
            this.tagsById = tagsById;
            this.tagOrder = tagOrder;
            this.fixedGroupTags = fixedGroupTags;
            this.fixedGroupTagIds = fixedGroupTagIds;
            this.groupNamesByTagId = groupNamesByTagId;
        }

        /** Lazily builds and caches Locale.CHINA CollationKeys once per snapshot revision. */
        Map<Long, CollationKey> collationKeys() {
            Map<Long, CollationKey> map = cachedCollationKeys;
            if (map != null) return map;
            synchronized (this) {
                map = cachedCollationKeys;
                if (map != null) return map;
                Collator collator = Collator.getInstance(Locale.CHINA);
                Map<Long, CollationKey> built = new HashMap<>(allTags.size() * 2 + 4);
                for (int i = 0; i < allTags.size(); i++) {
                    Models.Tag t = allTags.get(i);
                    built.put(t.id, collator.getCollationKey(t.name));
                }
                Map<Long, CollationKey> unmodifiable = Collections.unmodifiableMap(built);
                cachedCollationKeys = unmodifiable;
                return unmodifiable;
            }
        }
    }

    private static final Object LOCK = new Object();
    private static final AtomicLong LOCAL_GENERATION = new AtomicLong(1L);
    private static volatile Snapshot cached;

    private TagCatalogCache() {}

    static void invalidate() {
        LOCAL_GENERATION.incrementAndGet();
        cached = null;
    }

    static void warmUp(AppDatabase db) {
        if (db == null) return;
        try {
            snapshot(db);
        } catch (Exception ignored) {
        }
    }

    /**
     * Returns the current in-memory snapshot only if it matches the open database path,
     * in-process mutation generation, and SQLite tag revision without rebuilding.
     */
    static Snapshot peekIfValid(AppDatabase db) {
        if (db == null) return null;
        Snapshot current = cached;
        if (current == null || current.localGeneration != LOCAL_GENERATION.get()) return null;
        SQLiteDatabase sql = db.getReadableDatabase();
        String path = sql.getPath();
        if (path == null ? current.dbPath != null : !path.equals(current.dbPath)) return null;
        long rev = TagSearchIndex.readRevision(sql);
        if (rev < 0 || current.tagRevision != rev) return null;
        return current;
    }

    static boolean isSnapshotCurrent(AppDatabase db, Snapshot snap) {
        if (db == null || snap == null) return false;
        Snapshot valid = peekIfValid(db);
        return valid == snap;
    }

    static Snapshot snapshot(AppDatabase db) {
        SQLiteDatabase sql = db.getReadableDatabase();
        String path = sql.getPath();
        long localGen = LOCAL_GENERATION.get();
        long rev = TagSearchIndex.readRevision(sql);
        Snapshot current = cached;
        if (matches(current, path, rev, localGen)) return current;

        synchronized (LOCK) {
            localGen = LOCAL_GENERATION.get();
            rev = TagSearchIndex.readRevision(sql);
            current = cached;
            if (matches(current, path, rev, localGen)) return current;

            List<TagGroups.Group> groups = new ArrayList<>();
            Map<Long, TagGroups.Group> groupsById = new HashMap<>();
            Map<Long, List<Models.Tag>> mutableGroupTags = new HashMap<>();
            Map<Long, Set<Long>> mutableGroupIds = new HashMap<>();
            try (Cursor q = sql.rawQuery(
                    "SELECT id,name,recent_count,frequent_count FROM tag_groups ORDER BY name COLLATE NOCASE,id",
                    null)) {
                while (q.moveToNext()) {
                    TagGroups.Group g = new TagGroups.Group();
                    g.id = q.getLong(0);
                    g.name = q.getString(1);
                    g.recentCount = q.getInt(2);
                    g.frequentCount = q.getInt(3);
                    groups.add(g);
                    groupsById.put(g.id, g);
                    mutableGroupTags.put(g.id, new ArrayList<>());
                    mutableGroupIds.put(g.id, new HashSet<>());
                }
            }

            List<Models.Tag> allTags = new ArrayList<>();
            Map<Long, Models.Tag> tagsById = new HashMap<>();
            Map<Long, Integer> tagOrder = new HashMap<>();
            try (Cursor q = sql.rawQuery(
                    "SELECT id,name,color FROM tags ORDER BY name COLLATE NOCASE,id", null)) {
                int idx = 0;
                while (q.moveToNext()) {
                    Models.Tag t = new Models.Tag();
                    t.id = q.getLong(0);
                    t.name = q.getString(1);
                    t.color = TagColors.parse(q.getString(2));
                    allTags.add(t);
                    tagsById.put(t.id, t);
                    tagOrder.put(t.id, idx++);
                }
            }

            // Map tagId -> groupIds in a single scan, then distribute in allTags order to preserve
            // exact SQLite "ORDER BY name COLLATE NOCASE, id" ordering per group in O(T + E).
            Map<Long, List<Long>> groupsForTag = new HashMap<>();
            try (Cursor q = sql.rawQuery("SELECT group_id,tag_id FROM tag_group_items", null)) {
                while (q.moveToNext()) {
                    long groupId = q.getLong(0);
                    long tagId = q.getLong(1);
                    if (!groupsById.containsKey(groupId) || !tagsById.containsKey(tagId)) continue;
                    groupsForTag.computeIfAbsent(tagId, k -> new ArrayList<>(2)).add(groupId);
                }
            }

            for (Models.Tag tag : allTags) {
                List<Long> memberGroups = groupsForTag.get(tag.id);
                if (memberGroups == null) continue;
                for (int i = 0; i < memberGroups.size(); i++) {
                    long gid = memberGroups.get(i);
                    List<Models.Tag> list = mutableGroupTags.get(gid);
                    Set<Long> set = mutableGroupIds.get(gid);
                    if (list != null && set != null && set.add(tag.id)) {
                        list.add(tag);
                    }
                }
            }

            Map<Long, StringBuilder> groupNameBuilders = new HashMap<>(groupsForTag.size() * 2 + 4);
            for (TagGroups.Group g : groups) {
                List<Models.Tag> list = mutableGroupTags.get(g.id);
                if (list == null) continue;
                for (int i = 0; i < list.size(); i++) {
                    long tagId = list.get(i).id;
                    StringBuilder sb = groupNameBuilders.get(tagId);
                    if (sb == null) {
                        sb = new StringBuilder(g.name);
                        groupNameBuilders.put(tagId, sb);
                    } else {
                        sb.append(" · ").append(g.name);
                    }
                }
            }
            Map<Long, String> groupNamesByTagId = new HashMap<>(groupNameBuilders.size() * 2 + 4);
            for (Map.Entry<Long, StringBuilder> entry : groupNameBuilders.entrySet()) {
                groupNamesByTagId.put(entry.getKey(), entry.getValue().toString());
            }

            Map<Long, List<Models.Tag>> fixedGroupTags = new HashMap<>(mutableGroupTags.size() * 2);
            Map<Long, Set<Long>> fixedGroupTagIds = new HashMap<>(mutableGroupIds.size() * 2);
            for (TagGroups.Group g : groups) {
                List<Models.Tag> list = mutableGroupTags.get(g.id);
                Set<Long> set = mutableGroupIds.get(g.id);
                g.count = list == null ? 0 : list.size();
                fixedGroupTags.put(g.id, list == null
                        ? Collections.emptyList()
                        : Collections.unmodifiableList(list));
                fixedGroupTagIds.put(g.id, set == null
                        ? Collections.emptySet()
                        : Collections.unmodifiableSet(set));
            }

            Snapshot fresh = new Snapshot(
                    path,
                    rev,
                    localGen,
                    Collections.unmodifiableList(groups),
                    Collections.unmodifiableMap(groupsById),
                    Collections.unmodifiableList(allTags),
                    Collections.unmodifiableMap(tagsById),
                    Collections.unmodifiableMap(tagOrder),
                    Collections.unmodifiableMap(fixedGroupTags),
                    Collections.unmodifiableMap(fixedGroupTagIds),
                    Collections.unmodifiableMap(groupNamesByTagId));
            if (rev >= 0 && localGen == LOCAL_GENERATION.get()) {
                cached = fresh;
            }
            return fresh;
        }
    }

    static boolean hasDynamicShortcuts(Snapshot snap, long groupId) {
        if (snap == null || groupId == TagGroups.ALL || groupId == TagGroups.UNGROUPED) return false;
        TagGroups.Group g = snap.groupsById.get(groupId);
        return g != null && (g.recentCount > 0 || g.frequentCount > 0);
    }

    static List<Models.Tag> tagsForGroup(AppDatabase db, Snapshot snap, long groupId) {
        if (snap == null) snap = snapshot(db);
        if (groupId == TagGroups.ALL) return snap.allTags;
        if (groupId == TagGroups.UNGROUPED) {
            Set<Long> grouped = new HashSet<>();
            for (Set<Long> ids : snap.fixedGroupTagIds.values()) grouped.addAll(ids);
            List<Models.Tag> out = new ArrayList<>();
            for (Models.Tag t : snap.allTags) {
                if (!grouped.contains(t.id)) out.add(t);
            }
            return out;
        }
        TagGroups.Group g = snap.groupsById.get(groupId);
        if (g == null) return Collections.emptyList();
        List<Models.Tag> fixed = snap.fixedGroupTags.get(groupId);
        if (fixed == null) fixed = Collections.emptyList();
        if (g.recentCount == 0 && g.frequentCount == 0) return fixed;

        Set<Long> fixedIds = snap.fixedGroupTagIds.get(groupId);
        if (fixedIds == null) fixedIds = Collections.emptySet();
        List<Long> dynamicIds = TagGroups.dynamicShortcutIds(
                db.getReadableDatabase(), groupId, g.recentCount, g.frequentCount, fixedIds);
        if (dynamicIds.isEmpty()) return fixed;

        List<Models.Tag> merged = new ArrayList<>(fixed.size() + dynamicIds.size());
        merged.addAll(fixed);
        Set<Long> seen = new LinkedHashSet<>(fixedIds);
        for (int i = 0; i < dynamicIds.size(); i++) {
            long id = dynamicIds.get(i);
            if (!seen.add(id)) continue;
            Models.Tag tag = snap.tagsById.get(id);
            if (tag != null) merged.add(tag);
        }
        return merged;
    }

    /** Resolves tag IDs into display names ordered identically to AppDatabase.getTagsForMedia(). */
    static List<String> resolveTagNames(AppDatabase db, Snapshot snap, Collection<Long> tagIds) {
        if (tagIds == null || tagIds.isEmpty()) return Collections.emptyList();
        Snapshot current = snap != null ? snap : peekIfValid(db);
        if (current == null) current = snapshot(db);
        List<Models.Tag> resolved = new ArrayList<>(tagIds.size());
        for (Long id : tagIds) {
            if (id == null) continue;
            Models.Tag t = current.tagsById.get(id);
            if (t != null) resolved.add(t);
        }
        if (resolved.size() > 1) {
            final Map<Long, Integer> order = current.tagOrder;
            resolved.sort(Comparator.comparingInt(t -> order.getOrDefault(t.id, Integer.MAX_VALUE)));
        }
        List<String> names = new ArrayList<>(resolved.size());
        for (int i = 0; i < resolved.size(); i++) names.add(resolved.get(i).name);
        return names;
    }

    private static boolean matches(Snapshot current, String path, long rev, long localGen) {
        return rev >= 0
                && current != null
                && current.tagRevision == rev
                && current.localGeneration == localGen
                && (path == null ? current.dbPath == null : path.equals(current.dbPath));
    }
}
