package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.util.*;
import org.json.*;

final class SearchHistory {
    record Entry(String name,String query,boolean pinned,String id){
        Entry(String name,String query,boolean pinned){this(name,query,pinned,UUID.randomUUID().toString());}
        Entry update(String title,String json,boolean pin){return new Entry(title,json,pin,id);}
    }
    static final List<String> shortcuts=List.of("收藏","无标签","五星","未评分","已堆叠","横图");
    final List<Entry> recent=new ArrayList<>(),saved=new ArrayList<>();
    final List<String> quick=new ArrayList<>();
    private final SharedPreferences prefs;
    boolean enabled;
    SearchHistory(Context context){
        prefs=context.getSharedPreferences("search_history",0);
        enabled=prefs.getBoolean("record",true);
        migrate(prefs);
        read("recent",recent);read("saved",saved);
        for(String key:prefs.getString("quick",String.join(",",shortcuts)).split(","))
            if(shortcuts.contains(key))quick.add(key);
    }
    // Atomic mapping in the same preference file. No album is added to legacy name lookup.
    static synchronized void migrate(SharedPreferences prefs){
        if(!prefs.contains("saved")||prefs.contains("saved_v1_original"))return;
        String original=prefs.getString("saved","[]");
        List<Entry> mapped=new ArrayList<>();
        try{
            JSONArray source=new JSONArray(original);
            for(int i=0;i<source.length();i++){
                JSONObject row=source.optJSONObject(i);
                String raw=row==null?String.valueOf(source.opt(i)):row.optString("query",row.toString());
                String id=UUID.nameUUIDFromBytes((i+"|"+raw).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                try{
                    SearchSpec search=SearchSpec.parse(raw);
                    // These old predicates already selected active online media, without name expansion.
                    if(search.legacy&&search.term.trim().isEmpty()&&!search.filters.isEmpty()
                            &&search.filters.keySet().stream().allMatch(k->Set.of("favorite","type","orientation","rating",
                            "untagged","extension","minRating","maxRating","minDate","maxDate","minWidth","minHeight",
                            "minSize","maxSize","minTags","maxTags").contains(k)))search.legacy=false;
                    raw=search.json();
                }catch(RuntimeException ignored){}
                mapped.add(new Entry(row==null?"待修复":row.optString("name","待修复"),raw,row!=null&&row.optBoolean("pin"),row==null?id:row.optString("id",id)));
            }
        }catch(JSONException invalid){mapped.add(new Entry("待修复",original,false));}
        prefs.edit().putString("saved_v1_original",original).putString("saved",encode(mapped)).commit();
    }
    private void read(String key,List<Entry> rows){
        try{
            JSONArray data=new JSONArray(prefs.getString(key,"[]"));
            for(int i=0;i<data.length();i++){
                JSONObject row=data.optJSONObject(i);
                if(row==null)continue;
                String raw=row.optString("query");
                if("recent".equals(key))try{SearchSpec.parse(raw);}catch(RuntimeException damaged){continue;}
                rows.add(new Entry(row.optString("name"),raw,row.optBoolean("pin"),row.optString("id","history-"+i)));
            }
        }catch(JSONException ignored){}
    }
    static List<Long> pinnedAlbums(Context context){
        String data=context.getSharedPreferences("search_history",0).getString("albums","[]");
        List<Long> ids=new ArrayList<>();
        try{
            JSONArray rows=new JSONArray(data);
            for(int i=0;i<rows.length()&&ids.size()<12;i++)if(rows.optLong(i)>0)ids.add(rows.optLong(i));
        }catch(JSONException ignored){}
        return ids;
    }
    static void pin(Context context,long album,boolean pinned){
        List<Long> ids=pinnedAlbums(context);ids.remove(Long.valueOf(album));
        if(pinned)ids.add(0,album);
        context.getSharedPreferences("search_history",0).edit().putString("albums",
                new JSONArray(ids.subList(0,Math.min(ids.size(),12))).toString()).apply();
    }
    static JSONObject archive(Context context)throws JSONException{
        SharedPreferences prefs=context.getSharedPreferences("search_history",0);
        migrate(prefs);
        JSONObject data=new JSONObject().put("version",1);
        for(String key:List.of("saved","saved_v1_original","quick","albums"))if(prefs.contains(key))data.put(key,prefs.getString(key,""));
        return data;
    }
    static void restore(Context context,JSONObject backup)throws JSONException{
        SharedPreferences prefs=context.getSharedPreferences("search_history",0);
        SharedPreferences.Editor out=prefs.edit().remove("recent").remove("albums");
        if(backup.has("savedQueries")){
            JSONObject data=new JSONObject(backup.getString("savedQueries"));
            if(data.getInt("version")!=1)throw new JSONException("搜索备份版本不可用");
            for(String key:List.of("saved","saved_v1_original","quick","albums")){
                if(data.has(key))out.putString(key,data.getString(key));else out.remove(key);
            }
        }
        out.apply();
    }
    private static String encode(List<Entry> rows){
        JSONArray data=new JSONArray();
        for(Entry entry:rows)data.put(new JSONObject(Map.of("id",entry.id,"name",entry.name,"query",entry.query,"pin",entry.pinned)));
        return data.toString();
    }
    void persist(){
        saved.sort(Comparator.comparing(Entry::pinned).reversed());
        prefs.edit().putBoolean("record",enabled).putString("recent",encode(recent))
                .putString("saved",encode(saved)).putString("quick",String.join(",",quick)).apply();
    }
    private static String identity(String query){
        SearchSpec s=SearchSpec.parse(query);
        return s.term.trim().toLowerCase(Locale.ROOT)+"\n"+s.fields+"\n"+s.filters+"\n"+s.legacy+"|"+s.parent+"|"+s.advanced;
    }
    void record(SearchSpec s){
        if(!enabled||s.hasOcr()||HiddenPrefs.showHiddenInApp()||!s.active())return;
        String query=s.json(),key=identity(query);
        recent.removeIf(row->identity(row.query).equals(key));
        recent.add(0,new Entry(s.term.trim(),query,false));
        if(recent.size()>20)recent.subList(20,recent.size()).clear();
        persist();
    }
    void save(Entry old,String name,SearchSpec s){
        if(s.hasOcr()||HiddenPrefs.showHiddenInApp()||!s.active())return;
        saved.remove(old);
        saved.add(0,old==null?new Entry(name,s.json(),false):old.update(name,s.json(),old.pinned));
        persist();record(s);
    }
}
