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
import android.widget.ImageButton;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Owns recommendation list presentation, sticky group headers, scan progress, menu, and batch apply/undo. */
final class AssistBatchPresenter {
    private final AssistActivity activity;
    private final AssistStateHolder state;
    private final AssistReviewController review;

    private TextView status;
    private Button scan;
    private ImageButton apply;
    private TextView confirmed;
    private TextView batchStatus;
    private RecyclerView rows;
    private LinearLayoutManager layout;
    private AssistRecommendationAdapter recommendationRows;
    private TextView pinnedGroup;
    private int pinnedPosition = -1;
    private NavigableMap<Integer, String> groups = new TreeMap<>();
    private boolean publishing;
    private String query = "";
    private final Set<String> collapsedSearchGroups = new HashSet<>();
    private final Map<AssistRank.Row, String> rowSearch = new IdentityHashMap<>();
    private AssistRank.Result indexedResult;
    private String[] indexedTranslations;
    private Runnable pendingSearch;

    private final Set<String> hiddenKeys = new HashSet<>();
    private final Set<String> hiddenFeatures = new HashSet<>();
    private final Set<Long> hiddenTags = new HashSet<>();

    private AutoTagStore.Scan scanJob;
    private boolean applying;
    private boolean loadingTranslations;

    AssistBatchPresenter(AssistActivity activity, AssistStateHolder state, AssistReviewController review) {
        this.activity = activity;
        this.state = state;
        this.review = review;
    }

    void bindViews(TextView status,Button scan,ImageButton apply,TextView confirmed,
                   TextView batchStatus,RecyclerView rows,View introduction,TextView pinnedGroup){
        this.status=status;
        this.scan=scan;
        this.apply=apply;
        this.confirmed=confirmed;
        this.batchStatus=batchStatus;
        this.rows=rows;
        this.layout=(LinearLayoutManager)rows.getLayoutManager();
        this.pinnedGroup=pinnedGroup;
        recommendationRows=new AssistRecommendationAdapter(activity,introduction);
        rows.setAdapter(recommendationRows);
        pinnedGroup.setOnClickListener(v->recommendationRows.activate(pinnedPosition,false));
        rows.addOnScrollListener(new RecyclerView.OnScrollListener(){
            @Override public void onScrolled(RecyclerView view,int dx,int dy){updatePinnedGroup();}
        });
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
                        + (engine == AssistEngine.PIXAI ? "此模型识别较慢，建议先试一小批。" : "")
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
            query = next;
            collapsedSearchGroups.clear();
            render(0);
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

    private boolean matches(String text) {
        return text != null && normalized(text).contains(query);
    }

    private boolean matchesRow(AssistRank.Row row) {
        return query.isEmpty() || rowSearch.computeIfAbsent(row, item -> {
            var feature = item.feature;
            if (feature == null) return normalized(item.title);
            String translated = indexedTranslations != null && feature.id >= 0 && feature.id < indexedTranslations.length
                    ? indexedTranslations[feature.id] : null;
            return normalized(item.title + "\n" + feature.label + "\n" + feature.key()
                    + (translated == null ? "" : "\n" + translated));
        }).contains(query);
    }

    private boolean expanded(String section, boolean normal) {
        return query.isEmpty() ? normal : !collapsedSearchGroups.contains(section);
    }

    void render(int groupOffset) {
        AssistRank.Result result=activity.currentResult();
        String[] translations=state.translateModelTags?state.translations:null;
        if(result!=indexedResult||translations!=indexedTranslations){
            indexedResult=result;
            indexedTranslations=translations;
            rowSearch.clear();
        }
        hiddenKeys.clear();
        hiddenFeatures.clear();
        hiddenTags.clear();
        hiddenKeys.addAll(state.ignored.keySet());
        for(var row:state.ignored.values()){
            if(row.tag>0)hiddenTags.add(row.tag);
            if(row.feature!=null){
                hiddenFeatures.add(row.feature.key());
                long target=result.links.getOrDefault(row.feature.key(),0L);
                if(target>0)hiddenTags.add(target);
            }
        }
        for(var rule:state.globalIgnores){
            if(rule.tag()>0)hiddenTags.add(rule.tag());
            else hiddenFeatures.add(rule.feature());
        }

        List<AssistRecommendationAdapter.Line> lines=new ArrayList<>();
        NavigableMap<Integer,String> headers=new TreeMap<>();
        boolean searching = !query.isEmpty();
        int known=(int)result.known.stream().filter(this::visible).count();
        boolean knownOpen = expanded("known", state.showRecommendations);
        if(!searching||known>0)addGroup(lines,headers,"known","推荐标签 ("+known+")",knownOpen,()->state.showRecommendations=!state.showRecommendations);
        if(knownOpen){
            for(AssistRank.Row row:result.known)if(visible(row)){
                append(lines,"known",row,guarded(()->review.chooseKnown(row)));
            }
            if(!searching&&known==0)message(lines,"known:empty","暂无可直接应用的已有标签",null);
        }

        int novel=(int)result.novel.stream().filter(this::visible).count();
        boolean novelOpen = expanded("novel", state.discovery);
        if(!searching||novel>0)addGroup(lines,headers,"novel","发现新特征 ("+novel+")",novelOpen,()->state.discovery=!state.discovery);
        if(novelOpen)for(AssistRank.Row row:result.novel)if(visible(row)){
            append(lines,"novel",row,()->review.discover(row));
        }

        int roles=(int)result.characters.stream().filter(this::visible).count();
        boolean rolesOpen = expanded("char", state.showCharacters);
        if(!searching||roles>0)addGroup(lines,headers,"char","角色候选 ("+roles+")",rolesOpen,()->state.showCharacters=!state.showCharacters);
        if(rolesOpen){
            if(!searching&&roles==0)message(lines,"char:empty","没有把握足够的角色候选",null);
            appendCandidateTypes(lines,"char",result.characters);
        }

        int artists=(int)result.artists.stream().filter(this::visible).count();
        boolean artistsOpen = expanded("artist", state.showArtists);
        if(!searching||artists>0)addGroup(lines,headers,"artist","画师候选 ("+artists+")",artistsOpen,()->state.showArtists=!state.showArtists);
        if(artistsOpen){
            if(!activity.currentEngine().supportsArtists()){
                if(!searching)message(lines,"artist:switch","切换到 Haruka 或 PixAI",guarded(this::chooseEngine));
            }else if(artists==0){
                if(!searching)message(lines,"artist:note","没有把握足够的画师候选",null);
            }else{
                appendCandidateTypes(lines,"artist",result.artists);
                if(!searching)message(lines,"artist:note","按画风推测，请核对署名或来源",null);
            }
        }

        int ratings=(int)result.ratings.stream().filter(this::visible).count();
        boolean ratingsOpen = expanded("rating", state.showRatings);
        if(!searching||ratings>0)addGroup(lines,headers,"rating","分级候选 ("+ratings+")",ratingsOpen,()->state.showRatings=!state.showRatings);
        if(ratingsOpen){
            if(!searching&&ratings==0)message(lines,"rating:empty","暂无 R15 / R16 / R18 候选",null);
            for(AssistRank.Row row:result.ratings)if(visible(row)){
                append(lines,"rating",row,guarded(()->review.discover(row)));
            }
        }

        var rejected=searching?state.rejected.stream().filter(r->matches(r.title())||matches(r.feature())).collect(Collectors.toList()):state.rejected;
        if(!searching||!rejected.isEmpty())addGroup(lines,headers,"rejected","不符合标签 ("+rejected.size()+")",expanded("rejected",state.showRejected),()->state.showRejected=!state.showRejected);
        if(expanded("rejected",state.showRejected))for(AssistStore.Rejection rejection:rejected){
            message(lines,"rejected:"+rejection.feature()+":"+rejection.tag(),
                    rejection.title()+" · 不符合 "+rejection.images().size()+" 张",guarded(()->review.restoreRejected(rejection)));
        }
        var local=searching?state.ignored.values().stream().filter(this::matchesRow).collect(Collectors.toList()):state.ignored.values();
        if(!searching||!local.isEmpty())addGroup(lines,headers,"localIgnored","本次忽略标签 ("+local.size()+")",expanded("localIgnored",state.showLocalIgnored),()->state.showLocalIgnored=!state.showLocalIgnored);
        if(expanded("localIgnored",state.showLocalIgnored))for(AssistRank.Row row:local){
            message(lines,"localIgnored:"+row.key(),row.title+" · 本次忽略",guarded(()->review.restoreLocalIgnore(row)));
        }
        var global=searching?state.globalIgnores.stream().filter(r->matches(r.title())||matches(r.feature())).collect(Collectors.toList()):state.globalIgnores;
        if(!searching||!global.isEmpty())addGroup(lines,headers,"globalIgnored","全局忽略标签 ("+global.size()+")",expanded("globalIgnored",state.showGlobalIgnored),()->state.showGlobalIgnored=!state.showGlobalIgnored);
        if(expanded("globalIgnored",state.showGlobalIgnored))for(AssistStore.Ignore rule:global){
            message(lines,"globalIgnored:"+rule.tag()+":"+rule.feature(),rule.title()+" · 全局忽略",guarded(()->review.restoreGlobalIgnore(rule)));
        }
        if(searching&&lines.isEmpty())message(lines,"search:empty","没有匹配的推荐标签",null);

        publishing=true;
        recommendationRows.submit(lines,applyChange->{
            int first=layout.findFirstVisibleItemPosition();
            View anchor=layout.findViewByPosition(first);
            int top=anchor==null?0:layout.getDecoratedTop(anchor)-rows.getPaddingTop();
            int target=groupOffset>=0?groupOffset:resolveAnchor(first,recommendationRows.lines(),lines);
            groups=headers;
            applyChange.run();
            if(target>=0)layout.scrollToPositionWithOffset(Math.min(target,recommendationRows.getItemCount()-1),groupOffset>=0?0:top);
            publishing=false;
            updateBatchActions();
            rows.post(this::updatePinnedGroup);
            activity.afterPublished();
        });
        updateBatchActions();
    }

    private static int resolveAnchor(int first,List<AssistRecommendationAdapter.Line> before,List<AssistRecommendationAdapter.Line> next){
        if(first<=0)return first;
        int index=first-1;
        if(index>=before.size())return first;
        Map<String,Integer> positions=new HashMap<>(next.size());
        for(int i=0;i<next.size();i++)positions.put(next.get(i).key(),i+1);
        Integer exact=positions.get(before.get(index).key());
        if(exact!=null)return exact;
        for(int d=1;d<=6;d++){
            if(index+d<before.size()){
                Integer forward=positions.get(before.get(index+d).key());
                if(forward!=null)return forward;
            }
            if(index-d>=0){
                Integer previous=positions.get(before.get(index-d).key());
                if(previous!=null)return previous;
            }
        }
        return first;
    }

    private Runnable guarded(Runnable action){
        return ()->{if(activity.requireRecommendations())action.run();};
    }

    private boolean visible(AssistRank.Row row) {
        return !hiddenKeys.contains(row.key()) && !hiddenTags.contains(row.tag)
                && (row.feature == null || !hiddenFeatures.contains(row.feature.key())) && matchesRow(row);
    }

    private void appendCandidateTypes(List<AssistRecommendationAdapter.Line> lines,String section,List<AssistRank.Row> candidates){
        List<AssistRank.Row> reviewOnly=new ArrayList<>(), newTags=new ArrayList<>();
        for(AssistRank.Row row:candidates)if(visible(row)){
            (row.tag>0?reviewOnly:newTags).add(row);
        }
        appendCandidateType(lines,section,"review","待核对",reviewOnly);
        appendCandidateType(lines,section,"new","未添加",newTags);
    }

    private void appendCandidateType(List<AssistRecommendationAdapter.Line> lines,String section,
                                     String kind,String title,List<AssistRank.Row> candidates){
        if(candidates.isEmpty())return;
        lines.add(new AssistRecommendationAdapter.Line("sub:"+section+":"+kind,title,false,0,null,null,null,null));
        for(AssistRank.Row row:candidates)append(lines,section,row,guarded(()->review.discover(row)));
    }

    private void append(List<AssistRecommendationAdapter.Line> lines,String section,AssistRank.Row row,
                        Runnable action){
        int tintEnd=row.tag>0?row.title.length():0;
        Runnable longPress=row.tag>0?guarded(()->{
            activity.persistReviewDraft();
            TagUi.openTagGallery(activity,rows,row.tag,row.title);
        }):null;
        String translated=null;
        if(tintEnd==0&&state.translateModelTags&&activity.currentEngine()==AssistEngine.HARUKA
                &&state.translations!=null&&row.feature!=null&&(AssistRank.selectable(row.feature)||AssistRank.role(row.feature))){
            String reference=state.translations[row.feature.id];
            if(reference!=null&&!reference.equals(row.title))translated=reference;
        }
        String confidence=state.showConfidence&&AssistReviewController.scoredCandidate(row)
                ?AssistRank.percent(row.scores.mean()):null;
        AssistStore.Confirmation confirmation=state.staged.get(row.key());
        String reviewed=confirmation!=null&&confirmation.tag==row.tag&&!confirmation.images.isEmpty()
                ?" · 已核对 "+confirmation.images.size()+" 张":"";
        String text=row.title+" · "+row.scores.size()+"/"+activity.currentImages().size()+reviewed;
        lines.add(new AssistRecommendationAdapter.Line("r:"+section+":"+row.key(),text,false,tintEnd,translated,confidence,action,longPress));
    }

    private static void message(List<AssistRecommendationAdapter.Line> lines,String key,String title,Runnable click){
        lines.add(new AssistRecommendationAdapter.Line("p:"+key,title,false,0,null,null,click,null));
    }

    private void addGroup(List<AssistRecommendationAdapter.Line> lines,Map<Integer,String> headers,
                          String section,String title,boolean expanded,Runnable toggle){
        int position=lines.size()+1;
        String text=(expanded?"▾ ":"▸ ")+title;
        headers.put(position,text);
        lines.add(new AssistRecommendationAdapter.Line("g:"+section,text,true,0,null,null,()->{
            int first=layout.findFirstVisibleItemPosition();
            View heading=layout.findViewByPosition(position);
            boolean aboveTop=position<first||(heading!=null&&layout.getDecoratedTop(heading)<rows.getPaddingTop());
            if(query.isEmpty())toggle.run();
            else if(expanded)collapsedSearchGroups.add(section);
            else collapsedSearchGroups.remove(section);
            render(expanded&&aboveTop?position:-1);
        },null));
    }

    private void updatePinnedGroup(){
        if(pinnedGroup==null)return;
        int first=layout.findFirstVisibleItemPosition();
        var group=groups.floorEntry(first);
        int listTop=rows.getPaddingTop();
        View firstRow=layout.findViewByPosition(first);
        if(group==null||firstRow==null||(first==group.getKey()&&layout.getDecoratedTop(firstRow)>=listTop)){
            pinnedPosition=-1;
            pinnedGroup.setVisibility(View.INVISIBLE);
            return;
        }
        pinnedPosition=group.getKey();
        if(!group.getValue().contentEquals(pinnedGroup.getText()))pinnedGroup.setText(group.getValue());
        pinnedGroup.setVisibility(View.VISIBLE);
        Integer next=groups.higherKey(group.getKey());
        View nextHeader=next==null?null:layout.findViewByPosition(next);
        int height=Math.max(Ui.dp(activity,44),pinnedGroup.getHeight());
        int pushed=nextHeader==null?0:Math.min(0,layout.getDecoratedTop(nextHeader)-listTop-height);
        pinnedGroup.setTranslationY(listTop+pushed);
    }

    void updateBatchActions() {
        long n = state.staged.values().stream().filter(c -> !c.images.isEmpty()).map(c -> c.name).distinct().count();
        confirmed.setText("已确认标签 · " + n + " 项");
        apply.setEnabled(activity.recommendationsReady() && n > 0);
        apply.setAlpha(apply.isEnabled() ? 1f : .4f);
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
                    if (state.translateModelTags && activity.currentEngine() == AssistEngine.HARUKA) render(-1);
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
        menuHeading(m.getMenu(), 1, "模型配置");
        m.getMenu().add(1, m.getMenu().size() + 1, 0, "模型任务管理")
                .setOnMenuItemClickListener(i -> { activity.startActivity(new Intent(activity, ModelTasksActivity.class)); return true; });
        m.getMenu().add(1, m.getMenu().size() + 1, 0, "切换识别模型")
                .setOnMenuItemClickListener(i -> { chooseEngine(); return true; });
        if (BuildConfig.MODEL_ACCEL) {
            m.getMenu().add(1, m.getMenu().size() + 1, 0, "模型加速配置")
                    .setOnMenuItemClickListener(i -> { TagInference.settings(activity); return true; });
        }
        menuHeading(m.getMenu(), 2, "全局");
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "图库-模型标签映射")
                .setOnMenuItemClickListener(i -> {
                    if (activity.requireRecommendations()) AssistMappingManager.open(activity, activity.currentStore(), activity::definitionChanged);
                    return true;
                });
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "全局忽略标签管理")
                .setOnMenuItemClickListener(i -> { review.manageIgnores(); return true; });
        if (activity.currentEngine() == AssistEngine.HARUKA) {
            m.getMenu().add(2, m.getMenu().size() + 1, 0, "翻译模型标签")
                    .setCheckable(true).setChecked(state.translateModelTags).setOnMenuItemClickListener(item -> {
                        state.translateModelTags = !state.translateModelTags;
                        activity.getSharedPreferences("assist", 0).edit().putBoolean("translateModelTags", state.translateModelTags).apply();
                        render(-1);
                        loadTranslations();
                        return true;
                    });
        }
        m.getMenu().add(2, m.getMenu().size() + 1, 0, "显示置信度")
                .setCheckable(true).setChecked(state.showConfidence).setOnMenuItemClickListener(item -> {
                    state.showConfidence = !state.showConfidence;
                    activity.getSharedPreferences("assist", 0).edit().putBoolean("showConfidence", state.showConfidence).apply();
                    render(-1);
                    return true;
                });
        menuHeading(m.getMenu(), 3, "对当前所选图片操作");
        m.getMenu().add(3, m.getMenu().size() + 1, 0, "撤销上一批标签标注")
                .setOnMenuItemClickListener(i -> { undoBatch(); return true; });
        SubMenu sorting = m.getMenu().addSubMenu(3, m.getMenu().size() + 1, 0, "推荐标签排序方式");
        String[] sortLabels = {"置信度（降序）", "名称（升序）", "推荐图片数量（降序）"};
        for (int n = 0; n < sortLabels.length; n++) {
            final int value = n;
            sorting.add(4, 300 + n, n, sortLabels[n]).setCheckable(true).setChecked(state.recommendationSort == n)
                    .setOnMenuItemClickListener(item -> {
                        state.recommendationSort = value;
                        activity.getSharedPreferences("assist", 0).edit().putInt("recommendationSort", value).apply();
                        AssistRank.order(activity.currentResult(), value);
                        render(-1);
                        return true;
                    });
        }
        sorting.setGroupCheckable(4, true, true);
        m.show();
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
        batchWork("正在核对本批标签…", () -> current.preview(pending, created), approved -> {
            List<AssistStore.BatchTag> summary=approved.tags();
            if (summary.isEmpty()) { Ui.toast(activity, "没有可新增的标注"); activity.refresh(); return; }
            TagUi.confirm(activity, "应用 " + summary.size() + " 项标签",
                    "将已确认标签保存到图库数据库，元数据未写入磁盘\n\n" + batchText(summary),
                    () -> batchWork("正在应用标签…", () -> {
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
                        selected.forEach(state.staged::remove);
                        activity.persistReviewDraft();
                        if (n > 0) {
                            for (AssistStore.Confirmation choice : pending) state.createdTags.remove(choice.tag);
                            activity.reportChange();
                        }
                        render(-1);
                        Ui.toast(activity, n > 0 ? "元数据已保存" : "没有可新增的标注");
                        activity.refresh();
                    }));
        });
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
