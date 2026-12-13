package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.util.*;
import org.json.*;

final class SearchHistory {
    record Entry(String name,String query,boolean pinned){}
    static final List<String> shortcuts=List.of("收藏","无标签","五星","未评分","已堆叠","横图");
    final List<Entry> recent=new ArrayList<>(),saved=new ArrayList<>();
    final List<String> quick=new ArrayList<>();
    private final SharedPreferences prefs;
    boolean enabled;
    SearchHistory(Context context){
        prefs=context.getSharedPreferences("search_history",0);
        enabled=prefs.getBoolean("record",true);
        read("recent",recent);read("saved",saved);
        for(String key:prefs.getString("quick",String.join(",",shortcuts)).split(","))
            if(shortcuts.contains(key))quick.add(key);
    }
    private void read(String key,List<Entry> rows){
        try{
            JSONArray data=new JSONArray(prefs.getString(key,"[]"));
            for(int i=0;i<data.length();i++){
                JSONObject row=data.getJSONObject(i);
                rows.add(new Entry(row.getString("name"),row.getString("query"),row.optBoolean("pin")));
            }
        }catch(JSONException ignored){rows.clear();}
    }
    private static String encode(List<Entry> rows){
        JSONArray data=new JSONArray();
        for(Entry entry:rows)data.put(new JSONObject(Map.of("name",entry.name,"query",entry.query,"pin",entry.pinned)));
        return data.toString();
    }
    void persist(){
        saved.sort(Comparator.comparing(Entry::pinned).reversed());
        prefs.edit().putBoolean("record",enabled).putString("recent",encode(recent))
                .putString("saved",encode(saved)).putString("quick",String.join(",",quick)).apply();
    }
    private static String identity(String query){
        SearchSpec s=SearchSpec.parse(query);
        return s.term.trim().toLowerCase(Locale.ROOT)+"\n"+s.fields+"\n"+s.filters;
    }
    void record(SearchSpec s){
        if(!enabled||HiddenPrefs.showHiddenInApp()||!s.active())return;
        String query=s.json(),key=identity(query);
        recent.removeIf(row->identity(row.query).equals(key));
        recent.add(0,new Entry(s.term.trim(),query,false));
        if(recent.size()>20)recent.subList(20,recent.size()).clear();
        persist();
    }
    void save(Entry old,String name,SearchSpec s){
        if(HiddenPrefs.showHiddenInApp()||!s.active())return;
        saved.remove(old);
        saved.add(0,new Entry(name,s.json(),old!=null&&old.pinned));
        persist();record(s);
    }
}