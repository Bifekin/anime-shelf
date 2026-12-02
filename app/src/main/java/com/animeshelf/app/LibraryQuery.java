package com.animeshelf.app;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.util.*;

/** One query contract for browsing, counts, bulk selection and viewer navigation. */
public final class LibraryQuery {
    public int ratingBucket=-1;
    public String mode="filter",filter="all",text="",folder="",rule="",sort="date",volume="",grouping="day";
    public String filename="";
    public long id;
    public int namePrefixChars=1;
    public boolean descendants;
    boolean nestedFolderView;
    public boolean categoryCover=true;
    public Boolean ascending;
    public String json(){
        JSONObject o=new JSONObject();
        try{o.put("ratingBucket",ratingBucket);if(nestedFolderView)o.put("nestedFolderView",true);if(!filename.isEmpty())o.put("filename",filename);if(!categoryCover)o.put("categoryCover",false);o.put("namePrefixChars",namePrefixChars);o.put("grouping",grouping);if(ascending!=null)o.put("ascending",ascending);o.put("mode",mode).put("filter",filter).put("text",text).put("folder",folder).put("rule",rule)
                .put("id",id).put("sort",sort).put("volume",volume).put("descendants",descendants);}catch(Exception ignored){}
        return o.toString();
    }
    public static LibraryQuery parse(String s){
        LibraryQuery q=new LibraryQuery();if(s==null)return q;
        try{JSONObject o=new JSONObject(s);q.filename=o.optString("filename","");q.mode=o.optString("mode","filter");q.filter=o.optString("filter","all");
            q.namePrefixChars=Math.max(1,Math.min(8,o.optInt("namePrefixChars",1)));q.grouping=o.optString("grouping","day");q.text=o.optString("text");q.folder=o.optString("folder");q.rule=o.optString("rule");q.id=o.optLong("id");
            q.ratingBucket=o.optInt("ratingBucket",-1);q.categoryCover=o.optBoolean("categoryCover",true);q.ascending=o.has("ascending")?o.getBoolean("ascending"):null;q.sort=o.optString("sort","date");q.volume=o.optString("volume");q.descendants=o.optBoolean("descendants");q.nestedFolderView=o.optBoolean("nestedFolderView");
        }catch(Exception e){throw new IllegalArgumentException("浏览条件损坏");}return q;
    }
    SmartRule.Sql where(){return where(null);}
    SmartRule.Sql where(AppDatabase db){return where(db,false);}
    SmartRule.Sql whereForSource(boolean inheritState){return where(null,inheritState);}

    static String visibleMedia(String filter){
        if("trash".equals(filter))return "m.deleted=1";
        return "m.deleted=0 AND m.excluded="+("excluded".equals(filter)?"1":"0")
                +("offline".equals(filter)?"":" AND m.offline=0");
    }

    private SmartRule.Sql where(AppDatabase db,boolean inheritState){
        List<String> a=new ArrayList<>();
        String w;
        if("smart".equals(mode)){
            SmartRule.Sql r=db==null?SmartRule.fromJson(rule).toLibrarySql():id>0?AlbumRules.sql(db,id):AlbumRules.sql(db,SmartRule.fromJson(rule));
            w="("+r.where+")";a.addAll(r.args);
            if(!"all".equals(filter))w+=" AND "+visibleMedia(filter);
        }else if("globalSearch".equals(mode))w="m.deleted=0 AND m.excluded=0";
        else w=inheritState?"1=1":visibleMedia(filter);
        if(!volume.isEmpty()){w+=" AND m.volume=?";a.add(volume);}
        switch(mode){
            case "album":w+=" AND m.id IN(SELECT ai.media_id FROM album_items ai WHERE ai.album_id=?)";a.add(""+id);break;
            case "tag":w+=" AND m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id=?)";a.add(""+id);break;
            case "tagGroup":w+=" AND EXISTS(SELECT 1 FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id WHERE mt.media_id=m.id AND gi.group_id=?)";a.add(""+id);break;
            case "smart":break;
            case "folder":
                String path=folder;int separator=path.indexOf('|');
                if(separator>=0){w+=" AND m.volume=? COLLATE NOCASE";a.add(path.substring(0,separator));path=path.substring(separator+1);}
                if(path.isEmpty()){
                    if(!descendants)w+=" AND COALESCE(m.relative_path,'')=''";
                }else{
                    w+=" AND (m.folder_key=?";a.add(path);
                    if(descendants){w+=" OR (m.folder_key>=? AND m.folder_key<?)";a.add(path+"/");a.add(path+"0");}
                    w+=")";
                    if("未分类".equals(path))w+=" AND COALESCE(m.relative_path,'')<>''";
                }
                break;
            case "duplicates":w+=" AND "+DuplicateFiles.MATCH;if(!rule.isEmpty()){w+=" AND d.hash=?";a.add(rule);}break;
            case "similarClusters":
                if(!BuildConfig.IMAGE_SEARCH){w+=" AND 0";break;}
                w+=" AND "+AutoTagStore.LIVE+" AND "+ImageSearchIndex.INDEXED_IMAGE
                        +" AND g.leader IN(SELECT peers.leader FROM similar_image_members peers"
                        +" CROSS JOIN media m WHERE peers.run="+ImageSearchIndex.SIMILAR_RUN+" AND m.id=peers.media_id"
                        +" AND "+AutoTagStore.LIVE+" AND "+ImageSearchIndex.INDEXED_IMAGE+" GROUP BY peers.leader HAVING COUNT(*)>=2)";
                break;
            case "similarImages":
                if(!BuildConfig.IMAGE_SEARCH){w+=" AND 0";break;}
                w+=" AND m.id IN(SELECT media_id FROM similar_image_members WHERE run="+ImageSearchIndex.SIMILAR_RUN
                        +" AND leader=?) AND "+AutoTagStore.LIVE+" AND "+ImageSearchIndex.INDEXED_IMAGE;
                a.add(Long.toString(id));
                break;
            case "duplicate":w+=" AND m.hash=?";a.add(rule);break;
            case "modelRecommendations":
                AssistEngine engine=AssistEngine.byId(rule);
                if(!BuildConfig.AUTO_TAG||engine==null)w+=" AND 0";
                else w+=" AND "+AutoTagStore.LIVE+" AND "+AssistStore.cached(engine);
                break;
            case "globalSearch":
                w+=" AND m.id IN(SELECT media_id FROM global_search_media WHERE token=?)";
                a.add(rule);
                break;
            case "filter":break;
            default:throw new IllegalArgumentException("未知浏览类型");
        }
        switch(filter){
            case "favorites":w+=" AND m.favorite=1";break;
            case "videos":w+=" AND m.is_video=1";break;
            case "images":w+=" AND m.is_video=0 AND m.offline=0";break;
            case "untagged":w+=" AND NOT EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id)";break;
            case "rated":w+=" AND m.rating>0";break;
            case "pending":w+=" AND EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND j.status<>'SAVED')";break;
            case "offline":w+=" AND m.offline=1";break;
            case "large":w+=" AND m.size>=20971520";break;
        }
        String trimmedText=text==null?"":text.trim();
        boolean hasText=!trimmedText.isEmpty();
        boolean hasFilename=filename!=null&&!filename.isEmpty();
        String ftsText=db!=null&&hasText?GlobalSearch.ftsTrigramQuery(trimmedText):null;
        String ftsFile=db!=null&&hasFilename?GlobalSearch.ftsTrigramQuery(filename):null;
        boolean ftsReady=db!=null&&(ftsText!=null||ftsFile!=null)&&GlobalSearch.hasFts5(db.getReadableDatabase());
        if(hasText){
            SmartRule.Sql textFilter=textFilterSql(trimmedText,ftsReady?ftsText:null);
            w+=" AND "+textFilter.where;
            a.addAll(textFilter.args);
        }
        if(hasFilename){
            if(ftsReady&&ftsFile!=null){
                w+=" AND m.id IN(SELECT rowid FROM media_fts WHERE name MATCH ?) AND m.name LIKE ? ESCAPE '\\'";
                a.add(ftsFile);
            }else{
                w+=" AND m.name LIKE ? ESCAPE '\\'";
            }
            a.add("%"+escape(filename)+"%");
        }
        return new SmartRule.Sql(w,a);
    }

    static SmartRule.Sql textFilterSql(String trimmedText,String ftsText){
        String pattern="%"+escape(trimmedText)+"%";
        if(ftsText!=null){
            String clause="m.id IN("
                    +"SELECT f.rowid FROM media_fts f JOIN media fm ON fm.id=f.rowid"
                    +" WHERE media_fts MATCH ? AND (fm.name LIKE ? ESCAPE '\\' OR fm.relative_path LIKE ? ESCAPE '\\')"
                    +" UNION "
                    +"SELECT mt.media_id FROM media_tags mt JOIN tags t ON t.id=mt.tag_id WHERE t.name LIKE ? ESCAPE '\\'"
                    +" UNION "
                    +"SELECT mt.media_id FROM media_tags mt JOIN tag_aliases ta ON ta.tag_id=mt.tag_id WHERE ta.alias LIKE ? ESCAPE '\\'"
                    +")";
            return new SmartRule.Sql(clause,Arrays.asList(ftsText,pattern,pattern,pattern,pattern));
        }
        String clause="(m.name LIKE ? ESCAPE '\\' OR m.relative_path LIKE ? ESCAPE '\\' OR m.id IN("
                +"SELECT mt.media_id FROM media_tags mt JOIN tags t ON t.id=mt.tag_id WHERE t.name LIKE ? ESCAPE '\\'"
                +" UNION "
                +"SELECT mt.media_id FROM media_tags mt JOIN tag_aliases ta ON ta.tag_id=mt.tag_id WHERE ta.alias LIKE ? ESCAPE '\\'"
                +"))";
        return new SmartRule.Sql(clause,Arrays.asList(pattern,pattern,pattern,pattern));
    }
    String order(){
        if("duplicates".equals(mode))return "d.hash,m.sort_name COLLATE BINARY,m.id";
        if(similarClusters())return "g.leader DESC,m.id DESC";
        boolean asc=ascending!=null?ascending:Arrays.asList("name","oldest","manual").contains(sort);String direction=asc?" ASC":" DESC",expr;
        switch(sort){
            case "custom":return "COALESCE((SELECT position FROM custom_media_order co WHERE co.scope="+android.database.DatabaseUtils.sqlEscapeString(CustomOrder.scope(this))+" AND co.media_id=m.id),2147483647) ASC,m.date_modified DESC,m.id DESC";
            case "name":expr=("none".equals(grouping)?"":"substr(m.name,1,"+Math.max(1,Math.min(8,namePrefixChars))+") COLLATE NOCASE"+direction+",")+"m.sort_name COLLATE BINARY";break;
            case "size":expr="m.size";break;case "rating":expr="m.rating";break;case "modified":expr="m.date_modified";break;case "taken":expr="m.date_taken";break;
            case "takenModified":expr="CASE WHEN m.date_taken>0 THEN m.date_taken ELSE m.date_modified END";break;
            case "path":expr="m.volume COLLATE NOCASE"+direction+",m.relative_path COLLATE NOCASE"+direction+",m.sort_name COLLATE BINARY";break;
            case "manual":expr="album".equals(mode)?"(SELECT position FROM album_items WHERE album_id="+id+" AND media_id=m.id)":"m.date_modified";break;
            default:expr="m.date_modified";
        }return expr+direction+",m.id"+direction;
    }
    private boolean similarClusters(){return BuildConfig.IMAGE_SEARCH&&"similarClusters".equals(mode);}
    String from(){
        if("duplicates".equals(mode))return DuplicateFiles.FROM;
        if(similarClusters())return "media m JOIN similar_image_members g ON g.media_id=m.id AND g.run="+ImageSearchIndex.SIMILAR_RUN;
        return "media m";
    }
    String mediaColumns(){
        if("duplicates".equals(mode))return "m.*,d.hash AS duplicate_hash";
        return similarClusters()?"m.*,g.leader AS similar_leader":"m.*";
    }
    public List<Models.MediaItem> page(AppDatabase db,int offset,int size){
        SmartRule.Sql s=where(db);List<String>a=new ArrayList<>(s.args);a.add(""+size);a.add(""+offset);
        return db.rawMedia("SELECT "+mediaColumns()+" FROM "+from()+" WHERE "+s.where+" ORDER BY "+order()+" LIMIT ? OFFSET ?",a.toArray(new String[0]));
    }
    public int count(AppDatabase db){
        SmartRule.Sql s=where(db);
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM "+from()+" WHERE "+s.where,s.args.toArray(new String[0]))){c.moveToFirst();return c.getInt(0);}
    }
    public List<Long> imageIds(AppDatabase db){return ids(db,true);}
    public List<Long> ids(AppDatabase db){return ids(db,false);}
    boolean contains(AppDatabase db,long id){
        SmartRule.Sql scope=where(db);
        List<String> args=new ArrayList<>(scope.args);args.add(Long.toString(id));
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM "+from()+" WHERE ("+scope.where+") AND m.id=?",args.toArray(new String[0]))){return c.moveToFirst();}
    }
    private List<Long> ids(AppDatabase db,boolean images){
        SmartRule.Sql s=where(db);List<Long> ids=new ArrayList<>();
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT m.id FROM "+from()+" WHERE "+s.where+(images?" AND m.is_video=0":"")+" ORDER BY "+order(),s.args.toArray(new String[0]))){while(c.moveToNext())ids.add(c.getLong(0));}
        return ids;
    }
    public static String escape(String s){return s.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");}
}
