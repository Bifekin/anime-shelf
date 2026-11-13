package com.animeshelf.app;

import android.content.Context;

enum AssistEngine {
    WD("wd-vit-v3-35f23693-bgr448-v1","assist_scores","wd-tags.tsv","WD ViT v3 · 标准",112,217,10861),
    PIXAI("pixai-v1-71b78283-rgb1008-v1","assist_pixai_scores","pixai-tags.tsv","PixAI v1.0 · 角色与画师",77,179,30877);

    final String id,table,vocabulary,title;
    final int general,role,outputs;
    AssistEngine(String id,String table,String vocabulary,String title,int general,int role,int outputs){
        this.id=id;this.table=table;this.vocabulary=vocabulary;this.title=title;this.general=general;this.role=role;this.outputs=outputs;
    }
    static AssistEngine selected(Context c){return c.getSharedPreferences("assist",0).getBoolean("pixai",false)?PIXAI:WD;}
    void select(Context c){c.getSharedPreferences("assist",0).edit().putBoolean("pixai",this==PIXAI).apply();}
    String request(String value){return this==PIXAI?"pixai:"+value:value;}
    static AssistEngine ofRequest(String value){return value.startsWith("pixai:")?PIXAI:WD;}
    static String payload(String value){return ofRequest(value)==PIXAI?value.substring(6):value;}
    static AssistEngine byId(String id){
        for(AssistEngine engine:values())if(engine.id.equals(id))return engine;
        return null;
    }
    String shortTitle(){return this==WD?"WD ViT v3":"PixAI";}
}
