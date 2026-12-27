package com.animeshelf.app;

import android.content.SharedPreferences;
import com.animeshelf.app.ShuffleSession.Options;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A local preference per entry scope. Never store a search expression, result set or draw. */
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

    static final class Store {
        private final SharedPreferences prefs;
        private final String key;
        private final ShuffleSettings initial;
        private ShuffleSettings last;

        Store(AppDatabase db,ShuffleSource source,boolean home){
            // Existing local browse preferences are cleared on library replacement.
            prefs=db.context().getSharedPreferences("browseState",0);
            key=source.preferenceKey(home);
            initial=defaults(source);
        }
        boolean hasSaved(){return prefs.contains(key);}

        ShuffleSettings load(){
            try{
                String raw=prefs.getString(key,null);
                if(raw==null)return last=initial;
                JSONObject data=new JSONObject(raw);
                var scope=new ShuffleScope(data.getString("folder"),data.getLong("album"),
                        data.getBoolean("smart"),data.getLong("tag"),data.getLong("group"));
                int rating=data.getInt("rating");
                if(rating!=0&&rating!=4&&rating!=5)throw new IllegalArgumentException("评分范围无效");
                return last=new ShuffleSettings(scope,new Options(data.getBoolean("favorites")||initial.options.favorites(),
                        rating,data.getBoolean("independent")||initial.options.independent()));
            }catch(JSONException|ClassCastException e){throw new IllegalArgumentException("请重新设置随机浏览范围",e);}
        }

        // Called only on publication. A cancelled read cannot affect the next visit.
        void save(ShuffleSession.Round round){
            var updated=of(round);
            if(updated.equals(last))return;
            var scope=updated.scope;
            var options=updated.options;
            if(updated.equals(initial))prefs.edit().remove(key).apply();
            else try{
                var data=new JSONObject().put("folder",scope.folder()).put("album",scope.album())
                        .put("smart",scope.smart()).put("tag",scope.tag()).put("group",scope.group())
                        .put("favorites",options.favorites()).put("rating",options.rating())
                        .put("independent",options.independent());
                prefs.edit().putString(key,data.toString()).apply();
            }catch(JSONException e){throw new IllegalStateException(e);}
            last=updated;
        }
    }
}
