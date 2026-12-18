package com.animeshelf.app;

import android.content.Context;

public enum AssistEngine {
    HARUKA("haruka-base-b28b2297-rgb448-v1","assist_haruka_scores","haruka-tags.tsv","Haruka Base 448",90,90,98782);

    public final String id,table,vocabulary,title;
    public final int general,role,outputs;
    AssistEngine(String id,String table,String vocabulary,String title,int general,int role,int outputs){
        this.id=id;this.table=table;this.vocabulary=vocabulary;this.title=title;this.general=general;this.role=role;this.outputs=outputs;
    }
    public static AssistEngine selected(Context c){
        android.content.SharedPreferences prefs=c.getSharedPreferences("assist",0);
        AssistEngine chosen=byId(prefs.getString("model",null));
        return chosen!=null?chosen:HARUKA;
    }
    void select(Context c){c.getSharedPreferences("assist",0).edit().putString("model",id).apply();}
    String request(String value){return prefix()+value;}
    private String prefix(){return name().toLowerCase(java.util.Locale.ROOT)+":";}
    // A retired preference can fall back to the default. Never reinterpret a queued task.
    public static boolean supportsRequest(String value){
        if(value==null||value.isEmpty())return false;
        for(AssistEngine engine:values())if(value.startsWith(engine.prefix()))return true;
        return value.startsWith("selection:")||value.startsWith("{");
    }
    static AssistEngine ofRequest(String value){
        if(!supportsRequest(value))throw new IllegalArgumentException("该任务的识别模型已停用");
        for(AssistEngine engine:values())if(value.startsWith(engine.prefix()))return engine;
        return HARUKA;
    }
    static String payload(String value){
        String prefix=ofRequest(value).prefix();
        return value.startsWith(prefix)?value.substring(prefix.length()):value;
    }
    public static AssistEngine byId(String id){
        for(AssistEngine engine:values())if(engine.id.equals(id))return engine;
        return null;
    }
    boolean supportsArtists(){return true;}
    public boolean haruka(){return this==HARUKA;}
    public String shortTitle(){return switch(this){case HARUKA->"Haruka Base";};}
}
