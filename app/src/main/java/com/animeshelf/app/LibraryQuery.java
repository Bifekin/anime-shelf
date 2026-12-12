package com.animeshelf.app;
import android.database.Cursor;
import com.animeshelf.app.hidden.HiddenSql;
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
    public boolean foldStacks, onlyPendingSimilar;
    public Boolean ascending;
    public String json(){
        JSONObject o=new JSONObject();
        try{o.put("ratingBucket",ratingBucket);if(nestedFolderView)o.put("nestedFolderView",true);if(foldStacks)o.put("foldStacks",true);if(onlyPendingSimilar)o.put("onlyPendingSimilar",true);if(!filename.isEmpty())o.put("filename",filename);if(!categoryCover)o.put("categoryCover",false);o.put("namePrefixChars",namePrefixChars);o.put("grouping",grouping);if(ascending!=null)o.put("ascending",ascending);o.put("mode",mode).put("filter",filter).put("text",text).put("folder",folder).put("rule",rule)
                .put("id",id).put("sort",sort).put("volume",volume).put("descendants",descendants);}catch(Exception ignored){}
        return o.toString();
    }
    public static LibraryQuery parse(String s){
        LibraryQuery q=new LibraryQuery();if(s==null)return q;
        try{JSONObject o=new JSONObject(s);q.filename=o.optString("filename","");q.mode=o.optString("mode","filter");q.filter=o.optString("filter","all");
            q.namePrefixChars=Math.max(1,Math.min(8,o.optInt("namePrefixChars",1)));q.grouping=o.optString("grouping","day");q.text=o.optString("text");q.folder=o.optString("folder");q.rule=o.optString("rule");q.id=o.optLong("id");
            q.ratingBucket=o.optInt("ratingBucket",-1);q.categoryCover=o.optBoolean("categoryCover",true);q.ascending=o.has("ascending")?o.getBoolean("ascending"):null;q.sort=o.optString("sort","date");q.volume=o.optString("volume");q.descendants=o.optBoolean("descendants");q.nestedFolderView=o.optBoolean("nestedFolderView");q.foldStacks=o.optBoolean("foldStacks");q.onlyPendingSimilar=o.optBoolean("onlyPendingSimilar");
        }catch(Exception e){throw new IllegalArgumentException("浏览条件损坏");}return q;
    }
    public static LibraryQuery forMediaIds(AppDatabase db,Collection<Long> ids){
        return GlobalSearch.snapshotIds(db,ids);
    }
    SmartRule.Sql where(){return where(null);}
    SmartRule.Sql where(AppDatabase db){return where(db,false,false);}
    SmartRule.Sql whereForSource(boolean inheritState){return where(null,inheritState,true);}

    private static final Set<String> FLAT_FILTERS = Set.of("trash","offline","pending","videos");
    private static final Set<String> STACK_MODES = Set.of("filter","folder","album","smart","tag","tagGroup","globalSearch");
    private static final String CARD_ORDER = "(m.id=own.cover_media_id) DESC,(m.date_modified<=0),m.date_modified,m.id";

    boolean canFoldStacks() {
        return !FLAT_FILTERS.contains(filter) && STACK_MODES.contains(mode);
    }

    boolean folds(AppDatabase db) {
        return foldStacks && canFoldStacks() && StackRepository.hasStacks(db);
    }

    SmartRule.Sql browseWhere(AppDatabase db) {
        SmartRule.Sql scope = where(db);
        if (!folds(db)) return scope;
        // Build the representative set once, not once per outer media row. Keep the
        // inner loop on the stack's indexed members even for a large album IN list.
        String memberScope = repeatedScope(scope);
        String representative = "SELECT m.id FROM media_stack_items si CROSS JOIN media m ON m.id=si.media_id"
                + " JOIN media_stacks own ON own.id=si.stack_id WHERE si.stack_id=s.id AND m.deleted=0 AND m.offline=0 AND ("
                + memberScope + ") ORDER BY " + CARD_ORDER + " LIMIT 1";
        // Keep a narrow album, folder, tag or search independent of unrelated stacks.
        boolean wholeLibrary = "filter".equals(mode) && "all".equals(filter) && volume.isEmpty()
                && (text == null || text.trim().isEmpty()) && (filename == null || filename.isEmpty());
        String candidates = wholeLibrary ? "media_stacks" : "(SELECT DISTINCT m.stack_id AS id FROM media m"
                + " WHERE m.stack_id>0 AND m.deleted=0 AND m.offline=0 AND (" + memberScope + "))";
        String group = "SELECT (" + representative + ") FROM " + candidates + " s";
        return new SmartRule.Sql("(" + scope.where + ") AND (m.stack_id=0 OR m.deleted<>0 OR m.offline<>0"
                + " OR EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)"
                + " OR m.id IN (" + group + "))", scope.args);
    }

    // The scope is always the first bound predicate. Reuse its slots so a valid
    // 900-value smart rule still fits older SQLite builds when folded.
    private static final java.util.regex.Pattern SQL_TOKENS = java.util.regex.Pattern.compile("'(?:''|[^'])*'|\\?");

    private static String repeatedScope(SmartRule.Sql scope) {
        if (scope.args.isEmpty()) return scope.where;
        java.util.regex.Matcher tokens = SQL_TOKENS.matcher(scope.where);
        StringBuffer result = new StringBuffer();
        int slot = 0;
        while (tokens.find()) {
            if (tokens.group().charAt(0) == '?') tokens.appendReplacement(result, "?" + (++slot));
        }
        return tokens.appendTail(result).toString();
    }

    // The scroll index needs both the representative and the badge count. Stream
    // just the scoped members once, retaining one entry per multi-image stack.
    static Map<Long, StackSelection.Card> stackCards(AppDatabase db, SmartRule.Sql scope) {
        Map<Long, StackSelection.Card> cards = new HashMap<>();
        String sql = "SELECT m.stack_id,m.id FROM media m JOIN media_stacks own ON own.id=m.stack_id"
                + " WHERE m.stack_id>0 AND m.deleted=0 AND m.offline=0 AND (" + scope.where + ")"
                + " AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)"
                + " ORDER BY m.stack_id," + CARD_ORDER;
        try (Cursor rows = db.getReadableDatabase().rawQuery(sql, scope.args.toArray(new String[0]))) {
            long last = 0, cover = 0;
            int count = 0;
            while (rows.moveToNext()) {
                long stack = rows.getLong(0);
                if (stack != last) {
                    if (count > 1) cards.put(cover, new StackSelection.Card(last, count));
                    last = stack;
                    cover = rows.getLong(1);
                    count = 0;
                }
                count++;
            }
            if (count > 1) cards.put(cover, new StackSelection.Card(last, count));
        }
        return cards;
    }

    Map<Long, Integer> stackCounts(AppDatabase db, Collection<Long> stacks) {
        if (!foldStacks || !canFoldStacks() || (stacks != null && stacks.isEmpty())) return Map.of();
        SmartRule.Sql scope = where(db);
        List<String> args = new ArrayList<>(scope.args);
        String ids = "";
        if (stacks != null) {
            ids = " AND m.stack_id IN (" + StackRepository.marks(stacks.size()) + ")";
            args.addAll(List.of(StackRepository.args(stacks)));
        }
        Map<Long, Integer> counts = new HashMap<>();
        try (Cursor rows = db.getReadableDatabase().rawQuery("SELECT m.stack_id,COUNT(*) FROM media m"
                + " WHERE m.stack_id>0 AND m.deleted=0 AND m.offline=0 AND (" + scope.where + ")" + ids
                + " AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)"
                + " GROUP BY m.stack_id HAVING COUNT(*)>1", args.toArray(new String[0]))) {
            while (rows.moveToNext()) counts.put(rows.getLong(0), rows.getInt(1));
        }
        return counts;
    }

    List<Models.MediaItem> browseRows(AppDatabase db, String sql, List<String> args) {
        List<Models.MediaItem> images = db.rawMedia(sql, args.toArray(new String[0]));
        if (!foldStacks || !canFoldStacks()) return images;
        List<Long> stacks = new ArrayList<>(new LinkedHashSet<>(images.stream().filter(m -> m.stackId > 0
                && !m.offline).map(m -> m.stackId).collect(java.util.stream.Collectors.toList())));
        if (stacks.isEmpty()) return images;
        int size = Math.min(400, Math.max(1, 999 - where(db).args.size()));
        Map<Long, Integer> counts = new HashMap<>();
        for (int offset = 0; offset < stacks.size(); offset += size)
            counts.putAll(stackCounts(db, stacks.subList(offset, Math.min(stacks.size(), offset + size))));
        for (Models.MediaItem item : images)
            if (!item.offline) item.stackVisibleCount = counts.getOrDefault(item.stackId, 1);
        return images;
    }

    static String visibleMedia(String filter){
        if("trash".equals(filter))return "m.deleted=1";
        if("hidden".equals(filter))return "m.deleted=0 AND m.offline=0";
        return "m.deleted=0 AND m.excluded="+("excluded".equals(filter)?"1":"0")
                +("offline".equals(filter)?"":" AND m.offline=0");
    }

    private SmartRule.Sql where(AppDatabase db,boolean inheritState,boolean compilingSource){
        List<String> a=new ArrayList<>();
        String w;
        if("smart".equals(mode)){
            SmartRule.Sql r=db==null?SmartRule.fromJson(rule).toLibrarySql():id>0?AlbumRules.sql(db,id):AlbumRules.sql(db,SmartRule.fromJson(rule));
            w="("+r.where+")";a.addAll(r.args);
            if(!"all".equals(filter))w+=" AND "+visibleMedia(filter);
        }else if("globalSearch".equals(mode))w="m.deleted=0 AND m.excluded=0";
        else w=inheritState?"1=1":visibleMedia(filter);
        if ("hidden".equals(filter)) w+=" AND m.hidden=1";
        if (!compilingSource) {
            // The dedicated hidden-media view always opens. Smart albums follow the global toggle.
            if (!"hidden".equals(filter) || "smart".equals(mode)) w+=HiddenSql.visibilityClause("m","all");
            w+=HiddenSql.notPending("m");
        }
        if(!volume.isEmpty()){w+=" AND m.volume=?";a.add(volume);}
        switch(mode){
            case "stack":w+=" AND m.stack_id>0 AND m.stack_id=?";a.add(Long.toString(id));break;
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
            case "duplicates":w+=" AND "+DuplicateFiles.match();if(!rule.isEmpty()){w+=" AND d.hash=?";a.add(rule);}break;
            case "similarClusters":
                if(!BuildConfig.IMAGE_SEARCH){w+=" AND 0";break;}
                w+=" AND "+SimilarReview.eligible(filter);
                if(onlyPendingSimilar)w+=" AND clusters.pending=1";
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
            case "untagged":w+=" AND m.tag_count=0";break;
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
            SmartRule.Sql textFilter=textFilterSql(db,trimmedText,ftsReady?ftsText:null);
            w+=" AND "+textFilter.where;
            a.addAll(textFilter.args);
        }
        if(hasFilename){
            if(ftsReady&&ftsFile!=null){
                w+=" AND m.id IN(SELECT rowid FROM media_fts WHERE name MATCH ?) AND m.name LIKE ? ESCAPE '\\'";
                a.add(ftsFile);
            }else{
                String fileBigram=db!=null?GlobalSearch.cjkBigramQuery(filename):null;
                if(fileBigram!=null&&GlobalSearch.ensureBigramsSynced(db)){
                    w+=" AND m.id IN(SELECT media_id FROM media_bigrams WHERE gram=?) AND m.name LIKE ? ESCAPE '\\'";
                    a.add(fileBigram);
                }else{
                    w+=" AND m.name LIKE ? ESCAPE '\\'";
                }
            }
            a.add("%"+escape(filename)+"%");
        }
        return new SmartRule.Sql(w,a);
    }

    static SmartRule.Sql textFilterSql(String trimmedText,String ftsText){
        return textFilterSql(null,trimmedText,ftsText);
    }

    private static SmartRule.Sql textFilterSql(AppDatabase db,String trimmedText,String ftsText){
        String pattern="%"+escape(trimmedText)+"%";
        String tagClause=null;
        List<String> tagArgs=Collections.emptyList();
        if(db!=null){
            long[] matchedTags=TagSearchIndex.matchingTagIds(db.getReadableDatabase(),trimmedText);
            if(matchedTags.length==0){
                tagClause="";
            }else if(matchedTags.length<=200){
                StringBuilder sb=new StringBuilder("SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id IN(");
                for(int i=0;i<matchedTags.length;i++){
                    if(i>0)sb.append(',');
                    sb.append(matchedTags[i]);
                }
                sb.append(')');
                tagClause=sb.toString();
            }
        }
        if(tagClause==null){
            tagClause="SELECT mt.media_id FROM media_tags mt JOIN tags t ON t.id=mt.tag_id WHERE t.name LIKE ? ESCAPE '\\'"
                    +" UNION "
                    +"SELECT mt.media_id FROM media_tags mt JOIN tag_aliases ta ON ta.tag_id=mt.tag_id WHERE ta.alias LIKE ? ESCAPE '\\'";
            tagArgs=Arrays.asList(pattern,pattern);
        }

        if(ftsText!=null){
            StringBuilder clause=new StringBuilder("m.id IN(")
                    .append("SELECT f.rowid FROM media_fts f JOIN media fm ON fm.id=f.rowid")
                    .append(" WHERE media_fts MATCH ? AND (fm.name LIKE ? ESCAPE '\\' OR fm.relative_path LIKE ? ESCAPE '\\')");
            List<String> args=new ArrayList<>(5);
            args.add(ftsText);args.add(pattern);args.add(pattern);
            if(!tagClause.isEmpty()){
                clause.append(" UNION ").append(tagClause);
                args.addAll(tagArgs);
            }
            clause.append(')');
            return new SmartRule.Sql(clause.toString(),args);
        }

        String bigram=db!=null?GlobalSearch.cjkBigramQuery(trimmedText):null;
        if(bigram!=null&&GlobalSearch.ensureBigramsSynced(db)){
            StringBuilder clause=new StringBuilder("m.id IN(")
                    .append("SELECT b.media_id FROM media_bigrams b JOIN media bm ON bm.id=b.media_id")
                    .append(" WHERE b.gram=? AND (bm.name LIKE ? ESCAPE '\\' OR bm.relative_path LIKE ? ESCAPE '\\')");
            List<String> args=new ArrayList<>(5);
            args.add(bigram);args.add(pattern);args.add(pattern);
            if(!tagClause.isEmpty()){
                clause.append(" UNION ").append(tagClause);
                args.addAll(tagArgs);
            }
            clause.append(')');
            return new SmartRule.Sql(clause.toString(),args);
        }

        List<String> args=new ArrayList<>(4);
        args.add(pattern);args.add(pattern);
        if(tagClause.isEmpty()){
            return new SmartRule.Sql("(m.name LIKE ? ESCAPE '\\' OR m.relative_path LIKE ? ESCAPE '\\')",args);
        }
        args.addAll(tagArgs);
        return new SmartRule.Sql("(m.name LIKE ? ESCAPE '\\' OR m.relative_path LIKE ? ESCAPE '\\' OR m.id IN("+tagClause+"))",args);
    }

    public boolean isAscending(){
        return ascending!=null?ascending:Arrays.asList("name","oldest","manual").contains(sort);
    }

    private boolean stackCoverOrder() {
        return "stack".equals(mode) && ("stack".equals(sort) || "date".equals(sort));
    }

    String order(){
        if(stackCoverOrder()){
            String d=Boolean.FALSE.equals(ascending)?" DESC":" ASC";
            return "(m.id=stack_group.cover_media_id) DESC,(m.date_modified<=0),m.date_modified"+d+",m.id"+d;
        }
        if("duplicates".equals(mode))return "d.hash,m.sort_name COLLATE BINARY,m.id";
        if(similarClusters()){
            String dir=isAscending()?" ASC":" DESC";
            String rep=switch(sort){
                case "name" -> "rep.sort_name COLLATE BINARY";
                case "path" -> "rep.volume COLLATE NOCASE"+dir+",rep.relative_path COLLATE NOCASE"+dir+",rep.sort_name COLLATE BINARY";
                case "size" -> "rep.size";
                case "rating" -> "rep.rating";
                default -> "rep.date_modified";
            };
            return rep+dir+",g.leader DESC,(m.date_modified<=0),m.date_modified,m.id";
        }
        boolean asc=isAscending();String direction=asc?" ASC":" DESC",expr;
        switch(sort){
            case "custom":return "COALESCE(co.position,2147483647) ASC,m.date_modified DESC,m.id DESC";
            case "name":expr=("none".equals(grouping)?"":"substr(m.name,1,"+Math.max(1,Math.min(8,namePrefixChars))+") COLLATE NOCASE"+direction+",")+"m.sort_name COLLATE BINARY";break;
            case "size":expr="m.size";break;case "rating":expr="m.rating";break;case "modified":expr="m.date_modified";break;case "taken":expr="m.date_taken";break;
            case "takenModified":expr="m.effective_time";break;
            case "path":expr="m.volume COLLATE NOCASE"+direction+",m.relative_path COLLATE NOCASE"+direction+",m.sort_name COLLATE BINARY";break;
            case "manual":expr="album".equals(mode)?"ai_ord.position":"m.date_modified";break;
            default:expr="m.date_modified";
        }return expr+direction+",m.id"+direction;
    }
    boolean similarClusters(){return BuildConfig.IMAGE_SEARCH&&"similarClusters".equals(mode);}
    String from(){return from(List.of());}
    String from(Collection<Long> similarLeaders){
        String base;
        if("duplicates".equals(mode))base=DuplicateFiles.FROM;
        else if(similarClusters())base="media m JOIN similar_image_members g ON g.media_id=m.id AND g.run="+ImageSearchIndex.SIMILAR_RUN
                +" JOIN ("+SimilarReview.clusterSql(filter,similarLeaders,onlyPendingSimilar)+") clusters ON clusters.leader=g.leader"
                +" JOIN media rep ON rep.id=clusters.representative";
        else if ("stack".equals(mode)) base="media m JOIN media_stack_items stack_member ON stack_member.media_id=m.id"
                +" JOIN media_stacks stack_group ON stack_group.id=stack_member.stack_id";
        else base="media m";
        if(!"duplicates".equals(mode)&&!similarClusters()){
            if("custom".equals(sort)){
                base+=" LEFT JOIN custom_media_order co ON co.scope="
                        +android.database.DatabaseUtils.sqlEscapeString(CustomOrder.scope(this))
                        +" AND co.media_id=m.id";
            }else if("manual".equals(sort)&&"album".equals(mode)){
                base+=" LEFT JOIN album_items ai_ord ON ai_ord.album_id="+id+" AND ai_ord.media_id=m.id";
            }
        }
        return base;
    }
    String mediaColumns(){
        if("stack".equals(mode))return "m.*,(m.id=stack_group.cover_media_id) AS stack_primary";
        if("duplicates".equals(mode))return "m.*,d.hash AS duplicate_hash";
        return similarClusters()?"m.*,g.leader AS similar_leader,rep.date_modified AS rep_date,rep.name AS rep_name,"
                +"rep.relative_path AS rep_path,rep.size AS rep_size,rep.rating AS rep_rating":"m.*";
    }

    /** Immutable keyset pagination cursor avoiding O(offset) SQLite row skipping on deep pages. */
    public static final class PageCursor {
        public final long primaryLong;
        public final String primaryText;
        public final long id;

        public PageCursor(long primaryLong,String primaryText,long id){
            this.primaryLong=primaryLong;
            this.primaryText=primaryText;
            this.id=id;
        }
    }

    public boolean supportsKeyset(){
        if("duplicates".equals(mode)||similarClusters()||stackCoverOrder())return false;
        switch(sort){
            case "date":case "modified":case "oldest":case "taken":case "takenModified":case "size":case "rating":
                return true;
            case "name":
                return "none".equals(grouping);
            default:
                return false;
        }
    }

    public PageCursor cursorFor(Models.MediaItem item){
        if(item==null||!supportsKeyset())return null;
        switch(sort){
            case "taken":return new PageCursor(item.dateTaken,null,item.id);
            case "takenModified":return new PageCursor(item.dateTaken>0?item.dateTaken:item.dateModified,null,item.id);
            case "size":return new PageCursor(item.size,null,item.id);
            case "rating":return new PageCursor(item.rating,null,item.id);
            case "name":return new PageCursor(0L,NaturalNames.key(item.name),item.id);
            default:return new PageCursor(item.dateModified,null,item.id);
        }
    }

    private static volatile Boolean rowValuesSupported;

    private static boolean supportsRowValues(SQLiteDatabase sql){
        Boolean cached=rowValuesSupported;
        if(cached!=null)return cached;
        boolean supported=false;
        try(Cursor c=sql.rawQuery("SELECT sqlite_version()",null)){
            if(c.moveToFirst()){
                String v=c.getString(0);
                if(v!=null){
                    String[] parts=v.split("\\.");
                    int major=parts.length>0?Integer.parseInt(parts[0]):0;
                    int minor=parts.length>1?Integer.parseInt(parts[1]):0;
                    supported=major>3||(major==3&&minor>=15);
                }
            }
        }catch(Exception ignored){}
        rowValuesSupported=supported;
        return supported;
    }

    public List<Models.MediaItem> pageAfter(AppDatabase db,PageCursor after,int size){
        return pageAfter(db,after,size,0);
    }

    public List<Models.MediaItem> pageAfter(AppDatabase db,PageCursor after,int size,int skip){
        int safeSkip=Math.max(0,skip);
        if(after==null){
            SmartRule.Sql s=browseWhere(db);List<String> a=new ArrayList<>(s.args);a.add(""+size);
            if(safeSkip<=0){
                return browseRows(db,"SELECT "+mediaColumns()+" FROM "+from()+" WHERE "+s.where+" ORDER BY "+order()+" LIMIT ?",a);
            }
            a.add(""+safeSkip);
            return browseRows(db,"SELECT "+mediaColumns()+" FROM "+from()+" WHERE "+s.where+" ORDER BY "+order()+" LIMIT ? OFFSET ?",a);
        }
        if(!supportsKeyset())throw new UnsupportedOperationException("Keyset pagination unsupported for mode="+mode+" sort="+sort);
        SmartRule.Sql s=browseWhere(db);
        List<String> a=new ArrayList<>(s.args);
        boolean asc=isAscending();
        String op=asc?">":"<";
        String rangeOp=asc?">=":"<=";
        boolean rowValues=supportsRowValues(db.getReadableDatabase());
        String keysetClause;
        if("name".equals(sort)){
            String textVal=after.primaryText==null?"":after.primaryText;
            if(rowValues){
                keysetClause="(m.sort_name COLLATE BINARY,m.id)"+op+"(?,"+after.id+")";
                a.add(textVal);
            }else{
                keysetClause="(m.sort_name COLLATE BINARY"+rangeOp+"? AND (m.sort_name COLLATE BINARY"+op+"? OR m.id"+op+after.id+"))";
                a.add(textVal);
                a.add(textVal);
            }
        }else{
            String col;
            switch(sort){
                case "taken":col="m.date_taken";break;
                case "takenModified":col="m.effective_time";break;
                case "size":col="m.size";break;
                case "rating":col="m.rating";break;
                default:col="m.date_modified";break;
            }
            if(rowValues){
                keysetClause="("+col+",m.id)"+op+"("+after.primaryLong+","+after.id+")";
            }else{
                keysetClause="("+col+rangeOp+after.primaryLong+" AND ("+col+op+after.primaryLong+" OR m.id"+op+after.id+"))";
            }
        }
        a.add(""+size);
        if(safeSkip<=0){
            return browseRows(db,"SELECT "+mediaColumns()+" FROM "+from()+" WHERE ("+s.where+") AND "+keysetClause+" ORDER BY "+order()+" LIMIT ?",a);
        }
        a.add(""+safeSkip);
        return browseRows(db,"SELECT "+mediaColumns()+" FROM "+from()+" WHERE ("+s.where+") AND "+keysetClause+" ORDER BY "+order()+" LIMIT ? OFFSET ?",a);
    }

    public List<Models.MediaItem> page(AppDatabase db,int offset,int size){
        SmartRule.Sql s=browseWhere(db);List<String>a=new ArrayList<>(s.args);a.add(""+size);
        if(offset<=0){
            return browseRows(db,"SELECT "+mediaColumns()+" FROM "+from()+" WHERE "+s.where+" ORDER BY "+order()+" LIMIT ?",a);
        }
        a.add(""+offset);
        return browseRows(db,"SELECT "+mediaColumns()+" FROM "+from()+" WHERE "+s.where+" ORDER BY "+order()+" LIMIT ? OFFSET ?",a);
    }
    public int count(AppDatabase db){
        SmartRule.Sql s=browseWhere(db);
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM "+from()+" WHERE "+s.where,s.args.toArray(new String[0]))){c.moveToFirst();return c.getInt(0);}
    }
    public List<Long> imageIds(AppDatabase db){return ids(db,true);}
    public List<Long> ids(AppDatabase db){return ids(db,false);}
    boolean contains(AppDatabase db,long id){
        SmartRule.Sql scope=browseWhere(db);
        List<String> args=new ArrayList<>(scope.args);args.add(Long.toString(id));
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM "+from()+" WHERE ("+scope.where+") AND m.id=?",args.toArray(new String[0]))){return c.moveToFirst();}
    }
    private List<Long> ids(AppDatabase db,boolean images){
        SmartRule.Sql s=browseWhere(db);List<Long> ids=new ArrayList<>();
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT m.id FROM "+from()+" WHERE "+s.where+(images?" AND m.is_video=0":"")+" ORDER BY "+order(),s.args.toArray(new String[0]))){while(c.moveToNext())ids.add(c.getLong(0));}
        return ids;
    }
    public static String escape(String s){return s.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");}
}
