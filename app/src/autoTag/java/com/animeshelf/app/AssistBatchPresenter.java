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

    void updateScanAction(boolean readFailed) {
        if (scan == null) return;
        boolean running = AssistScanService.running;
        boolean pending = !readFailed && activity.currentResult().indexed < activity.currentImages().size();
        scan.setVisibility(running || pending ? View.VISIBLE : View.GONE);
        if (running) scan.setText("暂停识别");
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
        if (res.indexed > 0 && !live && (job == null || !job.token.equals(state.sessionTaskToken))) {
            String previous = AssistScanService.running ? note : mine && !"DONE".equals(job.state) ? withoutTiming(note) : "";
            note = "已读取本地识别缓存，无需重新推理" + (previous.isEmpty() ? "" : "\n" + previous);
        }
        List<Models.MediaItem> images = activity.currentImages();
        showStatus(activity.currentEngine().title + "\n本批已识别 " + res.indexed + " 张"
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
    private TextView sortButton,minimumButton,existingButton;
    private List<AssistRank.Row> currentScope=List.of();
    private String jumpTo;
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
        sortButton=chip(bar,"",v->{
            PopupMenu menu=new PopupMenu(activity,v);
            sortMenu(menu.getMenu());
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

    private TextView chip(SearchWrap bar,String label,View.OnClickListener action){
        TextView item=new TextView(activity);
        item.setText(label);
        ActionStyle.choice(item,false);
        item.setOnClickListener(action);
        bar.addView(item,new android.widget.LinearLayout.LayoutParams(-2,-2));
        return item;
    }

    private void updateFilters(){
        if(modes==null)return;
        for(int i=0;i<modes.length;i++)if(modes[i].isSelected()!=(i==home.mode))
            ActionStyle.choice(modes[i],i==home.mode);
        String field=switch(state.recommendationSort){
            case AssistRank.SORT_COUNT->"数量";
            case AssistRank.SORT_NAME->"名称";
            default->"置信度";
        };
        sortButton.setText(home.sortChosen?field+(home.descending?" ↓":" ↑"):"默认排序");
        sortButton.setContentDescription(home.sortChosen?"推荐标签排序方式，"+field+(home.descending?"降序":"升序"):
                "推荐标签排序方式，已有标签按置信度，新特征按张数");
        existingButton.setVisibility(home.existingOnly?View.VISIBLE:View.GONE);
        existingButton.setText(home.includeNewInSearch?"全部特征 ×":"仅已有 ×");
        minimumButton.setVisibility(home.minimum>0?View.VISIBLE:View.GONE);
        minimumButton.setText(activity.getString(R.string.assist_minimum_photos,home.minimum));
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
        if(!query.isEmpty()&&terms==null)terms=new SearchTerms(result,translations);
        PageRows snapshot=new PageRows();
        boolean ready=activity.recommendationsLoaded();
        publishing=true;
        recommendationRows.submit(snapshot::build,snapshot.size(),(lines,applyChange)->{
            currentScope=java.util.Collections.unmodifiableList(snapshot.scope);
            viewport.publish(lines,page,ready,applyChange);
            publishing=false;
            if(jumpTo!=null){
                for(int i=0;i<lines.size();i++){
                    if(lines.get(i).key().equals("g:"+jumpTo)){
                        layout.scrollToPositionWithOffset(i+1,0);
                        break;
                    }
                }
                jumpTo=null;
            }
            updateBatchActions();
            activity.afterPublished();
        });
        updateBatchActions();
    }

    /** Search every alias of a mapped target, including features folded into the same displayed row.
     * Created on the first search and invalidated with the ranking or translation preference. */
    private final class SearchTerms {
        final AssistRank.Result result;
        final String[] translations;
        final AssistEngine engine=activity.currentEngine();
        final Map<AssistRank.Row,String> names=new java.util.concurrent.ConcurrentHashMap<>();
        volatile Map<Long,String> aliases;

        SearchTerms(AssistRank.Result result,String[] translations){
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
        final int mode=home.mode, minimum=home.minimum, sorting=state.recommendationSort;
        final int total=activity.currentImages().size();
        final String[] translations=state.translateModelTags?state.translations:null;
        final AssistRank.Result result=activity.currentResult();
        final Map<String,AssistStore.Confirmation> staged=new LinkedHashMap<>(state.staged);
        final Map<String,AssistRank.Row> ignored=new LinkedHashMap<>(state.ignored);
        final List<AssistStore.Rejection> rejections=List.copyOf(state.rejected);
        final List<AssistStore.Ignore> globalIgnores=List.copyOf(state.globalIgnores);
        final Set<String> folded=new HashSet<>(state.browsing.collapsed);
        final boolean known=state.showRecommendations, novel=state.discovery, roles=state.showCharacters,
                artists=state.showArtists, ratings=state.showRatings, newRoles=home.newCharacters, newArtists=home.newArtists,
                showLocal=state.showLocalIgnored, showGlobal=state.showGlobalIgnored, showRejected=state.showRejected;
        final Set<String> hiddenKeys=new HashSet<>(),hiddenFeatures=new HashSet<>(),instant=new HashSet<>();
        final Set<Long> hiddenTags=new HashSet<>();
        final List<AssistRank.Row> scope=new ArrayList<>();
        final List<AssistRecommendationAdapter.Line> lines=new ArrayList<>();

        PageRows(){
            if(shortcuts&&!staged.isEmpty()){
                for(var group:List.of(result.known,result.characters,result.artists))
                    for(var row:group)if(row.tag>0&&activity.workflow().quickAdded(row))instant.add(row.key());
            }
        }

        int size(){
            if(searching&&searchTerms.aliases==null&&!result.links.isEmpty()&&translations!=null)return Integer.MAX_VALUE;
            return (searching?result.links.size():0)+result.known.size()+result.novel.size()+result.characters.size()+result.artists.size()
                    +result.ratings.size()+ignored.size()+globalIgnores.size()+rejections.size();
        }

        boolean matches(String text){
            return text!=null&&normalized(text).contains(term);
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
            group("known","推荐标签",result.known,known,()->state.showRecommendations=!state.showRecommendations);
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
            history();
            return lines;
        }

        int stagedCount(AssistRank.Row row){
            var c=staged.get(row.key());
            return c!=null&&c.tag==row.tag?c.images.size():0;
        }

        void order(List<AssistRank.Row> list,boolean fresh){
            if(list.size()<2)return;
            if(defaultSort&&fresh){
                list.sort(java.util.Comparator.comparingInt((AssistRank.Row r)->r.scores.size()).reversed());
                return;
            }
            if(defaultSort)return;
            java.text.Collator names=java.text.Collator.getInstance(Locale.CHINA);
            names.setStrength(java.text.Collator.PRIMARY);
            java.util.Comparator<AssistRank.Row> byName=java.util.Comparator.comparing((AssistRank.Row r)->r.title,names)
                    .thenComparing(r->r.title);
            java.util.Comparator<AssistRank.Row> byScore=java.util.Comparator.comparingDouble(r->r.scores.mean());
            java.util.Comparator<AssistRank.Row> selected=switch(sorting){
                case AssistRank.SORT_COUNT->java.util.Comparator.comparingInt(r->r.scores.size());
                case AssistRank.SORT_NAME->byName;
                default->byScore;
            };
            if(descending)selected=selected.reversed();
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
            boolean linked=false;
            for(AssistRank.Row row:source){
                if(hiddenKeys.contains(row.key())||hiddenTags.contains(row.tag)
                        ||row.feature!=null&&hiddenFeatures.contains(row.feature.key()))continue;
                if(row.tag>0)linked=true;
                boolean newItem=split&&row.tag<=0;
                if(newItem&&linkedOnly)continue;
                count++;
                if(row.scores.size()<minimum||!AssistHomeState.matches(mode,stagedCount(row)>0)||!matchesRow(row))continue;
                (newItem?fresh:primary).add(row);
            }
            int visible=primary.size()+fresh.size();
            if(visible==0&&(searching||minimum>0||stagedOnly||linkedOnly&&split))return;
            order(primary,pureNew);
            order(fresh,true);
            scope.addAll(primary);
            scope.addAll(fresh);
            boolean open=expanded(section,normal);
            boolean newOnly=split&&!linked&&!fresh.isEmpty();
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
            String reviewed=checked>0?" · 已核对 "+checked+" 张":"";
            String text=row.title+" · "+row.scores.size()+"/"+total+reviewed;
            float proportion=-1f;
            int sort=defaultSort&&fresh?AssistRank.SORT_COUNT:sorting;
            if(showData&&!row.scores.isEmpty()){
                if(sort==AssistRank.SORT_CONFIDENCE&&confidence!=null)
                    proportion=AssistRank.percentValue(rawMean)/100f;
                else if(sort==AssistRank.SORT_COUNT&&total>0)
                    proportion=Math.min(1f,(float)row.scores.size()/total);
            }
            AssistRecommendationAdapter.Extra extra=null;
            if(shortcuts&&row.tag>0&&!section.equals("rating")&&!row.scores.isEmpty()){
                boolean auto=instant.contains(row.key());
                String symbol=checked==0?"＋":auto?"−":"›";
                String hint=checked==0?"加入本批":auto?"撤回快捷加入":"编辑已核对图片";
                extra=new AssistRecommendationAdapter.Extra(symbol,hint+"，"+row.title,
                        checked>0&&!auto?action:guarded(()->activity.workflow().shortcut(row)),null);
            }
            lines.add(new AssistRecommendationAdapter.Line("r:"+section+":"+row.key(),text,false,tint,translated,
                    confidence,action,longPress,proportion,extra));
        }

        void history(){
            var rejected=searching?rejections.stream().filter(r->matches(r.title())||matches(r.feature())).collect(Collectors.toList()):rejections;
            if(!searching||!rejected.isEmpty())addGroup(lines,"rejected","不符合标签 ("+rejected.size()+")",expanded("rejected",showRejected),()->state.showRejected=!state.showRejected);
            if(expanded("rejected",showRejected))for(AssistStore.Rejection rejection:rejected){
                message(lines,"rejected:"+rejection.feature()+":"+rejection.tag(),
                        rejection.title()+" · 不符合 "+rejection.images().size()+" 张",guarded(()->review.restoreRejected(rejection)));
            }
            var local=searching?ignored.values().stream().filter(this::matchesRow).collect(Collectors.toList()):ignored.values();
            if(!searching||!local.isEmpty())addGroup(lines,"localIgnored","本次忽略标签 ("+local.size()+")",expanded("localIgnored",showLocal),()->state.showLocalIgnored=!state.showLocalIgnored);
            if(expanded("localIgnored",showLocal))for(AssistRank.Row row:local){
                message(lines,"localIgnored:"+row.key(),row.title+" · 本次忽略",guarded(()->review.restoreLocalIgnore(row)));
            }
            var global=searching?globalIgnores.stream().filter(r->matches(r.title())||matches(r.feature())).collect(Collectors.toList()):globalIgnores;
            if(!searching||!global.isEmpty())addGroup(lines,"globalIgnored","全局忽略标签 ("+global.size()+")",expanded("globalIgnored",showGlobal),()->state.showGlobalIgnored=!state.showGlobalIgnored);
            if(expanded("globalIgnored",showGlobal))for(AssistStore.Ignore rule:global){
                message(lines,"globalIgnored:"+rule.tag()+":"+rule.feature(),rule.title()+" · 全局忽略",guarded(()->review.restoreGlobalIgnore(rule)));
            }
        }
    }

    private static void message(List<AssistRecommendationAdapter.Line> lines,String key,String title,Runnable click){
        lines.add(new AssistRecommendationAdapter.Line("p:"+key,title,false,0,null,null,click,null));
    }

    private void addGroup(List<AssistRecommendationAdapter.Line> lines,
                          String section,String title,boolean expanded,Runnable toggle){
        addGroup(lines,section,title,expanded,toggle,null);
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
        String label="待应用 "+n+" 项"+(n==0&&!failed?"":"  ›")+
                (status.isEmpty()?"":" · "+status);
        if(!label.contentEquals(confirmed.getText()))confirmed.setText(label);
        confirmed.setEnabled((n>0||failed)&&!applying);
        apply.setEnabled(activity.recommendationsReady()&&n>0);
        apply.setAlpha(apply.isEnabled()?1f:.8f);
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
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "全局忽略标签管理")
                .setOnMenuItemClickListener(i -> { review.manageIgnores(); return true; });
        SubMenu records=m.getMenu().addSubMenu(2, m.getMenu().size()+1,0,"忽略与不符合记录");
        recordItem(records,"本次忽略",state.ignored.size(),"localIgnored",()->state.showLocalIgnored=true);
        recordItem(records,"全局忽略",state.globalIgnores.size(),"globalIgnored",()->state.showGlobalIgnored=true);
        recordItem(records,"不符合标签",state.rejected.size(),"rejected",()->state.showRejected=true);
        menuHeading(m.getMenu(), 3, "显示设置");
        if (activity.currentEngine() == AssistEngine.HARUKA) {
            m.getMenu().add(3, m.getMenu().size() + 1, 0, "翻译模型标签")
                    .setCheckable(true).setChecked(state.translateModelTags).setOnMenuItemClickListener(item -> {
                        state.translateModelTags = !state.translateModelTags;
                        activity.getSharedPreferences("assist", 0).edit().putBoolean("translateModelTags", state.translateModelTags).apply();
                        render();
                        loadTranslations();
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
        sortMenu(m.getMenu().addSubMenu(3,m.getMenu().size()+1,0,"推荐标签排序方式"));
        menuHeading(m.getMenu(),4,"本批操作");
        m.getMenu().add(4,m.getMenu().size()+1,0,"批量加入高置信推荐").setOnMenuItemClickListener(item->{
            if(activity.requireRecommendations()&&pendingSearch==null)activity.workflow().batch("当前筛选结果",filteredRows());
            return true;
        });
        m.getMenu().add(4,m.getMenu().size()+1,0,"撤销上一批标签标注")
                .setOnMenuItemClickListener(item->{undoBatch();return true;});
        m.show();
    }

    private void recordItem(Menu menu,String title,int count,String section,Runnable expand){
        menu.add(title+" · "+count).setEnabled(count>0).setOnMenuItemClickListener(item->{
            expand.run();
            state.browsing.collapsed.remove(section);
            jumpTo=section;
            render();
            return true;
        });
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

    private void sortMenu(Menu menu){
        String[] fields={"置信度","名称","推荐图片数量"};
        for(int n=0;n<6;n++){
            int sort=n%3;
            boolean descending=(sort!=AssistRank.SORT_NAME)==(n<3);
            String label=fields[sort]+(descending?"（降序）":"（升序）");
            menu.add(5,300+n,n,label).setCheckable(true)
                    .setChecked(state.recommendationSort==sort&&home.descending==descending)
                    .setOnMenuItemClickListener(item->{
                        state.recommendationSort=sort;
                        home.sortChosen=true;
                        home.descending=descending;
                        activity.getSharedPreferences("assist",0).edit().putInt("recommendationSort",sort)
                                .putBoolean("recommendationDescending",descending).apply();
                        render();
                        return true;
                    });
        }
        menu.setGroupCheckable(5,true,true);
    }

    private void menuHeading(Menu menu, int group, String text) {
        SpannableString title = new SpannableString(text);
        title.setSpan(new RelativeSizeSpan(.8f), 0, title.length(), 0);
        title.setSpan(new ForegroundColorSpan(activity.getColor(R.color.muted)), 0, title.length(), 0);
        menu.add(group, menu.size() + 1, 0, title).setEnabled(false);
    }

    void chooseEngine() {
        if (AssistScanService.running || review.isAssociationRunning() || activity.isBusy() || applying || !state.staged.isEmpty()) {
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
        if (state.staged.isEmpty() || !activity.requireRecommendations()) return;
        Map<String, AssistStore.Confirmation> selected = new LinkedHashMap<>(state.staged);
        List<AssistStore.Confirmation> pending = new ArrayList<>(selected.values());
        Set<Long> created = new HashSet<>(state.createdTags);
        AssistStore current = activity.currentStore();
        batchWork("正在核对本批标签…", () -> {
            AssistStore.Preview approved=current.preview(pending,created);
            Set<Long> media=new HashSet<>();
            for(var choice:approved.decisions())for(var image:choice.images)media.add(image.id);
            return new Approval(approved,media.size(),remaining(selected,approved.decisions()));
        }, result -> {
            AssistStore.Preview approved=result.preview();
            List<AssistStore.BatchTag> summary=approved.tags();
            if (summary.isEmpty()) { Ui.toast(activity, "没有可新增的标注，原草稿已保留"); activity.refresh(); return; }
            TagUi.confirm(activity, "应用 " + summary.size() + " 项标签",
                    result.media()+" 张图片 · 新增 "+approved.total()+" 条关联"
                            +(approved.skipped()>0?"\n跳过 "+approved.skipped()+" 条，含已标 "+approved.existing()+" 条":"")
                            +"\n本次写入图库，未写入 XMP\n\n"+batchText(summary),
                    () -> {
                        if(!state.staged.equals(selected)||current!=activity.currentStore()){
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
                                selected.forEach((key,old)->{
                                    if(state.staged.get(key)!=old)return;
                                    var remainder=result.remaining().get(key);
                                    if(remainder==null)state.staged.remove(key);
                                    else state.staged.put(key,remainder);
                                });
                                for(var choice:approved.decisions())state.createdTags.remove(choice.tag);
                                activity.workflow().afterApplied();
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

    private record Approval(AssistStore.Preview preview,int media,Map<String,AssistStore.Confirmation> remaining){}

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
            Map<Long,String> sources=new LinkedHashMap<>();
            for(var image:c.images)if(!ids.contains(image.id)){
                keep.add(image);
                String source=c.sources.get(image.id);
                if(source!=null)sources.put(image.id,source);
            }
            if(!keep.isEmpty())remaining.put(key,new AssistStore.Confirmation(c.tag,c.feature,c.name,
                    keep,c.updateMapping,c.tracked?sources:null));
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
