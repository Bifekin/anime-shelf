package com.animeshelf.app;
import android.database.Cursor;
import com.animeshelf.app.hidden.HiddenSql;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.util.*;

/** One query contract for browsing, counts, bulk selection and viewer navigation. */
public final class LibraryQuery {
    transient android.os.CancellationSignal searchSignal;
    transient FeatureSearch feature;
    // Set on ordinary gallery entry and recomputed on resume. Carry it through stack and viewer
    // query copies so an expanded stack cannot bring back a member excluded from its cover.
    boolean checkMediaGrants;
    boolean ordinaryGallery(){
        return switch(mode){
            case "filter","folder","tag","tagGroup","album","stack" -> switch(filter){
                case "all","favorites","images","videos","rated","untagged","large","pending" -> true;
                default -> false;
            };
            default -> false;
        };
    }
    transient java.util.function.Consumer<String> featureProgress;
    public int ratingBucket=-1;
    public String mode="filter",filter="all",text="",folder="",rule="",sort="date",volume="",grouping="day";
    public String filename="";
    public String stackScope="";
    public long id;
    long matchedStack;
    LibraryQuery stackPage(long stack){
        if(stack<=0)throw new IllegalArgumentException("无效堆叠");
        LibraryQuery detail=parse(json());detail.matchedStack=stack;detail.foldStacks=false;
        return detail;
    }
    public int namePrefixChars=1;
    public boolean descendants;
    boolean nestedFolderView;
    public boolean categoryCover=true;
    public boolean foldStacks, onlyPendingSimilar, onlyCrossDirectory;
    /** 0 all (or legacy pending), 1 pending, 2 stacked, 3 ignored. */
    public int similarState;
    public static final int CROSS=1,SAME=2,NAMED=4,EXACT=8,NEW_STACK=16,APPEND_STACK=32;
    private int groupConditions;
    public int groupFilters(){return groupConditions|(onlyCrossDirectory?CROSS:0);}
    public void groupFilters(int mask){
        onlyCrossDirectory=(mask&CROSS)!=0;
        groupConditions=mask&(NAMED|EXACT|(onlyCrossDirectory?0:SAME));
        groupConditions|=(mask&APPEND_STACK)!=0?APPEND_STACK:mask&NEW_STACK;
    }

    public int outsideSelection(AppDatabase db,Set<Long> selected){
        Browse rows=indexBrowse(where(db),false);
        int count=selected.size();
        try(Cursor cursor=db.getReadableDatabase().rawQuery(rows.select("m.id"),rows.args.toArray(new String[0]))){
            while(cursor.moveToNext())if(selected.contains(cursor.getLong(0)))count--;
        }
        return count;
    }
    public Boolean ascending;
    public String json(){
        JSONObject o=new JSONObject();
        if(!stackScope.isEmpty())try{o.put("stackScope",stackScope);}
        catch(org.json.JSONException e){throw new IllegalArgumentException("无法保存图片范围",e);}
        try{if(checkMediaGrants)o.put("checkMediaGrants",true);if(matchedStack>0)o.put("matchedStack",matchedStack);if(groupConditions!=0)o.put("groupConditions",groupConditions);o.put("ratingBucket",ratingBucket);if(nestedFolderView)o.put("nestedFolderView",true);if(foldStacks)o.put("foldStacks",true);if(similarState!=0)o.put("similarState",similarState);if(onlyPendingSimilar)o.put("onlyPendingSimilar",true);if(onlyCrossDirectory)o.put("onlyCrossDirectory",true);if(!filename.isEmpty())o.put("filename",filename);if(!categoryCover)o.put("categoryCover",false);o.put("namePrefixChars",namePrefixChars);o.put("grouping",grouping);if(ascending!=null)o.put("ascending",ascending);o.put("mode",mode).put("filter",filter).put("text",text).put("folder",folder).put("rule",rule)
                .put("id",id).put("sort",sort).put("volume",volume).put("descendants",descendants);}catch(Exception ignored){}
        return o.toString();
    }
    public static LibraryQuery parse(String s){
        LibraryQuery q=new LibraryQuery();if(s==null)return q;
        try{JSONObject o=new JSONObject(s);q.checkMediaGrants=o.optBoolean("checkMediaGrants");q.matchedStack=o.optLong("matchedStack");q.filename=o.optString("filename","");q.mode=o.optString("mode","filter");q.filter=o.optString("filter","all");
            q.namePrefixChars=MediaSections.prefixChars(o.optInt("namePrefixChars",1));q.grouping=o.optString("grouping","day");q.text=o.optString("text");q.folder=o.optString("folder");q.rule=o.optString("rule");q.id=o.optLong("id");
            q.ratingBucket=o.optInt("ratingBucket",-1);q.categoryCover=o.optBoolean("categoryCover",true);q.ascending=o.has("ascending")?o.getBoolean("ascending"):null;q.sort=o.optString("sort","date");q.volume=o.optString("volume");q.descendants=o.optBoolean("descendants");q.nestedFolderView=o.optBoolean("nestedFolderView");q.foldStacks=o.optBoolean("foldStacks");q.similarState=o.optInt("similarState",0);q.onlyPendingSimilar=o.optBoolean("onlyPendingSimilar");q.onlyCrossDirectory=o.optBoolean("onlyCrossDirectory");
            if(o.has("stackScope"))q.stackScope=o.getString("stackScope");
            q.groupFilters(o.optInt("groupConditions",0)|(q.onlyCrossDirectory?CROSS:0));
        }catch(Exception e){throw new IllegalArgumentException("浏览条件损坏");}return q;
    }
    public static LibraryQuery forMediaIds(AppDatabase db,Collection<Long> ids){
        return GlobalSearch.snapshotIds(db,ids);
    }
    SmartRule.Sql where(){return where(null);}
    SmartRule.Sql where(AppDatabase db){return where(db,false,false,false);}
    private enum Purpose { BROWSE, PREVIEW, COUNT }
    SmartRule.Sql indexScope(AppDatabase db,boolean preview){
        return where(db,false,false,false,preview?Purpose.PREVIEW:Purpose.BROWSE);
    }
    SmartRule.Sql whereForIds(AppDatabase db){return where(db,false,false,true);}
    SmartRule.Sql whereForSource(boolean inheritState){return where(null,inheritState,true,false);}

    // ShuffleSource already enforces the outer visibility, pending and access gates.
    SmartRule.Sql additionalScope(AppDatabase db,boolean byId){
        return where(db,true,true,byId);
    }

    private static final Set<String> FLAT_FILTERS = Set.of("trash","offline","pending","videos");
    private static final Set<String> STACK_MODES = Set.of("filter","folder","album","smart","tag","tagGroup","globalSearch");

    boolean canFoldStacks() {
        return matchedStack==0&&!FLAT_FILTERS.contains(filter) && STACK_MODES.contains(mode);
    }

    boolean folds(AppDatabase db) {
        return foldStacks && canFoldStacks() && StackRepository.hasStacks(db);
    }

    /** The same card source drives the grid, keyset pages, section counts and viewer IDs. */
    record Browse(String from, String where, List<String> args, boolean folded) {
        String select(String columns) {
            return "SELECT " + columns + " FROM " + from + " WHERE (" + where + ")";
        }
    }

    Browse browse(AppDatabase db) { return browse(where(db), folds(db)); }

    private String browseFrom(SmartRule.Sql scope) {
        String source=from();
        return "media m".equals(source)?GlobalSearch.mediaSource(scope):source;
    }

    Browse browse(SmartRule.Sql scope, boolean folded) {
        if (!folded) return new Browse(browseFrom(scope), scope.where, scope.args, false);
        // Aggregate only narrow fields. Fetch the representative by rowid before applying
        // the display order, group key or page boundary. Bind the user's scope just once.
        return new Browse("(" + foldedCards(scope, false, false) + ") cards CROSS JOIN " + from(),
                "m.id=cards.representative", scope.args, true);
    }

    /** Split only the plain all-media date index. All other projections and scopes use the common query. */
    String orderedIndexSql(SmartRule.Sql scope,Browse source,String columns) {
        String time=MediaSections.expression(sort);
        if (source.folded && "filter".equals(mode) && "all".equals(filter) && scope.args.isEmpty()
                && MediaSections.chronological(sort)
                && ("m.id,"+time+",m.stack_id,cards.visible_count").equals(columns)) {
            // Derive both sides from media.stack_id, including rows awaiting reconciliation.
            // Only the positive side needs the representative rules and per-stack counts.
            String singles="SELECT m.id AS picked,"+time+" AS card_time,0,1 FROM media m WHERE ("+scope.where+")"
                    +" AND m.id NOT IN(SELECT id FROM media WHERE stack_id>0)";
            var stacked=new SmartRule.Sql("("+scope.where+") AND m.stack_id>0",scope.args);
            // Read the selected timestamp from the winning row; never use it to pick the cover.
            String union=singles+" UNION ALL SELECT representative,representative_time,representative_stack,visible_count"
                    +" FROM ("+foldedCards(stacked,false,true)+")";
            return isAscending()?"SELECT * FROM ("+union+") ORDER BY "+ascendingTime("card_time","picked")
                    :union+" ORDER BY 2 DESC,1 DESC";
        }
        return orderedRows(source,columns);
    }

    private String foldedCards(SmartRule.Sql scope, boolean countOnly, boolean membersOnly) {
        // Match the historical temporary-cover order, including nullable and pre-epoch dates.
        // Fixed-width decimal fields keep full 64-bit precision on SQLite without window functions.
        // SQLite MIN sorts an integer before any text. A visible cover can return
        // its ID directly, skipping the fallback date key entirely.
        String rank = "printf('%d%020lld%020lld',CASE WHEN m.date_modified IS NULL THEN 1 WHEN m.date_modified>0 THEN 2"
                + " WHEN m.date_modified<0 THEN 3 ELSE 4 END,"
                + "CASE WHEN m.date_modified<0 THEN (m.date_modified+9223372036854775807)+1"
                + " ELSE m.date_modified END,m.id)";
        // Stack IDs are positive by the join below. Their negatives cannot collide with
        // positive singletons. Keep non-positive legacy media IDs in the text namespace.
        // An album already supplies a set of rowids. Do not scan the much larger live
        // media index first. Folder queries keep their volume/path indexes.
        String table=membersOnly?"media m INDEXED BY idx_media_stack"
                :"album".equals(mode)?"media m NOT INDEXED":GlobalSearch.mediaSource(scope);
        String columns = countOnly ? "1" : "CAST(substr(MIN(CASE WHEN own.id IS NULL OR m.id=own.cover_media_id THEN m.id ELSE " + rank
                + " END),-20) AS INTEGER) AS representative,COUNT(*) AS visible_count";
        // SQLite's single built-in MIN selects all bare columns from its winning row.
        // The rank includes the unique media ID, and each group has at most one explicit cover.
        // Keep this projection paired with that single MIN. COUNT(*) does not select a row.
        if (membersOnly) columns+=","+MediaSections.expression(sort)+" AS representative_time,m.stack_id AS representative_stack";
        return "SELECT " + columns + " FROM " + table + " LEFT JOIN media_stacks own ON own.id=m.stack_id AND m.stack_id>0"
                + " AND m.deleted=0 AND m.offline=0"
                + " AND m.stack_id NOT IN(SELECT stack_id FROM stack_reconcile)"
                + " WHERE (" + scope.where + ")"
                + " GROUP BY CASE WHEN own.id IS NOT NULL THEN -own.id WHEN m.id>0 THEN m.id ELSE CAST(m.id AS TEXT) END";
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

    static String visibleMedia(String filter){
        if("trash".equals(filter))return "m.deleted=1";
        if("hidden".equals(filter))return "m.deleted=0 AND m.offline=0";
        return "m.deleted=0 AND m.excluded="+("excluded".equals(filter)?"1":"0")
                +("offline".equals(filter)?"":" AND m.offline=0");
    }

    private SmartRule.Sql where(AppDatabase db,boolean inheritState,boolean compilingSource,boolean byId){
        return where(db,inheritState,compilingSource,byId,Purpose.BROWSE);
    }

    private SmartRule.Sql where(AppDatabase db,boolean inheritState,boolean compilingSource,boolean byId,Purpose purpose){
        List<String> a=new ArrayList<>();
        String w;
        boolean bySearchIds=false;
        if("smart".equals(mode)){
            SmartRule.Sql r;
            if(searchSignal!=null&&db!=null){
                Models.Album album=id>0?AlbumRules.definition(db,id):null;
                if(id>0&&(album==null||!album.smart))throw new IllegalArgumentException("相册已失效");
                SmartRule tree=SmartRule.fromJson(album==null?rule:album.ruleJson);
                r=QueryDefinition.compile(AlbumRules.draft(db,tree,album==null?null:album.parentId,id,searchSignal),QueryDefinition.now());
            }else r=db==null?SmartRule.fromJson(rule).toLibrarySql():id>0?AlbumRules.sql(db,id):AlbumRules.sql(db,SmartRule.fromJson(rule));
            bySearchIds=r instanceof GlobalSearch.IdFilter;
            w="("+r.where+")";a.addAll(r.args);
            if(!"all".equals(filter))w+=" AND "+visibleMedia(filter);
        }else if("globalSearch".equals(mode))w=rule.startsWith("live:")&&!SearchSpec.parse(rule.substring(5)).legacy?"1=1":"m.deleted=0 AND m.excluded=0";
        else w=inheritState?"1=1":visibleMedia(filter);
        if ("hidden".equals(filter)) w+=" AND m.hidden=1";
        if (!compilingSource) {
            // The dedicated hidden-media view always opens. Smart albums follow the global toggle.
            if (!"hidden".equals(filter) || "smart".equals(mode)) w+=HiddenSql.visibilityClause("m","all");
            w+=!byId&&(foldStacks&&canFoldStacks()||similarClusters())
                    ?HiddenSql.pendingExclusion("m"):HiddenSql.notPending("m");
        }
        if(matchedStack>0){
            w+=" AND m.stack_id=? AND m.offline=0 AND EXISTS(SELECT 1 FROM media_stacks s WHERE s.id=m.stack_id)"
                    +" AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)";
            a.add(Long.toString(matchedStack));
        }
        if(!volume.isEmpty()){w+=" AND m.volume=?";a.add(volume);}
        if(!stackScope.isEmpty())w+=" AND "+ImageScope.predicate(db,stackScope,a);
        switch(mode){
            case "stack":w+=" AND m.stack_id>0 AND m.stack_id=?";a.add(Long.toString(id));break;
            // A small ID window should probe the membership key instead of materializing
            // every ID in an album or tag again for each page.
            case "album":
                w+=byId?" AND EXISTS(SELECT 1 FROM album_items ai WHERE ai.album_id=? AND ai.media_id=m.id)"
                        :" AND m.id IN(SELECT ai.media_id FROM album_items ai WHERE ai.album_id=?)";
                a.add(Long.toString(id));break;
            case "tag":
                w+=byId?" AND EXISTS(SELECT 1 FROM media_tags mt WHERE mt.tag_id=? AND mt.media_id=m.id)"
                        :" AND m.id IN(SELECT mt.media_id FROM media_tags mt WHERE mt.tag_id=?)";
                a.add(Long.toString(id));break;
            case "tagGroup":
                if(purpose==Purpose.COUNT && TagQueryPlan.smallGroup(db.getReadableDatabase(),id)){
                    w+=" AND m.id IN(SELECT mt.media_id FROM tag_group_items gi CROSS JOIN media_tags mt"
                            +" ON mt.tag_id=gi.tag_id WHERE gi.group_id=?)";
                    bySearchIds=true;
                }else w+=" AND EXISTS(SELECT 1 FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id"
                        +" WHERE mt.media_id=m.id AND gi.group_id=?)";
                a.add(""+id);break;
            case "smart":break;
            case "folder":
                String path=folder;int separator=path.indexOf('|');
                if(separator>=0){w+=" AND m.volume=? COLLATE NOCASE";a.add(path.substring(0,separator));path=path.substring(separator+1);}
                if(path.isEmpty()){
                    if(!descendants)w+=" AND COALESCE(m.relative_path,'')=''";
                }else{
                    if(descendants){
                        // Expose a contiguous range to the volume/path index. Inside it,
                        // exclude names between the parent and its slash (e.g. Art-1).
                        w+=" AND m.folder_key>=? AND m.folder_key<? AND (m.folder_key=? OR m.folder_key>=?)";
                        a.add(path);a.add(path+"0");a.add(path);a.add(path+"/");
                    }else{
                        w+=" AND m.folder_key=?";
                        a.add(path);
                    }
                    if("未分类".equals(path))w+=" AND COALESCE(m.relative_path,'')<>''";
                }
                break;
            case "duplicates":w+=" AND "+DuplicateFiles.match();if(!rule.isEmpty()){w+=" AND d.hash=?";a.add(rule);}break;
            case "similarClusters":
                if(db!=null&&!ImageScope.current(db.getReadableDatabase()))w+=" AND 0";
                w+=" AND "+SimilarReview.indexedImage();
                if(similarState==2)w+=" AND m.stack_id>0";
                else if(similarState==3)w+=" AND clusters.ignored=1";
                else if(onlyPendingSimilar||similarState==1)w+=" AND clusters.pending=1";
                else if(similarState!=0)w+=" AND 0";
                break;
            case "similarImages":
                if(db!=null&&!ImageScope.current(db.getReadableDatabase()))w+=" AND 0";
                w+=" AND m.id IN(SELECT media_id FROM similar_image_members WHERE run="+ImageSearchIndex.SIMILAR_RUN
                        +" AND leader=?"+(rule.isEmpty()?"":" AND run=?")+") AND "+SimilarReview.indexedImage();
                a.add(Long.toString(id));
                if(!rule.isEmpty())a.add(rule);
                if(similarState==2)w+=" AND m.stack_id>0";
                break;
            case "duplicate":w+=" AND m.hash=?";a.add(rule);break;
            case "modelRecommendations":
                AssistEngine engine=AssistEngine.byId(rule);
                if(engine==null)w+=" AND 0";
                else w+=" AND "+AutoTagStore.LIVE+" AND "+AssistStore.cached(engine);
                break;
            case "globalSearch":
                if(rule.startsWith("live:")){
                    if(db==null)throw new IllegalArgumentException("实时搜索需要图库");
                    SearchSpec spec=SearchSpec.parse(rule.substring(5));
                    SmartRule.Sql search;
                    if(spec.modelSearch()){
                        if(feature==null)feature=FeatureSearch.prepare(db,spec,
                                searchSignal==null?new android.os.CancellationSignal():searchSignal,featureProgress);
                        else feature.check();
                        search=feature.sql;
                    }else search=spec.compile(db,searchSignal,purpose==Purpose.PREVIEW);
                    a.addAll(search.args);
                    if(search instanceof SearchPrefix prefix)return prefix.withVisibility(w,a);
                    w+=" AND ("+search.where+")";
                    return search instanceof GlobalSearch.IdFilter?new GlobalSearch.IdFilter(w,a):new SmartRule.Sql(w,a);
                }
                w+=" AND m.offline=0";
                if(rule.startsWith("features:"))w+=" AND m.hidden=0 AND m.is_video=0";
                else if(rule.startsWith("mixed:")){
                    w+=" AND (m.hidden=0 AND m.is_video=0 OR NOT EXISTS(SELECT 1 FROM global_search_media f"
                            +" WHERE f.token=? AND f.media_id=m.id))";
                    a.add(rule+"#model");
                }
                w+=byId?" AND EXISTS(SELECT 1 FROM global_search_media g WHERE g.token=? AND g.media_id=m.id)"
                        :" AND m.id IN(SELECT media_id FROM global_search_media WHERE token=?)";
                a.add(rule);
                break;
            case LibraryInsights.MODE:
                if(db==null||!"all".equals(filter))return new SmartRule.Sql("0",List.of());
                w+=" AND ("+LibraryInsights.condition(rule)+")";
                w+=" AND "+IntegrityLibraryAccess.scope(db,w,a,searchSignal,false);
                break;
            case "filter":break;
            default:throw new IllegalArgumentException("未知浏览类型");
        }
        switch(filter){
            case PictureBookmarks.FILTER:
                w+=" AND m.is_video=0 AND m.id IN(SELECT media_id FROM picture_bookmarks)"
                        +PictureBookmarks.restricted(db,searchSignal);
                break;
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
            bySearchIds|=textFilter instanceof GlobalSearch.IdFilter;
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
                    bySearchIds=true;
                }else{
                    w+=" AND m.name LIKE ? ESCAPE '\\'";
                }
            }
            a.add("%"+escape(filename)+"%");
        }
        if(checkMediaGrants&&!compilingSource){
            if(db==null)return new SmartRule.Sql("0",List.of());
            w+=" AND "+IntegrityLibraryAccess.scope(db,w,a,searchSignal,true);
        }
        return bySearchIds?new GlobalSearch.IdFilter(w,a):new SmartRule.Sql(w,a);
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
            return new GlobalSearch.IdFilter(clause.toString(),args);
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

    private String similarMemberOrder(){
        // The default grid groups newest first and compares each group's versions oldest first.
        return Boolean.TRUE.equals(ascending)?"(m.date_modified<=0) DESC,m.date_modified DESC,m.id DESC"
                :"(m.date_modified<=0),m.date_modified,m.id";
    }
    // For ASC, SQLite would normally put NULL, negative and zero timestamps before real dates.
    // DESC already places them at the end. Retain the native order within each partition.
    private static String ascendingTime(String col,String id){
        return "CASE WHEN "+col+">0 THEN 0 ELSE 1 END,"+col+" ASC,"+id+" ASC";
    }

    String order(){
        if("similarImages".equals(mode))return similarMemberOrder();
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
            return rep+dir+",g.leader DESC,"+similarMemberOrder();
        }
        boolean asc=isAscending();String direction=asc?" ASC":" DESC",expr;
        switch(sort){
            case PictureBookmarks.ORDER:
                return "(SELECT b.added_at FROM picture_bookmarks b WHERE b.media_id=m.id)"+direction
                        +",(SELECT b.id FROM picture_bookmarks b WHERE b.media_id=m.id)"+direction+",m.id"+direction;
            case "custom":return "COALESCE(co.position,2147483647) ASC,m.date_modified DESC,m.id DESC";
            case "name":expr=("none".equals(grouping)?"":MediaSections.groupKeySql(this)+direction+",")+"m.sort_name COLLATE BINARY";break;
            case "size":expr="m.size";break;case "rating":expr="m.rating";break;
            case "date":case "oldest":case "modified":case "collected":case "taken":case "trashed":case "takenModified":
                expr=MediaSections.expression(sort);
                if(asc)return ascendingTime(expr,"m.id");
                break;
            case "path":expr="m.volume COLLATE NOCASE"+direction+",m.relative_path COLLATE NOCASE"+direction+",m.sort_name COLLATE BINARY";break;
            case "manual":expr="album".equals(mode)?"ai_ord.position":"m.date_modified";break;
            default:expr="m.date_modified";
        }return expr+direction+",m.id"+direction;
    }
    boolean similarClusters(){return "similarClusters".equals(mode);}
    String from(){return from(List.of());}
    String from(Collection<Long> similarLeaders){return from(similarLeaders,true);}
    Browse indexBrowse(SmartRule.Sql scope,boolean folded){
        return similarClusters()?new Browse(from(List.of(),false),scope.where,scope.args,false):browse(scope,folded);
    }
    String from(Collection<Long> similarLeaders,boolean badges){
        String base;
        if("duplicates".equals(mode))base=DuplicateFiles.FROM;
        else if(similarClusters())base="media m JOIN similar_image_members g ON g.media_id=m.id AND g.run="+ImageSearchIndex.SIMILAR_RUN
                +" JOIN ("+SimilarReview.clusterSql(filter,similarLeaders,similarState==1||similarState==3||similarState==0&&onlyPendingSimilar,groupFilters(),badges)+") clusters ON clusters.leader=g.leader"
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
        return similarClusters()?"m.*,clusters.review_flags AS similar_flags,"
                +(similarState!=2&&filename.isEmpty()&&text.isEmpty()&&volume.isEmpty()&&matchedStack==0
                    ?"clusters.existing_count AS similar_existing,":"")
                +"CASE WHEN m.stack_id>0 THEN (SELECT s.cover_media_id=m.id FROM media_stacks s WHERE s.id=m.stack_id)"
                +" ELSE 0 END AS stack_primary,g.leader AS similar_leader,rep.date_modified AS rep_date,rep.name AS rep_name,"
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
            case "date":case "modified":case "oldest":case "collected":case "taken":case "trashed":case "takenModified":case "size":case "rating":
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
            case "size":return new PageCursor(item.size,null,item.id);
            case "rating":return new PageCursor(item.rating,null,item.id);
            case "name":return new PageCursor(0L,NaturalNames.key(item.name),item.id);
            default:return new PageCursor(MediaSections.timestamp(item,sort),null,item.id);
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
        if(after==null)return page(db,safeSkip,size);
        if(!supportsKeyset())throw new UnsupportedOperationException("Keyset pagination unsupported for mode="+mode+" sort="+sort);
        Browse source=browse(db);
        List<String> a=new ArrayList<>(source.args);
        boolean asc=isAscending();
        String op=asc?">":"<";
        String rangeOp=asc?">=":"<=";
        boolean rowValues=supportsRowValues(db.getReadableDatabase());
        String keysetClause;
        boolean nullAnchor=false;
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
                case "size":col="m.size";break;
                case "rating":col="m.rating";break;
                default:col=MediaSections.expression(sort);break;
            }
            long value=after.primaryLong;
            if(value==0&&!"collected".equals(sort)&&(source.folded||MediaSections.chronological(sort))){
                // Legacy NULL and invalid capture dates both hydrate as 0. Resolve only the
                // ambiguous page boundary, never every item in a page. date_collected is NOT NULL.
                try(Cursor c=db.getReadableDatabase().rawQuery("SELECT "+col+" FROM media m WHERE m.id=?",
                        new String[]{Long.toString(after.id)})){
                    if(c.moveToFirst()){
                        nullAnchor=c.isNull(0);
                        if(!nullAnchor&&c.getLong(0)<0)value=c.getLong(0);
                    }
                }
            }
            if(rowValues){
                keysetClause="("+col+",m.id)"+op+"("+value+","+after.id+")";
            }else{
                keysetClause="("+col+rangeOp+value+" AND ("+col+op+value+" OR m.id"+op+after.id+"))";
            }
            if(source.folded&&!MediaSections.chronological(sort)){
                if(nullAnchor){
                    keysetClause="(("+col+" IS NULL AND m.id"+op+after.id+")"
                            +(asc?" OR "+col+" IS NOT NULL":"")+")";
                }else if(!asc)keysetClause="("+keysetClause+" OR "+col+" IS NULL)";
            }
        }
        return readPage(db,source,keysetClause,after,nullAnchor,a,size,safeSkip);
    }

    String orderedRows(Browse source,String columns){
        return orderedRows(source,columns,null,null,false);
    }

    private String orderedRows(Browse source,String columns,String bound,PageCursor after,boolean nullAnchor){
        if(!source.folded && bound==null && "filter".equals(mode) && PictureBookmarks.page(this)
                && PictureBookmarks.ORDER.equals(sort) && "media m".equals(source.from)){
            return PictureBookmarks.orderedPage(columns,source.where,isAscending());
        }
        String base=source.select(columns);
        if(MediaSections.chronological(sort)&&supportsKeyset()&&!"similarImages".equals(mode)
                &&(isAscending()||after!=null)){
            String time=MediaSections.expression(sort);
            boolean asc=isAscending();
            boolean known=after==null||after.primaryLong>0;
            // Plain all-media reads can stream each contiguous range of the same time index.
            // The outer LIMIT/OFFSET covers the concatenation, including a page crossing zero.
            // Never duplicate a bound search, multi-table scope or folded-card aggregation.
            if("media m".equals(source.from)&&source.args.isEmpty()&&
                    (("filter".equals(mode)&&"all".equals(filter))||visibleMedia("all").equals(source.where))){
                List<String> parts=new ArrayList<>(3);
                String ordered=" ORDER BY "+time+(asc?" ASC,m.id ASC":" DESC,m.id DESC");
                String seek=bound==null?"":" AND "+bound;
                if(asc&&known)parts.add(time+">0"+seek);
                if(!asc&&!nullAnchor)parts.add(time+" IS NOT NULL"+seek);
                if(!"collected".equals(sort)&&(!asc||known||nullAnchor))
                    parts.add(time+" IS NULL"+(nullAnchor?" AND m.id"+(asc?">":"<")+after.id:""));
                if(asc)parts.add(time+"<=0"+(known||nullAnchor?"":seek));
                for(int i=0;i<parts.size();i++)
                    parts.set(i,"SELECT * FROM ("+base+" AND "+parts.get(i)+ordered+" LIMIT -1)");
                return String.join(" UNION ALL ",parts);
            }
            if(after!=null){
                if(nullAnchor)bound="(("+time+" IS NULL AND m.id"+(asc?">":"<")+after.id+")"
                        +(asc?" OR "+time+"<=0":"")+")";
                else if(!asc)bound="("+bound+" OR "+time+" IS NULL)";
                else if(known)bound="("+bound+" OR "+time+"<=0 OR "+time+" IS NULL)";
                else bound="("+time+"<=0 AND "+bound+")";
            }
        }
        return base+(bound==null?"":" AND "+bound)+" ORDER BY "+order();
    }

    private List<Models.MediaItem> readPage(AppDatabase db,Browse source,String keyset,
                                             PageCursor after,boolean nullAnchor,List<String> args,int size,int skip){
        // Sort only IDs and counts when folding a large result. The outer rowid lookup
        // fetches the wide media record for the requested page, never for discarded cards.
        boolean narrow=source.folded&&!"custom".equals(sort)&&!"manual".equals(sort);
        String cols=narrow?"m.id AS picked,cards.visible_count"
                :mediaColumns()+(source.folded?",cards.visible_count AS stack_visible_count":"");
        String sql=orderedRows(source,cols,keyset,after,nullAnchor)+" LIMIT ?";
        args.add(Integer.toString(size));
        if(skip>0){
            sql+=" OFFSET ?";
            args.add(Integer.toString(skip));
        }
        if(narrow)sql="SELECT m.*,win.visible_count AS stack_visible_count FROM ("+sql+") win"
                +" CROSS JOIN media m WHERE m.id=win.picked ORDER BY "+order();
        return db.rawMedia(sql,args.toArray(new String[0]));
    }

    public List<Models.MediaItem> page(AppDatabase db,int offset,int size){
        Browse source=browse(db);
        return readPage(db,source,null,null,false,new ArrayList<>(source.args),size,offset);
    }
    /** The home badge has no extra filters. Walk jobs and look up their visible media by ID. */
    static long pendingHomeCount(AppDatabase db){
        SmartRule.Sql visible=new LibraryQuery().where(db);
        return android.database.DatabaseUtils.longForQuery(db.getReadableDatabase(),
                "SELECT COUNT(*) FROM sidecar_jobs j CROSS JOIN media m WHERE j.status<>'SAVED'"
                        +" AND m.id=j.media_id AND ("+visible.where+")",visible.args.toArray(new String[0]));
    }

    public int count(AppDatabase db){
        SmartRule.Sql scope=where(db,false,false,false,Purpose.COUNT);
        String sql=folds(db)?"SELECT COUNT(*) FROM ("+foldedCards(scope,true,false)+")"
                :"SELECT COUNT(*) FROM "+browseFrom(scope)+" WHERE "+scope.where;
        try(Cursor c=db.getReadableDatabase().rawQuery(sql,scope.args.toArray(new String[0]))){
            c.moveToFirst();return c.getInt(0);
        }
    }
    public List<Long> imageIds(AppDatabase db){return ids(db,true);}
    public List<Long> ids(AppDatabase db){return ids(db,false);}
    boolean contains(AppDatabase db,long id){
        Browse source=browse(db);
        List<String> args=new ArrayList<>(source.args);args.add(Long.toString(id));
        try(Cursor c=db.getReadableDatabase().rawQuery(source.select("1")+" AND m.id=?",args.toArray(new String[0]))){
            return c.moveToFirst();
        }
    }
    private List<Long> ids(AppDatabase db,boolean images){
        Browse source=browse(db);
        List<Long> ids=new ArrayList<>();
        if(images)source=new Browse(source.from,"("+source.where+") AND m.is_video=0",source.args,source.folded);
        String sql=orderedRows(source,"m.id");
        try(IndexWindow scan=IndexWindow.open(db,sql,source.args.toArray(new String[0]),searchSignal)){
            while(scan.rows.moveToNext())ids.add(scan.rows.getLong(0));
        }
        return ids;
    }
    public static String escape(String s){return s.replace("\\","\\\\").replace("%","\\%").replace("_","\\_");}
}
