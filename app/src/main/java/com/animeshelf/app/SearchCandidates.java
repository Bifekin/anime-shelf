package com.animeshelf.app;

import android.database.Cursor;
import android.os.CancellationSignal;
import java.util.*;
import static com.animeshelf.app.GlobalSearch.Category;

/** Bounded suggestions. Every entity must have a witness inside the active scope. */
final class SearchCandidates {
    record Hit(String key,String label,LibraryQuery gallery){}
    private static final String LIKE=" LIKE ? ESCAPE '\\'";
    private final AppDatabase db;
    private final CancellationSignal signal;
    private final String term,pattern,scope;
    private final List<String> args;
    private final int limit;
    private final List<Hit> hits=new ArrayList<>();
    private List<Hit> smartHints;

    // Only overview hints are split. Dedicated pickers always return the complete ranked page.
    List<Hit> initialHints(Set<Category> fields){
        smartHints=new ArrayList<>();
        return get(0,fields);
    }
    boolean hasSmartHints(){return smartHints!=null&&!smartHints.isEmpty();}
    List<Hit> checkedSmartHints(){
        List<Hit> visible=new ArrayList<>();
        for(Hit hit:smartHints)if(matchesSmart(hit.gallery().id))visible.add(hit);
        return visible;
    }
    private boolean matchesSmart(long id){
        signal.throwIfCanceled();
        try{return exists(AlbumRules.sql(db,id));}
        catch(IllegalArgumentException invalid){return false;}
    }

    SearchCandidates(AppDatabase db,SearchSpec request,CancellationSignal signal,int limit){
        this.db=db;this.signal=signal;this.limit=limit;
        term=request.term.trim();pattern=GlobalSearch.pattern(term);
        SearchSpec bounds=SearchSpec.parse(request.json());bounds.term="";
        bounds.fields.remove(Category.IMAGE_TEXT);
        SmartRule.Sql part=bounds.active()?bounds.compile(db,signal):new SmartRule.Sql("1",List.of());
        scope=(request.legacy?GlobalSearch.live():(bounds.active()?"1=1":LibraryQuery.visibleMedia("all"))
                +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                +com.animeshelf.app.hidden.HiddenSql.notPending("m"))+" AND ("+part.where+")";
        args=part.args;
    }
    private Cursor rows(String sql,List<String> params){
        signal.throwIfCanceled();
        return db.getReadableDatabase().rawQuery(sql,params.toArray(new String[0]),signal);
    }
    private boolean exists(SmartRule.Sql extra){
        var params=new ArrayList<>(args);params.addAll(extra.args);
        try(Cursor c=rows("SELECT 1 FROM media m WHERE "+scope+" AND ("+extra.where+") LIMIT 1",params)){
            return c.moveToFirst();
        }
    }
    private void collect(String mode,String query,String name,String alias,List<String> params){
        var values=new ArrayList<>(params);
        values.add(term);values.add(LibraryQuery.escape(term)+"%");
        if(alias!=null)values.add(term);
        String order=" ORDER BY CASE WHEN "+name+"=? COLLATE NOCASE THEN 0 WHEN "+name+LIKE+
                " THEN 1 "+(alias==null?"":"WHEN "+alias+"=? COLLATE NOCASE THEN 2 ")+"ELSE 3 END,"+name+" COLLATE NOCASE,1 LIMIT "+limit;
        try(Cursor c=rows(query+order,values)){
            while(c.moveToNext()){
                signal.throwIfCanceled();
                LibraryQuery q=new LibraryQuery();q.mode=mode;
                String label=c.getString(1);
                if(mode.equals("folder"))q.folder=c.getString(0);
                else q.id=c.getLong(0);
                if(mode.equals("album")&&c.getInt(2)!=0){
                    q.mode="smart";
                    label="智能 · "+label;
                    if(smartHints!=null){
                        smartHints.add(new Hit("album:"+q.id,label,q));
                        continue;
                    }
                    if(!matchesSmart(q.id))continue;
                }
                if(alias!=null&&!c.isNull(2))label+="（别名 "+c.getString(2)+"）";
                hits.add(new Hit(mode+":"+c.getString(0),label,q));
            }
        }
    }
    List<Hit> get(int tab,Set<Category> fields){
        if((tab==0||tab==2)&&fields.contains(Category.TAGS)){
            var p=new ArrayList<>(List.of(pattern,pattern));p.addAll(args);
            collect("tag","SELECT t.id,t.name,a.hit FROM tags t LEFT JOIN (SELECT tag_id,min(alias) hit FROM tag_aliases WHERE alias"+LIKE+
                    " GROUP BY tag_id) a ON a.tag_id=t.id WHERE (t.name"+LIKE+" OR a.hit IS NOT NULL) AND EXISTS("+
                    "SELECT 1 FROM media_tags mt JOIN media m ON m.id=mt.media_id WHERE mt.tag_id=t.id AND "+scope+")","t.name","a.hit",p);
        }
        if((tab==0||tab==3)&&(fields.contains(Category.ALBUMS)||fields.contains(Category.SMART_ALBUMS))){
            var p=new ArrayList<>(List.of(pattern));p.addAll(args);
            collect("album",SearchSpec.ALBUM_TREE+"SELECT tree.id,title,smart FROM tree WHERE title"+LIKE+
                    (fields.contains(Category.ALBUMS)?"":" AND smart=1")+(fields.contains(Category.SMART_ALBUMS)?"":" AND smart=0")+
                    " AND (smart=1 OR EXISTS(SELECT 1 FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE ai.album_id=tree.id AND "+
                    scope+"))","title",null,p);
        }
        if(tab==4&&fields.contains(Category.PATHS)){
            var p=new ArrayList<>(args);p.add(pattern);
            // Enumerate distinct paths before walking their ancestors.
            collect("folder","WITH RECURSIVE dirs(vol,path,rest) AS ("+
                    "SELECT DISTINCT m.volume,'',m.folder_key||'/' FROM media m WHERE "+scope+
                    " UNION ALL SELECT vol,path||substr(rest,1,instr(rest,'/')),substr(rest,instr(rest,'/')+1)"+
                    " FROM dirs WHERE instr(rest,'/')>0), folders AS ("+
                    "SELECT DISTINCT vol,rtrim(path,'/') folder FROM dirs WHERE path<>'') "+
                    "SELECT vol||'|'||folder,vol||' / '||folder FROM folders WHERE (vol||'/'||folder)"+LIKE,"folder",null,p);
        }
        if(tab==5&&fields.contains(Category.GROUPS)){
            var p=new ArrayList<>(List.of(pattern));p.addAll(args);
            collect("tagGroup","SELECT g.id,g.name FROM tag_groups g WHERE g.name"+LIKE+
                    " AND EXISTS(SELECT 1 FROM tag_group_items gi JOIN media_tags mt ON mt.tag_id=gi.tag_id JOIN media m ON m.id=mt.media_id WHERE gi.group_id=g.id AND "+
                    scope+")","g.name",null,p);
        }
        if(tab==5&&fields.contains(Category.STATUS)){
            var config=OriginStore.config(db.getReadableDatabase());
            if(config.enabled)for(String k:config.keys(false)){
                String label=config.label(db.context(),k);
                if(!config.disabled.contains(k)&&label.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT))
                        &&exists(new SmartRule.Sql("m.id IN(SELECT media_id FROM media_origin WHERE platform_key=?)",List.of(k))))
                    hits.add(new Hit("origin:"+k,label,null));
            }
        }
        return hits;
    }
}
