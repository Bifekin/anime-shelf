package com.animeshelf.app;

import android.content.Context;

enum AssistEngine {
    HARUKA("haruka-base-b28b2297-rgb448-v1","assist_haruka_scores","haruka-tags.tsv","Haruka Base 448 · 默认",90,90,98782),
    HARUKA_LARGE("haruka-large-e97dc5be-rgb448-v1","assist_haruka_large_scores","haruka-tags.tsv","Haruka Large 448 · 细节试验",90,90,98782),
    PIXAI("pixai-v1-71b78283-rgb1008-v1","assist_pixai_scores","pixai-tags.tsv","PixAI v1.0 · 角色与画师",77,179,30877);

    final String id,table,vocabulary,title;
    final int general,role,outputs;
    AssistEngine(String id,String table,String vocabulary,String title,int general,int role,int outputs){
        this.id=id;this.table=table;this.vocabulary=vocabulary;this.title=title;this.general=general;this.role=role;this.outputs=outputs;
    }
    static AssistEngine selected(Context c){
        android.content.SharedPreferences prefs=c.getSharedPreferences("assist",0);
        AssistEngine chosen=byId(prefs.getString("model",null));
        return chosen!=null?chosen:HARUKA;
    }
    void select(Context c){c.getSharedPreferences("assist",0).edit().putString("model",id).apply();}
    String request(String value){return prefix()+value;}
    private String prefix(){return name().toLowerCase(java.util.Locale.ROOT)+":";}
    static AssistEngine ofRequest(String value){
        for(AssistEngine engine:values())if(value.startsWith(engine.prefix()))return engine;
        return HARUKA;
    }
    static String payload(String value){AssistEngine engine=ofRequest(value);return value.startsWith(engine.prefix())?value.substring(engine.prefix().length()):value;}
    static AssistEngine byId(String id){
        for(AssistEngine engine:values())if(engine.id.equals(id))return engine;
        return null;
    }
    boolean supportsArtists(){return true;}
    boolean haruka(){return this==HARUKA||this==HARUKA_LARGE;}
    String shortTitle(){return switch(this){case PIXAI->"PixAI";case HARUKA->"Haruka Base";case HARUKA_LARGE->"Haruka Large";};}
}
