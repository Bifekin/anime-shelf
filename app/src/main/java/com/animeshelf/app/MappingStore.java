package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;

/** Edits model-to-tag definitions only. Image labels and recognition results are not part of a mapping edit. */
final class MappingStore {
    record Target(long id, String name) {}
    record Link(Target explicit, Target inferred) {
        Target effective() { return explicit != null ? explicit : inferred; }
    }
    /** The exact key and both identities seen by the user. Null after means remove only the explicit link. */
    record Change(String key, Link before, Target after) {}
    record Result(List<Change> undo, Target created, Snapshot snapshot) {}

    private static final int ORDINARY = 1, CHARACTER = 2, ARTIST = 4;
    private static final String MIXED = "普通特征与角色关联到同一标签后，普通特征可能不再推荐该标签。";

    private static int kind(String key) {
        return key.startsWith("artist:") ? ARTIST : key.startsWith("character:") ? CHARACTER : ORDINARY;
    }

    private static int baseType(Target target) {
        return AssistRank.artistPrefix(target.name()) ? ARTIST : 0;
    }

    private static boolean mixed(int types) {
        return (types & ORDINARY) != 0 && (types & CHARACTER) != 0;
    }

    private static String conflict(String key, Target target, int types) {
        if (target == null) return null;
        if (AssistRank.reservedRating(target.name())) return "分级标签不能作为映射目标";
        if (key.startsWith("rating:") || key.equals("artist_name") || key.equals("character_name"))
            return "该特征不可关联";
        if ((types & ARTIST) != 0 && (types & (CHARACTER | ORDINARY)) != 0)
            return "画师特征不能与普通或角色特征关联到同一标签";
        return null;
    }

    /** One catalog per operation; only manual links are stored. Inference stays lazy even for large vocabularies. */
    static final class Snapshot {
        final Map<Long, Target> tags;
        final Map<String, Target> explicit;
        final Map<Long, String> search;
        final Set<String> ignoredFeatures;
        final Set<Long> ignoredTags;
        private final Map<String, Long> normalized;
        private final Map<Long, Integer> types;
        private final String revision;

        private Snapshot(Catalog catalog, Map<Long, Integer> types, String revision) {
            this.revision = revision;
            tags = Collections.unmodifiableMap(catalog.tags);
            explicit = Collections.unmodifiableMap(catalog.links);
            search = Collections.unmodifiableMap(catalog.search);
            ignoredFeatures = Collections.unmodifiableSet(catalog.ignoredFeatures);
            ignoredTags = Collections.unmodifiableSet(catalog.ignoredTags);
            normalized = catalog.normalized;
            this.types = types;
        }

        Link link(String key) {
            return new Link(explicit.get(key), tags.get(AssistRank.inferredTag(normalized, key)));
        }

        // Per-image decisions also change the ranking stamp, without changing the mapping view.
        boolean currentDefinitions(AssistStore store) {
            if (revision.equals(AssistRecommendationCache.revision(store.db()))) return true;
            Catalog now = new Catalog(store);
            return explicit.equals(now.links) && ignoredTags.equals(now.ignoredTags)
                    && ignoredFeatures.equals(now.ignoredFeatures) && tags.equals(now.tags)
                    && normalized.equals(now.normalized) && search.equals(now.search);
        }

        private int with(String key, Target target) {
            return types.getOrDefault(target.id(), baseType(target)) | kind(key);
        }

        String typeConflict(String key, Target target) {
            return target == null || target.equals(explicit.get(key)) ? null : conflict(key, target, with(key, target));
        }

        String warning(String key, Target target) {
            return target != null && !target.equals(explicit.get(key)) && mixed(with(key, target)) ? MIXED : null;
        }

        String warning(Collection<Change> changes) {
            Map<Long, Integer> destinations = new HashMap<>();
            for (Change change : changes) {
                Target target = change.after();
                if (target == null || target.equals(change.before().explicit())) continue;
                int mask = destinations.merge(target.id(), with(change.key(), target), (a, b) -> a | b);
                if (mixed(mask)) return MIXED;
            }
            return null;
        }
    }

    /** Mutable only during a single worker invocation. Published maps are never mutated again. */
    private static final class Catalog {
        final Map<Long, Target> tags = new LinkedHashMap<>();
        final Map<String, Target> links = new HashMap<>();
        final Map<Long, String> search;
        final Map<String, Long> normalized;
        final Set<String> ignoredFeatures = new HashSet<>();
        final Set<Long> ignoredTags = new HashSet<>();
        final Map<Long, Integer> groups = new HashMap<>();

        Catalog(AssistStore store) {
            TagDraft draft = TagDraft.load(store.library, List.of());
            normalized = AssistRank.normalizedNames(draft);
            search = draft.searchable;
            for (Models.Tag tag : draft.tags.values()) {
                Target target = new Target(tag.id, tag.name);
                tags.put(tag.id, target);
                if (baseType(target) != 0) groups.put(tag.id, ARTIST);
            }
            readGroups(store.db(), AssistRank.ARTIST_MEMBERS, ARTIST);
            readGroups(store.db(), AssistRank.CHARACTER_MEMBERS, CHARACTER);
            try (Cursor rows = store.db().rawQuery("SELECT feature,tag_id FROM assist_mapping", null)) {
                while (rows.moveToNext()) {
                    long id = rows.getLong(1);
                    Target tag = tags.get(id);
                    links.put(rows.getString(0), tag == null ? new Target(id, "已失效标签 #" + id) : tag);
                }
            }
            for (AssistStore.Ignore rule : store.ignores()) {
                if (rule.tag() > 0) ignoredTags.add(rule.tag());
                else ignoredFeatures.add(rule.feature());
            }
        }

        private void readGroups(SQLiteDatabase db, String sql, int type) {
            try (Cursor rows = db.rawQuery(sql, null)) {
                while (rows.moveToNext()) groups.merge(rows.getLong(0), type, (a, b) -> a | b);
            }
        }

        Map<Long, Integer> types() {
            var result = new HashMap<>(groups);
            links.forEach((key, target) -> result.merge(target.id(), kind(key), (a, b) -> a | b));
            return result;
        }

        Link link(String key) {
            return new Link(links.get(key), tags.get(AssistRank.inferredTag(normalized, key)));
        }
    }

    /** Request-scoped target resolver: reads tags and tag_aliases at most once per search request. */
    static final class SearchResolver {
        private final SQLiteDatabase db;
        private final boolean active;
        private final Map<String,Long> resolved=new HashMap<>();
        private Map<String,Long> inferredCatalog;

        SearchResolver(SQLiteDatabase db,android.os.CancellationSignal stop){
            this.db=db;
            try(Cursor c=db.rawQuery("SELECT EXISTS(SELECT 1 FROM assist_ignore_tags) OR EXISTS(SELECT 1 FROM autotag_excluded)",
                    null,stop)){
                this.active=c.moveToFirst()&&c.getInt(0)!=0;
            }
        }

        boolean active(){return active;}

        Map<String,Long> resolve(Set<String> keys,boolean retainCatalog,android.os.CancellationSignal stop){
            if(!active||keys.isEmpty())return Collections.emptyMap();
            List<String> missing=new ArrayList<>();
            for(String key:keys)if(!resolved.containsKey(key))missing.add(key);
            if(!missing.isEmpty()){
                Map<String,Long> explicit=new HashMap<>();
                for(int start=0;start<missing.size();start+=256){
                    if(stop!=null)stop.throwIfCanceled();
                    int end=Math.min(missing.size(),start+256);
                    String[] slice=missing.subList(start,end).toArray(new String[0]);
                    try(Cursor c=db.rawQuery("SELECT feature,tag_id FROM assist_mapping WHERE feature IN("
                            +BulkMetadataEdit.marks(slice.length)+")",slice,stop)){
                        while(c.moveToNext())explicit.put(c.getString(0),c.getLong(1));
                    }
                }
                Set<String> unmapped=new HashSet<>();
                for(String key:missing){
                    Long id=explicit.get(key);
                    if(id!=null)resolved.put(key,id);
                    else unmapped.add(key);
                }
                if(!unmapped.isEmpty()){
                    Map<String,Long> catalog=inferredCatalog;
                    if(catalog==null){
                        // Use the same name-before-alias and lowest-ID rules as AssistRank.normalizedNames.
                        Set<String> wanted=retainCatalog?null:AssistRank.lookupNames(unmapped);
                        Map<String,Long> names=new HashMap<>(),aliases=new HashMap<>();
                        for(boolean alias:new boolean[]{false,true}){
                            try(Cursor c=db.rawQuery(alias?"SELECT tag_id,alias FROM tag_aliases":"SELECT id,name FROM tags",null,stop)){
                                while(c.moveToNext()){
                                    if(stop!=null)stop.throwIfCanceled();
                                    String name=c.getString(1).toLowerCase(Locale.ROOT);
                                    if(wanted==null||wanted.contains(name))
                                        (alias?aliases:names).merge(name,c.getLong(0),Math::min);
                                }
                            }
                        }
                        aliases.putAll(names);
                        catalog=aliases;
                        if(retainCatalog)inferredCatalog=catalog;
                    }
                    for(String key:unmapped)resolved.put(key,AssistRank.inferredTag(catalog,key));
                }
            }
            Map<String,Long> result=new HashMap<>(keys.size());
            for(String key:keys){
                Long id=resolved.get(key);
                if(id!=null)result.put(key,id);
            }
            return result;
        }
    }

    /** Resolve just the requested keys. No TagDraft, model vocabulary UI or per-image query. */
    static Map<String,Long> searchTargets(SQLiteDatabase db,Set<String> keys,android.os.CancellationSignal stop){
        if(keys.isEmpty())return new HashMap<>();
        return new SearchResolver(db,stop).resolve(keys,false,stop);
    }

    private final AssistStore store;

    MappingStore(AssistStore store) { this.store = store; }

    Snapshot snapshot() {
        String revision = AssistRecommendationCache.revision(store.db());
        Catalog catalog = new Catalog(store);
        return new Snapshot(catalog, catalog.types(), revision);
    }

    Result save(List<Change> changes, String newName) {
        Map<String, Change> unique = new LinkedHashMap<>();
        for (Change change : changes) {
            if (change.key() == null || change.key().trim().isEmpty() || change.before() == null)
                throw new IllegalArgumentException("缺少特征或原关联，请刷新后重试");
            Change previous = unique.putIfAbsent(change.key(), change);
            if (previous != null && !previous.equals(change))
                throw new IllegalArgumentException("同一特征不能提交两种变更：" + change.key());
        }
        if (unique.isEmpty()) return new Result(List.of(), null, snapshot());
        SQLiteDatabase db = store.db();
        db.beginTransactionNonExclusive();
        try {
            Catalog catalog = new Catalog(store);
            var writes = new ArrayList<Change>(unique.size());
            String name = newName == null ? null : newName.trim();
            for (Change change : unique.values()) {
                if (!catalog.link(change.key()).equals(change.before()))
                    throw new IllegalStateException("关联已变化，请刷新后重新核对：" + change.key());
                Target target = change.after();
                if (name != null) {
                    if (name.isEmpty() || target == null || target.id() != 0 || !name.equals(target.name()))
                        throw new IllegalArgumentException("请核对新标签名称");
                } else if (target != null && !target.equals(catalog.tags.get(target.id()))) {
                    throw new IllegalStateException("目标标签已更名或不存在，请重新选择：" + target.name());
                }
                if (!Objects.equals(target, change.before().explicit())) writes.add(change);
            }
            Target created = name == null ? null : create(catalog, name, writes);
            // Project the whole final state before checking types, independent of input order.
            for (Change change : writes) {
                if (change.after() == null) catalog.links.remove(change.key());
                else catalog.links.put(change.key(), created != null ? created : change.after());
            }
            Map<Long, Integer> types = catalog.types();
            var undo = new ArrayList<Change>(writes.size());
            for (Change change : writes) {
                Link now = catalog.link(change.key());
                Target target = now.explicit();
                if (target != null) {
                    String error = conflict(change.key(), target, types.get(target.id()));
                    if (error != null) throw new IllegalArgumentException(error + "：" + target.name());
                }
                undo.add(new Change(change.key(), now, change.before().explicit()));
            }
            if (!writes.isEmpty()) apply(db, writes, created);
            Result result = new Result(List.copyOf(undo), created,
                    new Snapshot(catalog, types, AssistRecommendationCache.revision(db)));
            db.setTransactionSuccessful();
            return result;
        } finally {
            db.endTransaction();
        }
    }

    private Target create(Catalog catalog, String name, List<Change> changes) {
        String normalized = name.toLowerCase(Locale.ROOT);
        if (catalog.normalized.containsKey(normalized))
            throw new IllegalArgumentException("已有同名标签或别名，请选择已有标签");
        int types = AssistRank.artistPrefix(name) ? ARTIST : 0;
        for (Change change : changes) types |= kind(change.key());
        Target draft = new Target(0, name);
        String error = conflict(changes.get(0).key(), draft, types);
        if (error != null) throw new IllegalArgumentException(error);
        long id = store.library.createTag(name);
        if (id <= 0 || catalog.tags.containsKey(id)) throw new IllegalStateException("创建标签失败，请刷新重试");
        Target created = new Target(id, name);
        catalog.tags.put(id, created);
        catalog.normalized.put(normalized, id);
        catalog.search.put(id, normalized);
        if ((types & (ARTIST | CHARACTER)) != 0) {
            boolean artist = (types & ARTIST) != 0;
            TagGroups groups = new TagGroups(store.library);
            groups.add(groups.create(artist ? "画师" : "角色"), id);
            catalog.groups.put(id, artist ? ARTIST : CHARACTER);
        }
        return created;
    }

    private static void apply(SQLiteDatabase db, List<Change> writes, Target created) {
        try (SQLiteStatement add = db.compileStatement("INSERT INTO assist_mapping(feature,tag_id) VALUES(?,?)");
             SQLiteStatement move = db.compileStatement("UPDATE assist_mapping SET tag_id=? WHERE feature=? AND tag_id=?");
             SQLiteStatement remove = db.compileStatement("DELETE FROM assist_mapping WHERE feature=? AND tag_id=?")) {
            for (Change change : writes) {
                Target old = change.before().explicit(), target = created != null ? created : change.after();
                boolean saved;
                if (old == null) {
                    add.bindString(1, change.key());
                    add.bindLong(2, target.id());
                    saved = add.executeInsert() != -1;
                } else if (target != null) {
                    move.bindLong(1, target.id());
                    move.bindString(2, change.key());
                    move.bindLong(3, old.id());
                    saved = move.executeUpdateDelete() == 1;
                } else {
                    remove.bindString(1, change.key());
                    remove.bindLong(2, old.id());
                    saved = remove.executeUpdateDelete() == 1;
                }
                if (!saved) throw new IllegalStateException("关联写入失败，请刷新后重试：" + change.key());
            }
        }
    }
}
