package com.animeshelf.app;

import android.content.SharedPreferences;
import com.animeshelf.app.ShuffleSession.Options;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Entry settings are independent of the user's regular gallery sorting and browsing history. */
record ShuffleSettings(ShuffleScope scope,Options options) {
    private static String ruleKey(LibraryQuery q){
        if(q.id>0&&"smart".equals(q.mode))return "";
        if(!"globalSearch".equals(q.mode)||!q.rule.startsWith("live:"))return q.rule;
        var search=SearchSpec.parse(q.rule.substring(5));
        new SearchSpec().view().apply(search);
        if(!search.advanced.isEmpty()){
            var tree=SmartRule.fromJson(search.advanced);
            tree.view=null;
            search.advanced=tree.toJson();
        }
        return "live:"+search.json();
    }

    static String key(LibraryQuery q,boolean home){
        if(home)return "shuffle.home";
        // A rename or sort change does not change an entry. Frozen searches keep
        // their own token, while live searches use the actual query definition.
        var identity=new JSONArray().put(q.mode).put(q.filter).put(q.id).put(q.matchedStack)
                .put(q.volume).put(q.folder).put(q.descendants).put(q.text).put(q.filename)
                .put(q.ratingBucket).put(ruleKey(q));
        return "shuffle."+UUID.nameUUIDFromBytes(identity.toString().getBytes(StandardCharsets.UTF_8));
    }

    static ShuffleSettings defaults(ShuffleSource source){
        return new ShuffleSettings(ShuffleScope.NONE,new Options(source.favoritesOnly(),0,source.stackOnly()));
    }

    static ShuffleSettings of(ShuffleSession.Round round){
        return new ShuffleSettings(round.source().limits,round.options());
    }

    record Resume(ShuffleSession.Round round,ShuffleGridWindow.Anchor anchor,
                  ShuffleGridWindow.Expansion expansion,ShuffleGridWindow.Anchor parent) {}

    static final class Damaged extends IllegalStateException {
        final ShuffleSession.Round base;
        Damaged(ShuffleSession.Round base) {
            super("上次顺序无法恢复");
            this.base=base;
        }
    }

    private static final String LEGACY_EPOCH="shuffleEpoch";
    // rc.2 stored settings without a catalog identity. Bind once, including
    // just before a portable restore commits its new database epoch.
    static void bindLegacy(AppDatabase db){
        var prefs=db.context().getSharedPreferences("browseState",0);
        if(!prefs.contains(LEGACY_EPOCH)&&prefs.getAll().keySet().stream().anyMatch(k->k.startsWith("shuffle.")))
            prefs.edit().putLong(LEGACY_EPOCH,db.fileEpoch()).commit();
    }

    static void libraryReplaced(AppDatabase db){ShuffleRoundStore.libraryReplaced(db);}

    boolean sameFilter(ShuffleSettings other){
        if(!options.equals(other.options))return false;
        var rhs=other.scope;
        return scope.folders().equals(rhs.folders())&&(scope.folders().isEmpty()||scope.children()==rhs.children())
                &&scope.albums().equals(rhs.albums())&&scope.tags().equals(rhs.tags())&&scope.groups().equals(rhs.groups());
    }

    String encoded(){
        try{
            var albums=new JSONArray();
            for(var entry:scope.albums().entrySet())
                albums.put(new JSONArray().put(entry.getKey()).put(entry.getValue()));
            return new JSONObject().put("v",2).put("folders",new JSONArray(scope.folders()))
                    .put("children",scope.children()).put("albums",albums)
                    .put("tags",new JSONArray(scope.tags())).put("groups",new JSONArray(scope.groups()))
                    .put("favorites",options.favorites()).put("ratings",options.rating())
                    .put("independent",options.independent()).toString();
        }catch(JSONException e){throw new IllegalStateException(e);}
    }

    private static JSONArray list(JSONObject data,String key)throws JSONException{
        var values=data.getJSONArray(key);
        if(values.length()>ShuffleScope.LIMIT)throw new JSONException("范围过长");
        return values;
    }

    private static long id(JSONArray values,int index)throws JSONException{
        Object raw=values.get(index);
        if(!(raw instanceof Integer||raw instanceof Long))throw new JSONException("标识无效");
        return ((Number)raw).longValue();
    }

    private static Set<Long> ids(JSONArray values)throws JSONException{
        var out=new LinkedHashSet<Long>();
        for(int i=0;i<values.length();i++)out.add(id(values,i));
        return out;
    }

    private static ShuffleScope readScope(JSONObject data)throws JSONException{
        var paths=list(data,"folders");
        var folders=new LinkedHashSet<String>();
        for(int i=0;i<paths.length();i++)folders.add(paths.getString(i));
        var entries=list(data,"albums");
        var albums=new LinkedHashMap<Long,Boolean>();
        for(int i=0;i<entries.length();i++){
            var pair=entries.getJSONArray(i);
            if(pair.length()!=2||albums.put(id(pair,0),pair.getBoolean(1))!=null)
                throw new JSONException("相册范围无效");
        }
        return new ShuffleScope(folders,data.getBoolean("children"),albums,
                ids(list(data,"tags")),ids(list(data,"groups")));
    }

    static ShuffleSettings decode(String raw,ShuffleSettings initial){
        if(raw==null)return initial;
        try{
            var data=new JSONObject(raw);
            final ShuffleScope scope;
            final int mask;
            // Keep the raw rc.4 string intact for the order checksum. Only the in-memory model changes.
            if(!data.has("v")){
                scope=new ShuffleScope(data.getString("folder"),data.getLong("album"),data.getBoolean("smart"),
                        data.getLong("tag"),data.getLong("group"));
                mask=ShuffleRatings.fromLegacy(data.getInt("rating"));
            }else{
                if(!Integer.valueOf(2).equals(data.get("v"))||!(data.get("ratings") instanceof Integer))
                    throw new JSONException("无效的随机浏览条件");
                scope=readScope(data);
                mask=ShuffleRatings.normalize(data.getInt("ratings"));
            }
            return new ShuffleSettings(scope,new Options(data.getBoolean("favorites")||initial.options.favorites(),
                    mask,data.getBoolean("independent")||initial.options.independent()));
        }catch(JSONException e){throw new IllegalArgumentException("请重新设置随机浏览范围",e);}
    }

    static final class Store {
        private final ShuffleRoundStore disk;
        private final SharedPreferences prefs;
        private final ShuffleSettings initial;
        // Only valid for this restore. A missing reference can be repaired without
        // loading settings again or losing the rating and stack mode.
        private Options restoredOptions;
        Options restoredOptions(){return restoredOptions!=null?restoredOptions:initial.options();}
        private volatile boolean saved;
        private ShuffleRoundStore.Position lastPosition;
        private ShuffleOrder lastOrder;

        Store(AppDatabase db,ShuffleSource source,boolean home){
            prefs=db.context().getSharedPreferences("browseState",0);
            initial=defaults(source);
            disk=new ShuffleRoundStore(db,source,home);
        }
        boolean hasSaved(){return saved;}

        private String legacy(){
            if(!prefs.contains(disk.key))return null;
            saved=true;
            bindLegacy(disk.db);
            try{
                if(prefs.getLong(LEGACY_EPOCH,-1)!=disk.epoch)
                    throw new IllegalArgumentException("原图库已更换");
                return prefs.getString(disk.key,null);
            }catch(ClassCastException e){throw new IllegalArgumentException("请重新设置随机浏览范围",e);}
        }

        ShuffleSettings load(){
            var cfg=disk.settings();
            return decode(cfg==null?legacy():cfg,initial);
        }

        // Called on the grid worker before any image is bound. Scan current
        // eligibility once on cold entry; never use the record as a permission.
        Resume restore(ShuffleSession.Round before,android.os.CancellationSignal signal){
            signal.throwIfCanceled();
            restoredOptions=null;
            saved=true;
            var entry=disk.read(signal);
            saved=entry.settings()!=null;
            var options=decode(saved?entry.settings():legacy(),initial);
            restoredOptions=options.options;
            saved=!initial.equals(options);
            var reader=before.source().scoped(options.scope);
            var base=new ShuffleSession.Round(reader,null,options.options);
            if(entry.damaged()){
                // A removed source or missing tag takes precedence over a bad
                // order. A valid scope must still have its labels on the reset UI.
                reader.describe(signal);
                throw new Damaged(base);
            }
            var cursor=entry.position();
            var order=entry.order();
            if(order==null)return cursor.resume(base);
            var live=reader.read(options.options.favorites(),options.options.rating(),signal);
            int at=order.position(cursor.anchor().member());
            if(at<0)at=cursor.anchor().position();
            if(!order.survives(live,signal::throwIfCanceled)){
                order=order.reconcile(live.ids(),live.stacks(),at,signal::throwIfCanceled);
                order.indexPositions(signal::throwIfCanceled);
                cursor=cursor.rebase(order);
            }
            return cursor.resume(new ShuffleSession.Round(reader,order,options.options));
        }

        void remember(ShuffleSession.Round round,ShuffleRoundStore.Position cursor,int at,long member){
            var order=round.order();
            if(order==null||order==lastOrder&&cursor.equals(lastPosition)&&at<0)return;
            saved=!initial.equals(of(round));
            lastOrder=order;
            lastPosition=cursor;
            disk.offer(round,cursor,at,member);
        }

        void save(ShuffleSession.Round round){
            remember(round,ShuffleRoundStore.Position.TOP,-1,0);
        }
    }
}
