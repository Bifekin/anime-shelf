package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Menu;
import android.view.SubMenu;
import android.view.View;
import android.widget.Button;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Owns recommendation list presentation, sticky group headers, scan progress, menu, and batch apply/undo. */
final class AssistBatchPresenter {
    private final AssistActivity activity;
    private final AssistStateHolder state;
    private final AssistReviewController review;

    private TextView status;
    private Button scan;
    private View apply;
    private TextView confirmed;
    private TextView batchStatus;
    private RecyclerView rows;
    private LinearLayoutManager layout;
    private AssistRecommendationAdapter recommendationRows;
    private AssistGroupViewport viewport;
    private boolean publishing;
    private String query = "";
    private Runnable pendingSearch;

    private AutoTagStore.Scan scanJob;
    private boolean applying;
    private boolean loadingTranslations;

    AssistBatchPresenter(AssistActivity activity, AssistStateHolder state, AssistReviewController review) {
        this.activity = activity;
        this.state = state;
        this.home = state.home;
        this.review = review;
    }

    void bindViews(TextView status,Button scan,View apply,TextView confirmed,
                   TextView batchStatus,RecyclerView rows,View introduction,TextView pinnedGroup){
        this.status=status;
        this.scan=scan;
        this.apply=apply;
        this.confirmed=confirmed;
        confirmed.setOnClickListener(v->{
            if(state.staged.isEmpty()&&state.draftQueue.failed())state.draftQueue.retry();
            else if(activity.requireRecommendations())activity.workflow().pending();
        });
        this.batchStatus=batchStatus;
        this.rows=rows;
        this.layout=(LinearLayoutManager)rows.getLayoutManager();
        recommendationRows=new AssistRecommendationAdapter(activity,introduction);
        rows.setAdapter(recommendationRows);
        rows.addItemDecoration(recommendationRows.new DataLines());
        viewport=new AssistGroupViewport(rows,pinnedGroup,recommendationRows);
    }

    void savePage(){if(viewport!=null)viewport.savePage();}

    void close(){
        cancelSearch();
        if(viewport!=null)viewport.close();
        if(recommendationRows!=null)recommendationRows.cancel();
    }

    boolean isApplying(){return applying;}
    boolean isPublishing(){return publishing;}

    void showStatus(String message) {
        if (status != null) status.setText(message);
    }

    void taskAction(){
        AssistScanService.taskAction(activity,activity.currentSpec(),scanJob);
    }

    void updateScanAction(boolean readFailed) {
        if (scan == null) return;
        boolean running = AssistScanService.running;
        boolean pending = !readFailed && activity.currentResult().indexed < activity.currentImages().size();
        scan.setVisibility(running || pending ? View.VISIBLE : View.GONE);
        if (running) scan.setText(AssistScanService.current(activity.currentSpec(),scanJob)?"暂停识别":"查看运行任务");
        else if (pending) {
            scan.setText(scanJob != null && activity.currentSpec().equals(scanJob.scope) && !"DONE".equals(scanJob.state)
                    ? "继续识别" : "识别这批图片");
        }
    }

    void showProgress(AutoTagStore.Scan job, boolean readFailed) {
        scanJob = job;
        updateScanAction(readFailed);
        String spec = activity.currentSpec();
        boolean mine = job != null && spec.equals(job.scope);
        boolean live = mine && AssistScanService.running && job.token.equals(AssistScanService.liveToken);
        if (live && job.active()) state.sessionTaskToken = job.token;
        if (readFailed) return;
        String note = AssistScanService.running
                ? (AssistScanService.pausing ? "正在暂停…"
                : live ? (job.preparing >= 0 ? "准备模型 " + job.preparing + "%" : "识别中 · 已处理 " + job.done + " / " + job.total + " 张")
                : "正在识别其他图片")
                : mine ? (job.active() ? "上次识别已中断，可继续" : job.message) : "";
        if (live && job.active() && !AssistScanService.pausing && job.preparing < 0 && !job.message.isEmpty()) {
            note += "\n" + job.message;
        }
        AssistRank.Result res = activity.currentResult();
        boolean cached = res.indexed > 0 && !live && (job == null || !job.token.equals(state.sessionTaskToken));
        if (cached && !AssistScanService.running)
            note = mine && !"DONE".equals(job.state) ? withoutTiming(note) : "";
        List<Models.MediaItem> images = activity.currentImages();
        var config=activity.getResources().getConfiguration();
        String engine=activity.currentEngine().title;
        if(config.screenWidthDp<350&&config.fontScale>1.1f&&activity.currentEngine()==AssistEngine.HARUKA)
            engine="Haruka";
        showStatus(engine + (cached ? " · 已读取本地识别缓存 " : " · 本批已识别 ") + res.indexed + " 张"
                + (images.size() > res.indexed ? " · 待扫描 " + (images.size() - res.indexed) + " 张" : "")
                + (activity.currentIds().size() > images.size() ? "\n已跳过视频或无法访问的图片" : "")
                + (note.isEmpty() ? "" : "\n" + note));
    }

    private static String withoutTiming(String message) {
        List<String> kept = new ArrayList<>();
        for (String line : message.split("\n")) {
            if (!line.contains("同图热身后对照") && !line.startsWith("CPU 平均 ")
                    && !line.startsWith("NPU＋CPU 平均 ") && !line.startsWith("GPU＋CPU 平均 ")
                    && !line.startsWith("本次使用 ")) {
                kept.add(line);
            }
        }
        return String.join("\n", kept);
    }

    static void modelDialog(Activity a, AssistEngine engine, Runnable official, Runnable mirror, Runnable local) {
        new GalleryDialogBuilder(a).setTitle("准备 " + engine.title)
                .setMessage("首次使用需要下载约 " + Math.round(AssistModel.size(engine) / 1000000f) + " MB 的模型。"
                        + " 图片只在本机处理，也可以导入同一版本的模型文件。")
                .setPositiveButton("下载模型", (d, w) -> official.run())
                .setNeutralButton("使用镜像", (d, w) -> mirror.run())
                .setNegativeButton("导入文件", (d, w) -> local.run()).show();
    }

    void restoreSearch(String text) {
        query = normalized(text.trim());
    }

    void search(String text) {
        cancelSearch();
        String next = normalized(text.trim());
        if (next.equals(query)) return;
        pendingSearch = () -> {
            pendingSearch = null;
            if (!activity.alive()) return;
            viewport.search(next.isEmpty());
            home.includeNewInSearch=false;
            query = next;
            render();
        };
        if (next.isEmpty()) pendingSearch.run();
        else rows.postDelayed(pendingSearch, 65);
    }

    void cancelSearch() {
        if (pendingSearch != null) {
            rows.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
    }

    private static String normalized(String text) {
        return text.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private final AssistHomeState home;
    private TextView[] modes;
    private TextView minimumButton,existingButton,sourceButton;
    private static final String[] SOURCES={"全部来源","模型推荐","个性化"};
    private List<AssistRank.Row> currentScope=List.of();
    // Retain one immutable projection only. Searching, sorting or folding a section
    // must not re-copy a 50k selection, and must never run scoring on the UI thread.
    private record Projection(AssistRank.Result result,int source,List<AssistRank.Row> rows){}
    private Projection projection;
    private SearchTerms terms;

    View filters(){
        SearchWrap bar=new SearchWrap(activity);
        bar.setPaddingRelative(Ui.dp(activity,12),Ui.dp(activity,6),Ui.dp(activity,12),Ui.dp(activity,6));
        String[] labels={"全部","待核对","已核对"};
        modes=new TextView[labels.length];
        for(int i=0;i<labels.length;i++){
            int index=i;
            modes[i]=chip(bar,labels[i],v->{
                if(home.mode!=index){
                    home.mode=index;
                    render();
                }
            });
        }
        sourceButton=chip(bar,"来源 ▾",v->{
            android.widget.PopupMenu menu=new android.widget.PopupMenu(activity,v);
            for(int i=0;i<SOURCES.length;i++){
                int source=i;
                menu.getMenu().add(1,i+1,i,SOURCES[i]).setCheckable(true).setChecked(i==home.source)
                        .setOnMenuItemClickListener(item->{
                            if(home.source!=source){home.source=source;render();}
                            return true;
                        });
            }
            menu.getMenu().setGroupCheckable(1,true,true);
            menu.show();
        });
        existingButton=chip(bar,"仅已有 ×",v->{
            if(home.includeNewInSearch){home.includeNewInSearch=false;render();}
            else existing(false);
        });
        minimumButton=chip(bar,"",v->{home.minimum=0;render();});
        updateFilters();
        return bar;
    }

    private static void styleChip(TextView item,boolean selected){
        ActionStyle.choice(item,selected);
        Ui.themeText(item,android.graphics.Color.TRANSPARENT);
    }

    private TextView chip(SearchWrap bar,String label,View.OnClickListener action){
        TextView item=new TextView(activity);
        item.setText(label);
        styleChip(item,false);
        item.setOnClickListener(action);
        bar.addView(item,new android.widget.LinearLayout.LayoutParams(-2,-2));
        return item;
    }

    private void updateFilters(){
        if(modes==null)return;
        for(int i=0;i<modes.length;i++)if(modes[i].isSelected()!=(i==home.mode))
            styleChip(modes[i],i==home.mode);
        existingButton.setVisibility(home.existingOnly?View.VISIBLE:View.GONE);
        existingButton.setText(home.includeNewInSearch?"全部特征 ×":"仅已有 ×");
        minimumButton.setVisibility(home.minimum>0?View.VISIBLE:View.GONE);
        minimumButton.setText(activity.getString(R.string.assist_minimum_photos,home.minimum));
        boolean limited=home.source!=AssistHomeState.ANY_SOURCE;
        boolean available=limited||activity.currentResult().known.stream().anyMatch(r->r.scores.hasPersonal());
        sourceButton.setVisibility(available?View.VISIBLE:View.GONE);
        if(available){
            sourceButton.setText(activity.getString(R.string.assist_source_select,limited?SOURCES[home.source]:"来源"));
            sourceButton.setContentDescription("推荐来源，"+SOURCES[home.source]);
            if(sourceButton.isSelected()!=limited)styleChip(sourceButton,limited);
        }
    }

    List<AssistRank.Row> filteredRows(){
        return publishing||pendingSearch!=null?List.of():currentScope;
    }

    private Runnable guarded(Runnable action){
        return ()->{if(pendingSearch==null&&activity.requireRecommendations())action.run();};
    }

    void render() {
        updateFilters();
        AssistBrowseMemory.Page page=state.browsing.forQuery(query);
        var result=activity.currentResult();
        var translations=state.translateModelTags?state.translations:null;
        if(terms!=null&&(terms.result!=result||terms.translations!=translations))terms=null;
        if(!query.isEmpty()&&terms==null)terms=new SearchTerms(activity,result,translations);
        if(projection!=null&&(projection.result()!=result||projection.source()!=home.source))projection=null;
        PageRows snapshot=new PageRows();
        boolean ready=activity.recommendationsLoaded();
        publishing=true;
        recommendationRows.submit(snapshot::build,snapshot.sourceFilter==0?snapshot.size():Integer.MAX_VALUE,(lines,applyChange)->{
            currentScope=java.util.Collections.unmodifiableList(snapshot.scope);
            projection=snapshot.projected;
            viewport.publish(lines,page,ready,applyChange);
            publishing=false;
            updateBatchActions();
        });
        updateBatchActions();
    }

    /** Search every alias of a mapped target, including features folded into the same displayed row.
     * Created on the first search and invalidated with the ranking or translation preference. */
    static final class SearchTerms {
        final AssistRank.Result result;
        final String[] translations;
        final AssistActivity activity;
        final AssistEngine engine;
        final Map<AssistRank.Row,String> names=new java.util.concurrent.ConcurrentHashMap<>();
        volatile Map<Long,String> aliases;

        SearchTerms(AssistActivity activity,AssistRank.Result result,String[] translations){
            this.activity=activity;
            engine=activity.currentEngine();
            this.result=result;
            this.translations=translations;
        }

        void prepare(){
            if(aliases!=null)return;
            Map<Long,StringBuilder> builders=new java.util.HashMap<>();
            result.links.forEach((key,tag)->builders.computeIfAbsent(tag,k->new StringBuilder()).append(key).append('\n'));
            if(translations!=null&&!result.links.isEmpty()){
                try{
                    // The activity has already loaded the vocabulary to generate these rankings.
                    for(var feature:AssistRank.load(activity,engine)){
                        Long tag=result.links.get(feature.key());
                        if(tag!=null&&feature.id>=0&&feature.id<translations.length&&translations[feature.id]!=null)
                            builders.get(tag).append(translations[feature.id]).append('\n');
                    }
                }catch(java.io.IOException ignored){ /* Model keys remain searchable. */ }
            }
            Map<Long,String> indexed=new java.util.HashMap<>();
            builders.forEach((tag,value)->indexed.put(tag,normalized(value.toString())));
            aliases=indexed;
        }

        boolean matches(AssistRank.Row row,String term){
            if(aliases==null)prepare();
            if(row.tag>0&&aliases.getOrDefault(row.tag,"").contains(term))return true;
            return names.computeIfAbsent(row,item->{
                var f=item.feature;
                if(f==null)return normalized(item.title);
                String translated=translations!=null&&f.id>=0&&f.id<translations.length?translations[f.id]:null;
                return normalized(item.title+"\n"+f.label+"\n"+f.key()+(translated==null?"":"\n"+translated));
            }).contains(term);
        }
    }

    /** Freeze only light metadata. Large filters, translated-name matching and sorting share the diff worker. */
    private final class PageRows {
        final String term=query;
        final SearchTerms searchTerms=terms;
        final boolean searching=!term.isEmpty(), linkedOnly=home.existingOnly&&!home.includeNewInSearch;
        final boolean showConfidence=state.showConfidence, showData=state.showDataLine;
        final boolean shortcuts=home.shortcuts, descending=home.descending, defaultSort=!home.sortChosen;
        final boolean stagedOnly=home.mode==AssistHomeState.STAGED;
        final int mode=home.mode, minimum=home.minimum, sorting=state.recommendationSort, sourceFilter=home.source;
        final int total=activity.currentImages().size();
        final String[] translations=state.translateModelTags?state.translations:null;
        final AssistRank.Result result=activity.currentResult();
        Projection projected=projection;
        final Map<String,AssistStore.Confirmation> staged=new LinkedHashMap<>(state.staged);
        final Map<String,AssistRank.Row> ignored=new LinkedHashMap<>(state.ignored);
        final List<AssistStore.Ignore> globalIgnores=List.copyOf(state.globalIgnores);
        final Set<String> folded=new HashSet<>(state.browsing.collapsed);
        final boolean known=state.showRecommendations, novel=state.discovery, roles=state.showCharacters,
                artists=state.showArtists, ratings=state.showRatings, newRoles=home.newCharacters, newArtists=home.newArtists;
        final Set<String> hiddenKeys=new HashSet<>(),hiddenFeatures=new HashSet<>(),adjusted=new HashSet<>();
        final Set<String> instant=shortcuts?Set.copyOf(state.flow.shortcuts):Set.of();
        final Set<Long> adjustedTargets=new HashSet<>();
        final Set<Long> hiddenTags=new HashSet<>();
        final List<AssistRank.Row> scope=new ArrayList<>();
        final List<AssistRecommendationAdapter.Line> lines=new ArrayList<>();

        PageRows(){
            state.flow.edits.forEach((key,edit)->{
                if(!edit.manual)return;
                adjusted.add(key);
                var target=state.flow.mapped.get(key);
                if(target!=null&&target.id()>0)adjustedTargets.add(target.id());
            });
        }

        int size(){
            if(searching&&searchTerms.aliases==null&&!result.links.isEmpty()&&translations!=null)return Integer.MAX_VALUE;
            return (searching?result.links.size():0)+result.known.size()+result.novel.size()+result.characters.size()+result.artists.size()
                    +result.ratings.size()+ignored.size()+globalIgnores.size();
        }

        String translation(AssistRank.Feature f){
            return translations!=null&&f!=null&&f.id>=0&&f.id<translations.length?translations[f.id]:null;
        }

        boolean matchesRow(AssistRank.Row row){
            return !searching||searchTerms.matches(row,term);
        }

        boolean expanded(String key,boolean open){return searching?!folded.contains(key):open;}

        List<AssistRecommendationAdapter.Line> build(){
            if(searching)searchTerms.prepare();
            hiddenKeys.addAll(ignored.keySet());
            for(var row:ignored.values()){
                if(row.tag>0)hiddenTags.add(row.tag);
                if(row.feature!=null){
                    hiddenFeatures.add(row.feature.key());
                    long target=result.links.getOrDefault(row.feature.key(),0L);
                    if(target>0)hiddenTags.add(target);
                }
            }
            for(var rule:globalIgnores){
                if(rule.tag()>0)hiddenTags.add(rule.tag());
                else hiddenFeatures.add(rule.feature());
            }
            if(sourceFilter!=0&&projected==null){
                List<AssistRank.Row> matches=new ArrayList<>();
                for(var original:result.known){
                    var subset=original.filtered(sourceFilter);
                    if(subset!=null)matches.add(subset);
                }
                projected=new Projection(result,sourceFilter,List.copyOf(matches));
            }
            group("known","推荐标签",projected==null?result.known:projected.rows(),known,
                    ()->state.showRecommendations=!state.showRecommendations);
            if(sourceFilter!=0){
                if(scope.isEmpty())message(lines,"source:empty","当前来源没有匹配项 · 查看全部来源",()->{
                    home.source=0;render();
                });
                return lines;
            }
            if(!linkedOnly)group("novel","发现新特征",result.novel,novel,()->state.discovery=!state.discovery);
            group("char","角色候选",result.characters,roles,()->state.showCharacters=!state.showCharacters);
            group("artist","画师候选",result.artists,artists,()->state.showArtists=!state.showArtists);
            group("rating","分级候选",result.ratings,ratings,()->state.showRatings=!state.showRatings);
            if(scope.isEmpty()&&searching){
                message(lines,"search:empty","没有匹配的推荐标签",null);
                if(linkedOnly)message(lines,"search:include","同时查找未关联特征",()->{
                    home.includeNewInSearch=true;
                    render();
                });
            }else if(scope.isEmpty()&&(minimum>0||stagedOnly)){
                message(lines,"filter:empty",stagedOnly?"当前范围没有已核对标签":"没有达到最低推荐张数的标签",null);
            }
            return lines;
        }

        int stagedCount(AssistRank.Row row){
            var c=staged.get(row.key());
            if(c==null||c.tag!=row.tag)return 0;
            if(sourceFilter==0)return c.images.size();
            int n=0;
            for(var image:c.images)if(row.scores.containsKey(image.id))n++;
            return n;
        }

        void order(List<AssistRank.Row> list,boolean fresh){
            if(list.size()<2)return;
            if(defaultSort&&fresh){
                list.sort(java.util.Comparator.comparingInt((AssistRank.Row r)->r.scores.size()).reversed());
                return;
            }
            if(defaultSort&&sourceFilter==0)return;
            java.text.Collator names=java.text.Collator.getInstance(Locale.CHINA);
            names.setStrength(java.text.Collator.PRIMARY);
            java.util.Comparator<AssistRank.Row> byName=java.util.Comparator.comparing((AssistRank.Row r)->r.title,names)
                    .thenComparing(r->r.title);
            java.util.Comparator<AssistRank.Row> byScore=java.util.Comparator.comparingDouble(r->
                    r.scores.rawMean()>=0?r.scores.rawMean():r.scores.fitMean());
            java.util.Comparator<AssistRank.Row> selected=switch(sorting){
                case AssistRank.SORT_COUNT->java.util.Comparator.comparingInt(r->r.scores.size());
                case AssistRank.SORT_NAME->byName;
                default->byScore;
            };
            if(descending||defaultSort)selected=selected.reversed();
            if(sorting==AssistRank.SORT_CONFIDENCE)
                selected=java.util.Comparator.comparing((AssistRank.Row r)->r.scores.rawMean()<0).thenComparing(selected);
            if(sorting==AssistRank.SORT_COUNT)selected=selected.thenComparing(byScore.reversed());
            if(sorting!=AssistRank.SORT_NAME)selected=selected.thenComparing(byName);
            list.sort(selected.thenComparing(AssistRank.Row::key));
        }

        void group(String section,String title,List<AssistRank.Row> source,boolean normal,Runnable toggle){
            boolean split=section.equals("char")||section.equals("artist");
            boolean pureNew=section.equals("novel");
            String kind=section.equals("char")?"角色":"画师";
            List<AssistRank.Row> primary=new ArrayList<>(),fresh=new ArrayList<>();
            int count=0;
            for(AssistRank.Row row:source){
                if(hiddenKeys.contains(row.key())||hiddenTags.contains(row.tag)
                        ||row.tag<=0&&row.feature!=null&&hiddenFeatures.contains(row.feature.key()))continue;
                boolean newItem=split&&row.tag<=0;
                if(newItem&&linkedOnly)continue;
                count++;
                if(row.scores.size()<minimum||!AssistHomeState.matches(mode,stagedCount(row)>0)||!matchesRow(row))continue;
                (newItem?fresh:primary).add(row);
            }
            int visible=primary.size()+fresh.size();
            if(visible==0&&(sourceFilter!=0||searching||minimum>0||stagedOnly||linkedOnly&&split))return;
            order(primary,pureNew);
            order(fresh,true);
            scope.addAll(primary);
            scope.addAll(fresh);
            boolean open=expanded(section,normal);
            boolean newOnly=split&&primary.isEmpty()&&!fresh.isEmpty();
            String queueName=newOnly?"新"+kind:split?"已有"+kind:title;
            String summary=visible<count?visible+" / "+count:""+count;
            var extra=queue(queueName,newOnly?"核对新"+kind:"快速核对",newOnly?fresh:primary);
            addGroup(lines,section,title+" ("+summary+")",open,toggle,extra);
            if(!open)return;
            if(visible==0){
                String empty=switch(section){
                    case "known"->"暂无可直接应用的已有标签";
                    case "char"->"没有把握足够的角色候选";
                    case "artist"->"没有把握足够的画师候选";
                    case "rating"->"暂无 R15 / R16 / R18 候选";
                    default->"暂无新的候选";
                };
                message(lines,section+":empty",empty,null);
                return;
            }
            if(split&&!primary.isEmpty())
                lines.add(new AssistRecommendationAdapter.Line("sub:"+section+":review","已关联 · "+primary.size(),false,0,null,null,null,null));
            for(var row:primary)candidate(section,row,pureNew);
            if(!fresh.isEmpty()){
                String key=section+":new";
                boolean reveal=newOnly||expanded(key,section.equals("char")?newRoles:newArtists);
                Runnable change=newOnly?null:()->{
                    if(publishing)return;
                    if(searching){
                        if(reveal)state.browsing.collapsed.add(key);
                        else state.browsing.collapsed.remove(key);
                    }else if(section.equals("char"))home.newCharacters=!home.newCharacters;
                    else home.newArtists=!home.newArtists;
                    render();
                };
                String label=(newOnly?"":reveal?"▾ ":"▸ ")+"未添加 · "+fresh.size();
                lines.add(new AssistRecommendationAdapter.Line("sub:"+key,label,false,0,null,null,change,null,-1f,
                        newOnly?null:queue("新"+kind,"核对新"+kind,fresh)));
                if(reveal)for(var row:fresh)candidate(section,row,true);
            }
            if(section.equals("artist")&&!searching)
                message(lines,"artist:note","按画风推测，请核对署名或来源",null);
        }

        AssistRecommendationAdapter.Extra queue(String name,String text,List<AssistRank.Row> entries){
            List<AssistRank.Row> ordered=mode==AssistHomeState.ALL
                    ? entries.stream().filter(row->stagedCount(row)==0).collect(Collectors.toList()):entries;
            if(ordered.isEmpty())return null;
            List<AssistRank.Row> frozen=List.copyOf(ordered);
            String action=stagedOnly?"复核本组":text;
            Runnable batch=stagedOnly||name.equals("分级候选")||name.startsWith("新")||name.equals("发现新特征")
                    ?null:guarded(()->activity.workflow().batch(name,frozen));
            return new AssistRecommendationAdapter.Extra(action,name+"，"+action+"，"+frozen.size()+" 项",
                    guarded(()->activity.workflow().start(name,frozen,stagedOnly)),batch);
        }

        void candidate(String section,AssistRank.Row row,boolean fresh){
            int tint=row.tag>0?row.title.length():0;
            Runnable longPress=row.tag>0?guarded(()->{
                activity.persistReviewDraft();
                TagUi.openTagGallery(activity,rows,row.tag,row.title);
            }):null;
            Runnable action=section.equals("novel")?()->{if(!publishing)review.discover(row);}:
                    section.equals("known")?guarded(()->review.chooseKnown(row)):guarded(()->review.discover(row));
            String translated=fresh?translation(row.feature):null;
            if(row.title.equals(translated))translated=null;
            double rawMean=row.scores.rawMean();
            String confidence=showConfidence&&rawMean>=0?AssistRank.percent(rawMean):null;
            int checked=stagedCount(row);
            boolean manual=adjusted.contains(row.key())||adjustedTargets.contains(row.tag);
            String reviewed=manual?(checked>0?" · 调整未确认":" · 已调整"):checked>0?" · 已核对 "+checked+" 张":"";
            String origin=row.scores.hasPersonal()?(rawMean<0?" · 个性化":" · 混合"):"";
            String text=row.title+origin+" · "+row.scores.size()+"/"+total+reviewed;
            float proportion=-1f;
            int sort=defaultSort&&fresh?AssistRank.SORT_COUNT:sorting;
            if(showData&&!row.scores.isEmpty()){
                if(sort==AssistRank.SORT_CONFIDENCE&&confidence!=null)
                    proportion=AssistRank.percentValue(rawMean)/100f;
                else if(sort==AssistRank.SORT_COUNT&&total>0)
                    proportion=Math.min(1f,(float)row.scores.size()/total);
            }
            AssistRecommendationAdapter.Extra extra=null;
            if(shortcuts&&row.tag>0&&!section.equals("rating")&&(row.scores.hasPersonal()
                    ||row.feature!=null&&AssistRank.linkable(row.feature)&&rawMean>=0)){
                boolean auto=checked>0&&!manual&&instant.contains(row.key());
                if((auto||checked==0)&&(sourceFilter==0||!staged.containsKey(row.key()))){
                    String hint=auto?"撤回快捷加入":manual?"继续核对手动选择":"加入本批";
                    extra=new AssistRecommendationAdapter.Extra(auto?"−":"＋",hint+"，"+row.title,
                            manual?action:guarded(()->activity.workflow().shortcut(row,auto)),null);
                }
            }
            lines.add(new AssistRecommendationAdapter.Line("r:"+section+":"+row.key(),text,false,tint,translated,
                    confidence,action,longPress,proportion,extra));
        }

    }

    private static void message(List<AssistRecommendationAdapter.Line> lines,String key,String title,Runnable click){
        lines.add(new AssistRecommendationAdapter.Line("p:"+key,title,false,0,null,null,click,null));
    }

    private void addGroup(List<AssistRecommendationAdapter.Line> lines,String section,String title,
                          boolean expanded,Runnable toggle,AssistRecommendationAdapter.Extra extra){
        int position=lines.size()+1;
        String text=(expanded?"▾ ":"▸ ")+title;
        lines.add(new AssistRecommendationAdapter.Line("g:"+section,text,true,0,null,null,()->{
            if(publishing)return;
            int first=layout.findFirstVisibleItemPosition();
            View heading=layout.findViewByPosition(position);
            boolean aboveTop=position<first||(heading!=null&&layout.getDecoratedTop(heading)<rows.getPaddingTop());
            if(query.isEmpty())toggle.run();
            else if(expanded)state.browsing.collapsed.add(section);
            else state.browsing.collapsed.remove(section);
            viewport.toggle(section,!expanded,expanded&&aboveTop?position:-1);
            render();
        },extra==null?null:extra.hold(),-1f,extra));
    }

    void updateBatchActions() {
        if(confirmed==null)return;
        Set<String> targets=new HashSet<>();
        for(var c:state.staged.values())if(!c.images.isEmpty())
            targets.add(c.tag>0?"t"+c.tag:"n"+c.name);
        String status=state.draftQueue.status();
        int n=targets.size();
        boolean failed=state.draftQueue.failed();
        boolean adding=activity.workflow().adding();
        String label=adding?"正在加入…":"待应用 "+n+" 项"+(n==0&&!failed?"":"  ›")+
                (status.isEmpty()?"":" · "+status);
        if(!label.contentEquals(confirmed.getText()))confirmed.setText(label);
        confirmed.setEnabled((n>0||failed||adding)&&!applying);
        apply.setEnabled(activity.recommendationsReady()&&n>0);
        apply.setAlpha(apply.isEnabled()?1f:.8f);
    }

    void syncTranslationPreference() {
        boolean enabled = AssistStateHolder.translationEnabled(activity);
        if (enabled == state.translateModelTags) return;
        state.translateModelTags = enabled;
        // The loader publishes once on completion. A warm dictionary only needs a rebind.
        if (enabled && state.translations == null) loadTranslations();
        else render();
    }

    void loadTranslations() {
        if (!state.translateModelTags || activity.currentEngine() != AssistEngine.HARUKA
                || state.translations != null || loadingTranslations) return;
        loadingTranslations = true;
        Context context = activity.getApplicationContext();
        TaskUi.worker.execute(() -> {
            try {
                String[] loaded = HarukaTranslations.load(context);
                activity.runOnUiThread(() -> {
                    if (!activity.alive()) return;
                    loadingTranslations = false;
                    state.translations = loaded;
                    if (state.translateModelTags && activity.currentEngine() == AssistEngine.HARUKA) render();
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!activity.alive()) return;
                    loadingTranslations = false;
                    if (state.translateModelTags && activity.currentEngine() == AssistEngine.HARUKA) {
                        Ui.toast(activity, "无法读取 Haruka 中文参考词表");
                    }
                });
            }
        });
    }

    void menu(View anchor) {
        PopupMenu m = new PopupMenu(activity, anchor);
        m.getMenu().setGroupDividerEnabled(true);
        menuHeading(m.getMenu(), 1, "模型与任务");
        m.getMenu().add(1, m.getMenu().size() + 1, 0, "模型任务管理")
                .setOnMenuItemClickListener(i -> { activity.startActivity(new Intent(activity, ModelTasksActivity.class)); return true; });
        if (AssistEngine.values().length > 1) m.getMenu().add(1, m.getMenu().size() + 1, 0, "切换识别模型")
                .setOnMenuItemClickListener(i -> { chooseEngine(); return true; });
        m.getMenu().add(1, m.getMenu().size() + 1, 0, "模型加速配置")
                .setOnMenuItemClickListener(i -> { TagInference.settings(activity); return true; });
        menuHeading(m.getMenu(), 2, "标签映射与记录");
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "标签映射")
                .setOnMenuItemClickListener(i -> {
                    if (activity.requireRecommendations()) AssistMappingManager.open(activity, activity.currentStore(), activity::definitionChanged);
                    return true;
                });
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "个性化推荐")
                .setOnMenuItemClickListener(i -> {
                    if(activity.requireRecommendations())
                        PersonalActivity.open(activity,0,activity.getIntent().getStringExtra("selection"));
                    return true;
                });
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "忽略与不符合")
                .setOnMenuItemClickListener(i -> { review.manageIgnores(); return true; });
        menuHeading(m.getMenu(), 3, "显示设置");
        if (activity.currentEngine() == AssistEngine.HARUKA) {
            m.getMenu().add(3, m.getMenu().size() + 1, 0, "翻译模型标签")
                    .setCheckable(true).setChecked(state.translateModelTags).setOnMenuItemClickListener(item -> {
                        AssistStateHolder.setTranslationEnabled(activity, !state.translateModelTags);
                        syncTranslationPreference();
                        return true;
                    });
        }
        m.getMenu().add(3, m.getMenu().size() + 1, 0, "显示置信度")
                .setCheckable(true).setChecked(state.showConfidence).setOnMenuItemClickListener(item -> {
                    state.showConfidence = !state.showConfidence;
                    activity.getSharedPreferences("assist", 0).edit().putBoolean("showConfidence", state.showConfidence).apply();
                    render();
                    return true;
                });
        m.getMenu().add(3, m.getMenu().size() + 1, 0, "显示标签数据线")
                .setCheckable(true).setChecked(state.showDataLine).setOnMenuItemClickListener(item -> {
                    state.showDataLine = !state.showDataLine;
                    activity.getSharedPreferences("assist", 0).edit().putBoolean("showDataLine", state.showDataLine).apply();
                    render();
                    return true;
                });
        m.getMenu().add(3, m.getMenu().size()+1,0,"仅显示已有标签").setCheckable(true)
                .setChecked(home.existingOnly).setOnMenuItemClickListener(item->{existing(!home.existingOnly);return true;});
        m.getMenu().add(3, m.getMenu().size()+1,0,"显示快捷加入").setCheckable(true)
                .setChecked(home.shortcuts).setOnMenuItemClickListener(item->{
                    home.shortcuts=!home.shortcuts;
                    activity.getSharedPreferences("assist",0).edit().putBoolean("recommendationShortcuts",home.shortcuts).apply();
                    render();
                    return true;
                });
        SubMenu minimum=m.getMenu().addSubMenu(3,m.getMenu().size()+1,0,"最低推荐张数");
        for(int threshold:new int[]{0,2,5,10}){
            minimum.add(threshold==0?"全部":"≥ "+threshold+" 张").setCheckable(true)
                    .setChecked(home.minimum==threshold).setOnMenuItemClickListener(item->{
                        home.minimum=threshold;
                        render();
                        return true;
                    });
        }
        minimum.add("自定义张数").setOnMenuItemClickListener(item->{customMinimum();return true;});
        menuHeading(m.getMenu(),4,"本批操作");
        m.getMenu().add(4,m.getMenu().size()+1,0,"批量加入高置信推荐").setOnMenuItemClickListener(item->{
            if(activity.requireRecommendations()&&pendingSearch==null)activity.workflow().batch("当前筛选结果",filteredRows());
            return true;
        });
        m.getMenu().add(4,m.getMenu().size()+1,0,"撤销上一批标签标注")
                .setOnMenuItemClickListener(item->{undoBatch();return true;});
        m.show();
    }

    private void existing(boolean value){
        home.existingOnly=value;
        home.includeNewInSearch=false;
        activity.getSharedPreferences("assist",0).edit().putBoolean("existingOnly",value).apply();
        render();
    }

    private void customMinimum(){
        android.widget.EditText value=new android.widget.EditText(activity);
        value.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        value.setHint("最少推荐张数");
        if(home.minimum>0)value.setText(activity.getString(R.string.assist_input_count,home.minimum));
        var dialog=new GalleryDialogBuilder(activity).setTitle("最低推荐张数")
                .setView(value).setPositiveButton("应用",null).setNegativeButton("取消",null).show();
        dialog.getButton(-1).setOnClickListener(v->{
            try{
                int count=Integer.parseInt(value.getText().toString().trim());
                if(count<=0)throw new NumberFormatException();
                home.minimum=count;
                dialog.dismiss();
                render();
            }catch(NumberFormatException invalid){value.setError("请输入正整数");}
        });
    }

    void sortMenu(View anchor){
        String[] keys={"default","confidence","name","count"};
        String[] labels={"默认","置信度","名称","推荐张数"};
        class RecommendationSort {
            final SortPanel panel=new SortPanel(activity,anchor,"推荐标签排序",keys,labels,this::select,
                    ascending->chooseSort(state.recommendationSort,!ascending));
            final TextView explanation=panel.hint("默认按推荐分，新特征按张数");

            void update(){
                explanation.setVisibility(home.sortChosen?View.GONE:View.VISIBLE);
                panel.render(home.sortChosen?keys[state.recommendationSort+1]:keys[0],
                        !home.descending,!home.sortChosen);
            }

            void select(String key){
                int sort=Arrays.asList(keys).indexOf(key)-1;
                if(sort<0){
                    home.sortChosen=false;
                    state.recommendationSort=AssistRank.SORT_CONFIDENCE;
                    home.descending=true;
                    activity.getSharedPreferences("assist",0).edit()
                            .remove("recommendationSort").remove("recommendationDescending").apply();
                    render();
                }else chooseSort(sort,sort!=AssistRank.SORT_NAME);
                update();
            }
        }
        var menu=new RecommendationSort();
        menu.update();
        menu.panel.show(anchor);
    }

    private void chooseSort(int sort,boolean descending){
        state.recommendationSort=sort;
        home.sortChosen=true;
        home.descending=descending;
        activity.getSharedPreferences("assist",0).edit().putInt("recommendationSort",sort)
                .putBoolean("recommendationDescending",descending).apply();
        render();
    }

    private void menuHeading(Menu menu, int group, String text) {
        SpannableString title = new SpannableString(text);
        title.setSpan(new RelativeSizeSpan(.8f), 0, title.length(), 0);
        title.setSpan(new ForegroundColorSpan(activity.getColor(R.color.muted)), 0, title.length(), 0);
        menu.add(group, menu.size() + 1, 0, title).setEnabled(false);
    }

    void chooseEngine() {
        if (AssistScanService.running || activity.isBusy() || !state.staged.isEmpty()) {
            Ui.toast(activity, "请先暂停识别或处理已加入本批的标签");
            return;
        }
        AssistEngine currentEngine = activity.currentEngine();
        new GalleryDialogBuilder(activity).setTitle("识别模型")
                .setSingleChoiceItems(Arrays.stream(AssistEngine.values()).map(model -> model.title).toArray(String[]::new),
                        currentEngine.ordinal(), (d, i) -> {
                            d.dismiss();
                            AssistEngine next = AssistEngine.values()[i];
                            if (next == currentEngine) return;
                            activity.switchEngine(next);
                        }).setNegativeButton("取消", null).show();
    }

    void apply() {
        if(activity.workflow().adding()){Ui.toast(activity,"正在加入推荐，请稍候");return;}
        if (state.staged.isEmpty() || !activity.requireRecommendations()) return;
        // A skipped re-edit leaves the previous confirmation intact for further review.
        // Do not silently publish it when applying unrelated tags.
        var snapshot=new LinkedHashMap<>(state.staged);
        var held=activity.workflow().unconfirmedKeys();
        var selected=new LinkedHashMap<>(snapshot);
        selected.keySet().removeAll(held);
        if(selected.isEmpty()){
            Ui.toast(activity,"有未确认的调整，请先在待应用中核对");
            return;
        }
        List<AssistStore.Confirmation> pending = new ArrayList<>(selected.values());
        Projection visibleSource=projection;
        Set<Long> created = new HashSet<>(state.createdTags);
        AssistStore current = activity.currentStore();
        batchWork("正在核对本批标签…", () -> {
            AssistStore.Preview approved=current.preview(pending,created);
            Set<Long> media=new HashSet<>();
            for(var choice:approved.decisions())for(var image:choice.images)media.add(image.id);
            int outside=visibleSource==null?0:outsideSource(approved.decisions(),visibleSource.rows());
            return new Approval(approved,media.size(),outside,remaining(selected,approved.decisions()));
        }, result -> {
            AssistStore.Preview approved=result.preview();
            List<AssistStore.BatchTag> summary=approved.tags();
            if (summary.isEmpty()) { Ui.toast(activity, "没有可新增的标注，原草稿已保留"); activity.refresh(); return; }
            TagUi.confirm(activity, "应用 " + summary.size() + " 项标签",
                    result.media()+" 张图片 · 新增 "+approved.total()+" 条关联"
                            +(result.outside()==0?"":"\n包含当前来源筛选之外的 "+result.outside()+" 条已暂存关联")
                            +(held.isEmpty()?"":"\n另有 "+held.size()+" 项调整未确认，保留在待应用中")
                            +(approved.skipped()>0?"\n跳过 "+approved.skipped()+" 条，含已标 "+approved.existing()+" 条":"")
                            +"\n本次写入图库，未写入 XMP\n\n"+batchText(summary),
                    () -> {
                        if(!state.staged.equals(snapshot)||!held.equals(activity.workflow().unconfirmedKeys())||
                                current!=activity.currentStore()){
                            Ui.toast(activity,"待应用内容已变化，请重新核对");
                            return;
                        }
                        batchWork("正在应用标签…", () -> {
                            long[] last = {-150};
                            TaskUi.Progress progress = new TaskUi.Progress(message -> {
                                long now = SystemClock.elapsedRealtime();
                                if (now - last[0] < 150) return;
                                last[0] = now;
                                activity.runOnUiThread(() -> { if (activity.alive() && applying) batchStatus.setText(message); });
                            });
                            int n = current.apply(approved, state.reviewSession, progress);
                            if (n > 0) activity.changed();
                            return n;
                        }, n -> {
                            if(n>0){
                                Set<String> appliedKeys=new HashSet<>();
                                selected.forEach((key,old)->{
                                    if(state.staged.get(key)!=old)return;
                                    var remainder=result.remaining().get(key);
                                    if(remainder==null){state.staged.remove(key);appliedKeys.add(key);}
                                    else state.staged.put(key,remainder);
                                });
                                for(var choice:approved.decisions())state.createdTags.remove(choice.tag);
                                activity.workflow().afterApplied(appliedKeys);
                                activity.persistReviewDraft();
                                activity.reportChange();
                            }
                            updateBatchActions();
                            Ui.toast(activity,n>0?"已新增 "+n+" 条标注"+(state.staged.isEmpty()?"":"，未处理项保留在待应用中"):"没有可新增的标注");
                            activity.refresh();
                        });
                    });
        });
    }

    private record Approval(AssistStore.Preview preview,int media,int outside,Map<String,AssistStore.Confirmation> remaining){}

    static int outsideSource(List<AssistStore.Confirmation> choices,List<AssistRank.Row> rows){
        Map<Long,AssistRank.RowScores> visible=new java.util.HashMap<>();
        for(var row:rows)visible.put(row.tag,row.scores);
        int outside=0;
        for(var choice:choices){
            var scores=visible.get(choice.tag);
            for(var image:choice.images)if(scores==null||!scores.containsKey(image.id))outside++;
        }
        return outside;
    }

    /** Only release the exact pairs accepted by the atomic preview. Keep skipped decisions editable. */
    static Map<String,AssistStore.Confirmation> remaining(Map<String,AssistStore.Confirmation> selected,
                                                          List<AssistStore.Confirmation> committed){
        var accepted=new java.util.HashMap<String,Set<Long>>();
        for(var c:committed){
            String target=c.tag>0?"t"+c.tag:"f"+c.feature+"|"+c.name;
            var ids=accepted.computeIfAbsent(target,k->new HashSet<>());
            for(var image:c.images)ids.add(image.id);
        }
        Map<String,AssistStore.Confirmation> remaining=new LinkedHashMap<>();
        selected.forEach((key,c)->{
            String target=c.tag>0?"t"+c.tag:"f"+c.feature+"|"+c.name;
            var ids=accepted.get(target);
            if(ids==null){remaining.put(key,c);return;}
            List<Models.MediaItem> keep=new ArrayList<>();
            for(var image:c.images)if(!ids.contains(image.id))keep.add(image);
            if(!keep.isEmpty())remaining.put(key,AssistWorkflow.subset(c,keep));
        });
        return remaining;
    }

    void undoBatch() {
        if (applying) { Ui.toast(activity, "正在应用标签，请稍候"); return; }
        AssistStore currentStore = activity.currentStore();
        activity.read(() -> currentStore.lastBatch(state.reviewSession), summary -> {
            if (summary.tags().isEmpty()) { Ui.toast(activity, "本次进入推荐页后没有可撤销的标注"); return; }
            AssistImageSheet sheet = review.sheet("撤销上一批标签标注", summary.images(), null);
            sheet.details("本次进入推荐页的第 " + summary.ordinal() + " 批 · " + summary.images().size()
                    + " 张图片\n只移除本批新增标注，保留原有标签\n" + batchText(summary.tags()));
            sheet.action("撤销本批标注", () -> activity.work(() -> {
                int n = currentStore.undo(summary, state.reviewSession);
                if (n > 0) activity.changed();
                return n;
            }, n -> {
                if (n > 0) activity.reportChange();
                Ui.toast(activity, "已撤销 " + n + " 项标注");
                activity.refresh();
            })).show();
        });
    }

    private <T> void batchWork(String statusText, AssistActivity.Callable<T> action, Consumer<T> done) {
        if (!activity.requireRecommendations()) return;
        setApplying(statusText);
        TaskUi.annotationWorker.execute(() -> {
            try {
                T value = action.call();
                activity.runOnUiThread(() -> {
                    if (!activity.alive()) return;
                    setApplying(null);
                    done.accept(value);
                    activity.resumeQueuedRefresh();
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (activity.alive()) {
                        setApplying(null);
                        Ui.toast(activity, SidecarManager.message(error));
                        activity.resumeQueuedRefresh();
                    }
                });
            }
        });
    }

    private void setApplying(String message) {
        applying = message != null;
        batchStatus.setText(message);
        batchStatus.setVisibility(applying ? View.VISIBLE : View.GONE);
        updateBatchActions();
    }

    private static String batchText(List<AssistStore.BatchTag> tags) {
        StringBuilder text = new StringBuilder();
        for (AssistStore.BatchTag tag : tags) {
            if (text.length() > 0) text.append('\n');
            text.append(tag.added() ? "新增 · " : "").append(tag.name()).append(" · ").append(tag.count()).append(" 张");
        }
        return text.toString();
    }
}
