package com.animeshelf.app;

import android.content.Context;

enum AssistEngine {
    WD("wd-vit-v3-35f23693-bgr448-v1","assist_scores","wd-tags.tsv","WD ViT v3 · 标准",112,217,10861),
    PIXAI("pixai-v1-71b78283-rgb1008-v1","assist_pixai_scores","pixai-tags.tsv","PixAI v1.0 · 角色与画师",77,179,30877),
    HARUKA("haruka-base-b28b2297-rgb448-v1","assist_haruka_scores","haruka-tags.tsv","Haruka Base 448 · 推荐",90,90,98782);

    final String id,table,vocabulary,title;
    final int general,role,outputs;
    AssistEngine(String id,String table,String vocabulary,String title,int general,int role,int outputs){
        this.id=id;this.table=table;this.vocabulary=vocabulary;this.title=title;this.general=general;this.role=role;this.outputs=outputs;
    }
    static AssistEngine selected(Context c){
        android.content.SharedPreferences prefs=c.getSharedPreferences("assist",0);
        AssistEngine chosen=byId(prefs.getString("model",null));
        return chosen!=null?chosen:prefs.contains("pixai")?(prefs.getBoolean("pixai",false)?PIXAI:WD):HARUKA;
    }
    void select(Context c){c.getSharedPreferences("assist",0).edit().putString("model",id).apply();}
    String request(String value){return this==WD?value:prefix()+value;}
    private String prefix(){return name().toLowerCase(java.util.Locale.ROOT)+":";}
    static AssistEngine ofRequest(String value){
        for(AssistEngine engine:values())if(engine!=WD&&value.startsWith(engine.prefix()))return engine;
        return WD;
    }
    static String payload(String value){AssistEngine engine=ofRequest(value);return engine==WD?value:value.substring(engine.prefix().length());}
    static AssistEngine byId(String id){
        for(AssistEngine engine:values())if(engine.id.equals(id))return engine;
        return null;
    }
    boolean supportsArtists(){return this!=WD;}
    String shortTitle(){return switch(this){case WD->"WD ViT v3";case PIXAI->"PixAI";case HARUKA->"Haruka";};}
}
