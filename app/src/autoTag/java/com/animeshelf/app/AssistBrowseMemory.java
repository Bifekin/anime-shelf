package com.animeshelf.app;

import android.os.Bundle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Small per-activity bookmarks. No holders, candidate lists, draft tokens or image records. */
final class AssistBrowseMemory {
    private String selection;
    private String term="";
    private Page normal=new Page();
    private Page search=new Page();
    final Set<String> collapsed=new HashSet<>();

    static final class Point {
        String key,section;
        int ordinal,offset,rowHeight;

        void put(String key,String section,int ordinal,int offset,int rowHeight){
            this.key=key;
            this.section=section;
            this.ordinal=ordinal;
            this.offset=offset;
            this.rowHeight=rowHeight;
        }

        Bundle save(){
            Bundle b=new Bundle();
            b.putString("key",key);
            b.putString("group",section);
            b.putInt("ordinal",ordinal);
            b.putInt("offset",offset);
            b.putInt("height",rowHeight);
            return b;
        }

        void restore(Bundle b){
            if(b!=null)put(b.getString("key"),b.getString("group"),b.getInt("ordinal"),
                    b.getInt("offset"),b.getInt("height"));
        }
    }

    static final class Page {
        final Point current=new Point();
        final Map<String,Point> groups=new HashMap<>();

        void clear(){
            current.key=null;
            groups.clear();
        }

        Bundle save(){
            Bundle out=new Bundle();
            if(current.key!=null)out.putBundle("current",current.save());
            for(var entry:groups.entrySet())out.putBundle(entry.getKey(),entry.getValue().save());
            return out;
        }

        void restore(Bundle b){
            clear();
            if(b==null)return;
            for(String key:b.keySet()){
                if("current".equals(key))current.restore(b.getBundle(key));
                else {
                    Point point=new Point();
                    point.restore(b.getBundle(key));
                    groups.put(key,point);
                }
            }
        }
    }

    void bind(String scope){
        if(!scope.equals(selection)){
            normal=new Page();
            search=new Page();
            collapsed.clear();
            term="";
            selection=scope;
        }
    }

    Page forQuery(String query){
        if(!query.equals(term)){
            // A previous async diff can still be visible and receiving scroll events.
            search=new Page();
            collapsed.clear();
            term=query;
        }
        return query.isEmpty()?normal:search;
    }

    Bundle save(){
        Bundle b=new Bundle();
        b.putString("scope",selection);
        b.putString("term",term);
        b.putBundle("normal",normal.save());
        b.putBundle("search",search.save());
        b.putStringArrayList("collapsed",new ArrayList<>(collapsed));
        return b;
    }

    void restore(Bundle b){
        if(b==null)return;
        selection=b.getString("scope");
        term=b.getString("term","");
        normal.restore(b.getBundle("normal"));
        search.restore(b.getBundle("search"));
        var saved=b.getStringArrayList("collapsed");
        collapsed.clear();
        if(saved!=null)collapsed.addAll(saved);
    }
}
