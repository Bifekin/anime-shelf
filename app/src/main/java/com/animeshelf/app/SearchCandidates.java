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
    private final String term,pattern;
    private final SearchSpec request;
    private final int limit;
    private final List<Hit> hits=new ArrayList<>();
    private final Map<String,SmartRule.Sql> scopes=new HashMap<>();
    private Set<Category> deferred;
    private boolean pending;

    SearchCandidates(AppDatabase db,SearchSpec request,CancellationSignal signal,int limit){
        this.db=db;this.signal=signal;this.limit=limit;
        term=request.term.trim();pattern=GlobalSearch.pattern(term);
        this.request=SearchSpec.parse(request.json());
    }
    // Extend an OR dimension without weakening exclusions, parent scopes,
    // explicitly composed trees or restrictions in another dimension.
    private SmartRule.Sql scope(String dimension){
        signal.throwIfCanceled();
        boolean relax=switch(dimension){
            case "tag" -> request.filters.containsKey("any");
            case "folder" -> request.filters.keySet().stream().anyMatch(SearchCandidates::folderKey);
            case "album","origin" -> request.filters.keySet().stream().anyMatch(k->k.startsWith(dimension+":"));
            default -> false;
        };
        String key=relax?dimension:"";
        SmartRule.Sql cached=scopes.get(key);
        if(cached!=null)return cached;
        SearchSpec bounds=SearchSpec.parse(request.json());bounds.term="";
        if(relax){
            bounds.filters.keySet().removeIf(k->dimension.equals("folder")?folderKey(k):k.startsWith(dimension+":"));
            SearchDraft.normalize(bounds);
        }
        SmartRule.Sql part=bounds.active()?bounds.compile(db,signal):new SmartRule.Sql("1",List.of());
        String where=(request.legacy?GlobalSearch.live():(bounds.active()?"1=1":LibraryQuery.visibleMedia("all"))
                +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                +com.animeshelf.app.hidden.HiddenSql.notPending("m"))+" AND ("+part.where+")";
        var result=new SmartRule.Sql(where,part.args);
        scopes.put(key,result);
        return result;
    }
    static boolean folderKey(String key){return key.startsWith("folder:")||key.startsWith("nestedFolder:");}

    // Validate smart albums off the first overview pass. Complete the same
    // ranked page after the UI settles without repeating already shown hits.
    List<Hit> initialHints(Set<Category> fields){
        deferred=Set.copyOf(fields);
        return get(0,fields);
    }
    boolean hasSmartHints(){return pending;}
    List<Hit> checkedSmartHints(){
        signal.throwIfCanceled();
        if(!pending)return List.of();
        Set<String> shown=new HashSet<>();
        for(Hit hit:hits)shown.add(hit.key());
        List<Hit> visible=new SearchCandidates(db,request,signal,limit).get(3,deferred);
        visible.removeIf(hit->shown.contains(hit.key()));
        return visible;
    }
    private boolean matchesSmart(long id){
        signal.throwIfCanceled();
        try{return exists(scope("album"),AlbumRules.sql(db,id));}
        catch(IllegalArgumentException invalid){return false;}
    }
    private Cursor rows(String sql,List<String> params){
        signal.throwIfCanceled();
        return db.getReadableDatabase().rawQuery(sql,params.toArray(new String[0]),signal);
    }
    private boolean exists(SmartRule.Sql scope,SmartRule.Sql extra){
        var params=new ArrayList<>(scope.args);params.addAll(extra.args);
        try(Cursor c=rows("SELECT 1 FROM media m WHERE "+scope.where+" AND ("+extra.where+") LIMIT 1",params)){
            return c.moveToFirst();
        }
    }
    private void collect(String mode,String query,String name,String alias,List<String> params){
        var values=new ArrayList<>(params);
        values.add(term);values.add(LibraryQuery.escape(term)+"%");
        if(alias!=null)values.add(term);
        String order=" ORDER BY CASE WHEN "+name+"=? COLLATE NOCASE THEN 0 WHEN "+name+LIKE+
                " THEN 1 "+(alias==null?"":"WHEN "+alias+"=? COLLATE NOCASE THEN 2 ")+"ELSE 3 END,"+name+" COLLATE NOCASE,1";
        boolean albums=mode.equals("album");
        int offset=0,added=0;
        while(added<limit){
            int width=offset==0?limit:Math.max(32,limit),read=0;
            try(Cursor c=rows(query+order+" LIMIT "+width+" OFFSET "+offset,values)){
                while(added<limit&&c.moveToNext()){
                    signal.throwIfCanceled();read++;
                    LibraryQuery q=new LibraryQuery();q.mode=mode;
                    String label=c.getString(1),key=mode+":"+c.getString(0);
                    if(mode.equals("folder")){
                        q.folder=c.getString(0);
                        q.descendants=c.getInt(2)==0;
                        if(q.descendants){
                            key="nestedFolder:"+q.folder;
                            label+="（含子目录）";
                        }
                    }else q.id=c.getLong(0);
                    if(albums&&c.getInt(2)!=0){
                        if(deferred!=null){pending=true;continue;}
                        if(!matchesSmart(q.id))continue;
                        q.mode="smart";
                        label="智能 · "+label;
                    }
                    if(alias!=null&&!c.isNull(2))label+="（别名 "+c.getString(2)+"）";
                    hits.add(new Hit(key,label,q));added++;
                }
            }
            if(!albums||deferred!=null||read<width)break;
            offset+=read;
        }
    }
    List<Hit> get(int tab,Set<Category> fields){
        if((tab==0||tab==2)&&fields.contains(Category.TAGS)){
            var bounds=scope("tag");String scope=bounds.where;
            var p=new ArrayList<>(List.of(pattern,pattern));p.addAll(bounds.args);
            collect("tag","SELECT t.id,t.name,a.hit FROM tags t LEFT JOIN (SELECT tag_id,min(alias) hit FROM tag_aliases WHERE alias"+LIKE+
                    " GROUP BY tag_id) a ON a.tag_id=t.id WHERE (t.name"+LIKE+" OR a.hit IS NOT NULL) AND EXISTS("+
                    "SELECT 1 FROM media_tags mt JOIN media m ON m.id=mt.media_id WHERE mt.tag_id=t.id AND "+scope+")","t.name","a.hit",p);
        }
        if((tab==0||tab==3||tab==5&&request.entityOnly())&&(fields.contains(Category.ALBUMS)||fields.contains(Category.SMART_ALBUMS))){
            var bounds=scope("album");String scope=bounds.where;
            var p=new ArrayList<>(List.of(pattern));p.addAll(bounds.args);
            collect("album",SearchSpec.ALBUM_TREE+"SELECT tree.id,title,smart FROM tree WHERE title"+LIKE+
                    (fields.contains(Category.ALBUMS)?"":" AND smart=1")+(fields.contains(Category.SMART_ALBUMS)?"":" AND smart=0")+
                    " AND (smart=1 OR EXISTS(SELECT 1 FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE ai.album_id=tree.id AND "+
                    scope+"))","title",null,p);
        }
        if(tab==4&&fields.contains(Category.PATHS)){
            var bounds=scope("folder");String scope=bounds.where;
            var p=new ArrayList<>(bounds.args);p.add(pattern);
            // Enumerate distinct paths before walking their ancestors.
            collect("folder","WITH RECURSIVE dirs(vol,path,rest) AS ("+
                    "SELECT DISTINCT m.volume,'',m.folder_key||'/' FROM media m WHERE "+scope+
                    " UNION ALL SELECT vol,path||substr(rest,1,instr(rest,'/')),substr(rest,instr(rest,'/')+1)"+
                    " FROM dirs WHERE instr(rest,'/')>0), folders AS ("+
                    "SELECT vol,rtrim(path,'/') folder,MAX(rest='') direct FROM dirs WHERE path<>'' GROUP BY vol,rtrim(path,'/')) "+
                    "SELECT vol||'|'||folder,vol||' / '||folder,direct FROM folders WHERE (vol||'/'||folder)"+LIKE,"folder",null,p);
        }
        if((tab==5||tab==0&&request.entityOnly())&&fields.contains(Category.GROUPS)){
            var bounds=scope("tagGroup");String scope=bounds.where;
            var p=new ArrayList<>(List.of(pattern));p.addAll(bounds.args);
            collect("tagGroup","SELECT g.id,g.name FROM tag_groups g WHERE g.name"+LIKE+
                    " AND EXISTS(SELECT 1 FROM tag_group_items gi JOIN media_tags mt ON mt.tag_id=gi.tag_id JOIN media m ON m.id=mt.media_id WHERE gi.group_id=g.id AND "+
                    scope+")","g.name",null,p);
        }
        if(tab==5&&fields.contains(Category.STATUS)){
            var config=OriginStore.config(db.getReadableDatabase());
            if(config.enabled)for(String k:config.keys(false)){
                String label=config.label(db.context(),k);
                if(!config.disabled.contains(k)&&label.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT))
                        &&exists(scope("origin"),new SmartRule.Sql("m.id IN(SELECT media_id FROM media_origin WHERE platform_key=?)",List.of(k))))
                    hits.add(new Hit("origin:"+k,label,null));
            }
        }
        return hits;
    }
}
