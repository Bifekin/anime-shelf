package com.animeshelf.app;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class FolderPosition {
    static boolean enabled(Context c){return c.getSharedPreferences("display",0).getBoolean("rememberFolderPosition",false);}

    private static String key(String folder,boolean nested){return (nested?"nested:":"folder:")+folder;}

    static PagedGrid.Position read(Context c,String folder,boolean nested){
        if(!enabled(c))return null;
        String saved=c.getSharedPreferences("folderPositions",0).getString(key(folder,nested),null);
        if(saved==null)return null;
        try{
            JSONObject value=new JSONObject(saved);
            JSONArray ids=value.getJSONArray("ids");
            long[] nearby=new long[Math.min(17,ids.length())];
            for(int i=0;i<nearby.length;i++)nearby[i]=ids.getLong(i);
            return new PagedGrid.Position(nearby,value.getInt("index"),value.getInt("prefix"),value.getInt("offset"),
                    value.optLong("stack"),value.optInt("height"));
        }catch(JSONException ignored){return null;}
    }

    static void save(Context c,String folder,boolean nested,PagedGrid.Position position){
        if(position==null||!enabled(c))return;
        JSONObject value=new JSONObject();
        try{
            JSONArray ids=new JSONArray();
            for(long id:position.ids())ids.put(id);
            value.put("ids",ids);
            value.put("index",position.index());
            value.put("prefix",position.prefix());
            value.put("offset",position.offset());
            value.put("height",position.height());
            value.put("stack",position.stack());
            c.getSharedPreferences("folderPositions",0).edit().putString(key(folder,nested),value.toString()).apply();
        }catch(JSONException ignored){}
    }
}
