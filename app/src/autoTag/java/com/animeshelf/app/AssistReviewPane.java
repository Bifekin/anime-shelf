package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.IntConsumer;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.AssistRank.Row;
import static com.animeshelf.app.AssistCheckSelection.*;

/** Both detailed and sequential reviews share one flat grid, one set of selection rules. */
final class AssistReviewPane {
    final AssistWorkflow flow;
    final AssistActivity a;
    final AssistImageSheet sheet;
    final SharedPreferences prefs;
    final TextView context,empty;
    private final ImageButton menu;
    private final boolean quick;
    private final PictureBookmarks.Scope bookmarkScope;
    private final SearchWrap navigation;
    private boolean opened,attached;
    private int shownStep=-1;
    private String shownStatus;
    private boolean confirmed;
    private boolean returned,pressedNext;
    private long lastIndirectNext=-1;
    boolean loading;
    int version;
    AssistSelectionIndex index;
    Row row;
    AssistWorkflow.Target target;
    AssistCheckSelection check;
    private Button primary;
    private TextView filter;
    private boolean rating,unmapped;
    private String stage;
    private int alreadySelected,retainedOutside;

    AssistReviewPane(AssistWorkflow flow,AssistDialogs.Navigator nav,AssistImageSheet preview){
        this.flow=flow;a=flow.a;quick=flow.active();
        bookmarkScope=PictureBookmarks.reviewScope(a);
        prefs=a.getSharedPreferences("assist",0);
        opened=preview!=null;
        sheet=opened?preview:new AssistImageSheet(a,"核对标签",List.of(),new LinkedHashSet<>(),id->{}).browseProgress();
        sheet.navigation=nav;
        sheet.thumbnails.selectable(true);
        sheet.pane=this;
        nav.closed=flow::closed;
        LinearLayout header=(LinearLayout)sheet.heading.getParent();
        menu=ToolbarIcons.button(a,"moreHorizontal","核对选项",this::options);
        header.addView(menu,1);
        context=Ui.muted(a,"");
        context.setTextSize(12);
        context.setPadding(0,dp(4),0,0);
        sheet.body.addView(context,0);
        empty=Ui.muted(a,"");
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0,dp(14),0,dp(14));
        empty.setVisibility(View.GONE);
        sheet.body.addView(empty,sheet.body.indexOfChild(sheet.grid));
        sheet.more.setVisibility(View.GONE);
        sheet.count.setTextSize(12);
        sheet.count.setPadding(0,0,0,dp(6));
        sheet.actions.setPadding(0,dp(6),0,0);
        var config=a.getResources().getConfiguration();
        if(config.screenWidthDp>config.screenHeightDp&&config.screenHeightDp<500){
            // Leave enough height for at least one complete row including both score badges.
            int spans=Math.min(7,Math.max(4,config.screenWidthDp/136));
            ((androidx.recyclerview.widget.GridLayoutManager)sheet.grid.getLayoutManager()).setSpanCount(spans);
        }else if(quick){
            int spans=Math.min(6,Math.max(3,config.screenWidthDp/152));
            ((androidx.recyclerview.widget.GridLayoutManager)sheet.grid.getLayoutManager()).setSpanCount(spans);
        }
        if(quick){
            // Keep Previous and Skip anchored even when the primary action changes width.
            sheet.quickRow.removeView(sheet.more);
            sheet.more.setIncludeFontPadding(true);
            navigation=new SearchWrap(a,Gravity.START,8);
            LinearLayout footer=new LinearLayout(a);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.setPadding(0,dp(6),0,0);
            int slot=sheet.body.indexOfChild(sheet.actions);
            sheet.body.removeView(sheet.actions);
            sheet.actions.setPadding(0,0,0,0);
            footer.addView(navigation,new LinearLayout.LayoutParams(-2,-2));
            footer.addView(sheet.actions,new LinearLayout.LayoutParams(0,-2,1));
            sheet.body.addView(footer,slot,new LinearLayout.LayoutParams(-1,-2));
            sheet.dialog.setCanceledOnTouchOutside(false);
        }else navigation=null;
    }
    private int dp(int v){return Ui.dp(a,v);}
    boolean fullScreen(){return quick;}
    void fit(){
        Window w=sheet.dialog.getWindow();
        if(w==null)return;
        if(!attached){
            // The alert's custom panel wraps its content. Attach the single weighted layout
            // directly to the window so filtering never moves the confirmation row.
            if(sheet.body.getParent() instanceof ViewGroup parent)parent.removeView(sheet.body);
            int surface=GalleryTone.of(a).page;
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(surface));
            // The full-screen review borrows the page image, never the content below it.
            Ui.themeSheet(sheet.body,surface);
            Ui.themeText(sheet.heading,surface);
            Ui.themeText(sheet.count,surface);
            Ui.themeText(context,surface);
            Ui.themeText(empty,surface);
            // fitsSystemWindows replaces the content padding. Add only unconsumed insets
            // to fixed gutters instead, including on the second dispatch after rotation.
            int gutter=dp(12);
            sheet.body.setPadding(gutter,gutter,gutter,gutter);
            sheet.body.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets safe;
                if(android.os.Build.VERSION.SDK_INT>=30){
                    safe=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()
                            |WindowInsets.Type.mandatorySystemGestures());
                }else{
                    safe=android.graphics.Insets.max(insets.getSystemWindowInsets(),insets.getMandatorySystemGestureInsets());
                }
                v.setPadding(gutter+safe.left,gutter+safe.top,gutter+safe.right,gutter+safe.bottom);
                return insets;
            });
            w.setContentView(sheet.body,new ViewGroup.LayoutParams(-1,-1));
            sheet.body.requestApplyInsets();
            attached=true;
        }
        int width=a.getResources().getConfiguration().screenWidthDp>920?dp(920):ViewGroup.LayoutParams.MATCH_PARENT;
        w.setLayout(width,ViewGroup.LayoutParams.MATCH_PARENT);
    }
    void startLoading(String group){
        sheet.heading.setText(a.getString(R.string.assist_quick_group,group));
        context.setVisibility(View.GONE);
        loading("正在准备图片…");
        sheet.show(sheet.navigation);
        opened=true;
    }
    void remember(){
        if(check==null||loading)return;
        var first=sheet.grid.anchor();
        if(first!=null){check.anchor=first.id();check.offset=first.offset();}
    }
    void suspendNavigation(){
        returned=true;
        pressedNext=false;
        lastIndirectNext=-1;
        sheet.dialog.getWindow().getDecorView().cancelPendingInputEvents();
        sheet.grid.stopScroll();
        remember();
        // Invalidate both halves of a press. A posted performClick can outlive its window.
        for(LinearLayout group:List.of(navigation,sheet.actions)){
            for(int i=0;i<group.getChildCount();i++){
                View button=group.getChildAt(i);
                button.cancelLongPress();
                button.setPressed(false);
                button.setEnabled(false);
            }
        }
    }
    void restoreNavigation(){
        if(loading){
            sheet.actions.removeAllViews();
            navigationButtons();
            action("重试",true,flow::retry);
        }else{
            bindActions();
            count();
        }
    }
    void preparing(String label){
        // Foreground validation already hid this grid. Keep a single stable placeholder.
        if(quick&&loading&&shownStep==flow.memory.open.at&&navigation.getChildCount()==0)return;
        loading("正在准备「"+label+"」…");
    }
    void loading(String text){
        version++;
        loading=true;
        menu.setEnabled(false);
        sheet.grid.setVisibility(View.INVISIBLE);
        sheet.grid.hideProgress();
        sheet.quickRow.setVisibility(View.GONE);
        sheet.actions.removeAllViews();
        if(quick)navigation.removeAllViews();
        primary=null;
        if(quick&&flow.active()&&shownStep!=flow.memory.open.at){
            var route=flow.memory.open;
            shownStep=route.at;
            context.setVisibility(View.VISIBLE);
            context.setText(a.getString(R.string.assist_quick_step,route.group,route.at+1,route.keys.size()));
            String key=route.keys.get(route.at);
            var item=route.frozen.get(key);
            if(item==null)item=flow.resolve(key);
            String label=item==null?"当前候选":item.title;
            sheet.heading.setText(label);
            sheet.heading.setContentDescription(label);
            sheet.copyTitle(label,true);
        }
        sheet.count.setText(text);
        empty.setVisibility(View.GONE);
    }
    void failed(String error){
        unavailable(a.getString(R.string.assist_read_error,error));
    }
    void unavailable(String message){
        loading(message);
        if(quick&&flow.active())navigationButtons();
        action("重试",true,flow::retry);
    }
    private void navigationButtons(){
        navigation.removeAllViews();
        Button previous=action(navigation,"上一项",false,()->{
            lastIndirectNext=-1;
            flow.move(-1,false);
        });
        previous.setEnabled(flow.memory.open.at>0);
        previous.setAlpha(previous.isEnabled()?1:.45f);
        pressedNext=false;
        Button next=action(navigation,"下一项",false,this::next);
        next.setContentDescription("下一项，暂不确认当前标签");
        if(returned)observePress(next);
    }
    // These observers never consume or synthesize a click. The platform Button must remain
    // the sole caller of performClick for touch, keyboard and accessibility activation.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void observePress(Button next){
        next.setOnTouchListener((v,event)->{
            if(v.getParent()==navigation){
                if(event.getActionMasked()==MotionEvent.ACTION_DOWN)pressedNext=true;
                if(event.getActionMasked()==MotionEvent.ACTION_CANCEL)pressedNext=false;
            }
            return false;
        });
        next.setOnKeyListener((v,key,event)->{
            if(v.getParent()==navigation&&event.getAction()==KeyEvent.ACTION_DOWN&&event.getRepeatCount()==0
                    &&(key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_SPACE))
                pressedNext=true;
            return false;
        });
    }
    private void next(){
        // One activation per item is not enough: an unsolicited burst can target successive
        // newly bound buttons. Coalesce only indirect repeats following a task switch.
        if(returned&&!pressedNext){
            long now=android.os.SystemClock.uptimeMillis(),previous=lastIndirectNext;
            lastIndirectNext=now;
            if(previous>=0&&now-previous<ViewConfiguration.getDoubleTapTimeout())return;
        }else lastIndirectNext=-1;
        flow.move(1,false);
    }
    void bind(Row row,AssistWorkflow.Target target,AssistStore.ReviewImages result,AssistCheckSelection edit){
        version++;loading=false;menu.setEnabled(true);
        this.row=row;this.target=target;this.check=edit;this.index=a.index();
        stage=AssistRank.rowKey(target.id(),row.feature);
        rating=AssistRank.ratingCandidate(row.feature);
        unmapped=target.id()==0&&!rating;
        sheet.checked=edit.selected;
        sheet.thumbnails.matchScore(flow.state.showConfidence&&row.scores.hasPersonal()?row.scores::fit:null);
        sheet.existing=new HashSet<>(result.tagged());
        sheet.images.clear();sheet.images.addAll(result.eligible());
        updateRetained();
        updateExisting();

        String label=target.label();
        if(quick){
            shownStatus=null;
            var prior=flow.state.staged.get(stage);
            confirmed=prior!=null&&flow.memory.quickConfirmed.contains(prior)
                    &&(target.id()==row.tag||flow.memory.open.confirmed.contains(row.key()));
            updateStep();
        }else context.setVisibility(View.GONE);
        if(row.scores.hasPersonal()){
            context.setVisibility(View.VISIBLE);
            if(!quick)context.setText(sourceSummary(row));
        }
        bindTitle(label);
        sheet.editInViewer(id->flow.review.openReviewViewer(sheet,flow.review.reviewKey(stage,label),label,id));
        sheet.more.setVisibility(View.GONE);
        sheet.more.setOnClickListener(null);
        if(!unmapped)flow.review.loadRemaining(sheet,row,target.id(),row.feature==null?null:row.feature.key());
        sheet.quickActions.removeAllViews();
        sheet.quickActions.setVisibility(View.VISIBLE);
        sheet.quickRow.setVisibility(View.VISIBLE);
        quickButton("全选",()->{check.all(sheet.thumbnails.items(),true);refreshChecks();});
        quickButton("清空",()->{check.all(sheet.thumbnails.items(),false);refreshChecks();});
        if(!rating&&hasScores()){
            TextView high=quickButton("高置信",()->{
                check.high(sheet.thumbnails.items(),row,threshold());
                refreshChecks();
            });
            high.setContentDescription("按当前显示范围选取置信度至少 "+threshold()+"%，长按更改");
            high.setOnLongClickListener(v->{choosePercent("单项高置信阈值",threshold(),p->{
                prefs.edit().putInt("singleConfidence",p).apply();
                high.setContentDescription("按当前显示范围选取置信度至少 "+p+"%，长按更改");
                Ui.toast(a,"高置信阈值已设为 "+p+"%");
            });return true;});
        }
        filter=quickButton("筛选",this::filters);
        if(quick)sheet.quickActions.addView(sheet.more,new LinearLayout.LayoutParams(-2,-2));
        bindActions();
        order();
        check.sample(sheet.images,row);
        render(true,check.anchor,check.offset);
        if(!opened){opened=true;sheet.show(sheet.navigation);}
        else sheet.sizeGrid();
    }
    private void bindActions(){
        sheet.actions.removeAllViews();
        primary=null;
        if(quick)navigationButtons();
        if(unmapped){
            action("关联已有",false,this::associate);
            action("新建标签",true,this::create);
        }else{
            if(!quick){
                action("不符合",false,this::correction);
                if(target.id()==row.tag){
                    Button ignore=action("忽略标签",false,()->{});
                    ignore.setOnClickListener(v->flow.review.ignoreMenu(row,rating,v,sheet.dialog::dismiss));
                }
            }
            primary=action(quick?"确认并继续":"加入本批",true,()->flow.confirm(this));
        }
    }

    Integer rawScore(long id){
        if(!flow.state.showConfidence||rating||row==null)return null;
        int score=row.scores.rawScore(id);
        return score<0?null:score;
    }
    private int threshold(){return prefs.getInt("singleConfidence",80);}
    private boolean hasScores(){
        return row.scores.rawCount()>0;
    }
    static String sourceSummary(Row row){
        int models=row.scores.rawCount(),total=row.scores.size(),personal=0;
        for(int i=0;i<total;i++)if(row.scores.fitAt(i)>=0)personal++;
        if(models==0)return "个性化推荐 · "+personal+" 张";
        return "模型 "+models+" · 个性化 "+personal+" · 重合 "+(models+personal-total)+" · 共 "+total+" 张";
    }
    private void updateStep(){
        String status=check.manual?(confirmed?"已确认 · 修改待确认":"调整待确认"):confirmed?"已确认":"待确认";
        if(status.equals(shownStatus))return;
        shownStatus=status;
        var route=flow.memory.open;
        var line=new SpannableStringBuilder(a.getString(R.string.assist_quick_step,route.group,route.at+1,route.keys.size()));
        line.append("  ·  ");
        if(confirmed&&!check.manual)
            line.append(status,new ForegroundColorSpan(GalleryPalette.accent(a)),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        else line.append(status);
        if(row.scores.hasPersonal())line.append(row.scores.rawCount()>0?" · 混合":" · 个性化");
        context.setVisibility(View.VISIBLE);
        context.setText(line);
    }
    private void bindTitle(String label){
        String translated=unmapped&&flow.state.translateModelTags?translation():"";
        var title=new SpannableStringBuilder(label);
        if(!translated.isEmpty()&&!translated.equals(label)){
            title.append("  ");
            int start=title.length();
            title.append(translated);
            title.setSpan(new RelativeSizeSpan(.8f),start,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            title.setSpan(new ForegroundColorSpan(a.getColor(R.color.muted)),start,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if(!quick)title.append(unmapped?" · 尚未关联":" · 核对标签");
        sheet.heading.setText(title);
        sheet.heading.setContentDescription(title.toString());
        sheet.copyTitle(label,quick);
    }
    private String translation(){
        String[] words=flow.state.translations;
        int id=row.feature==null?-1:row.feature.id;
        return words!=null&&id>=0&&id<words.length&&words[id]!=null?words[id]:"";
    }
    private TextView quickButton(String text,Runnable fn){
        TextView button=new TextView(a);button.setText(text);button.setFocusable(true);
        int bound=version;
        button.setOnClickListener(v->{if(bound==version&&!loading)fn.run();});ActionStyle.choice(button,false);
        if(quick)button.setIncludeFontPadding(true);
        sheet.quickActions.addView(button,new LinearLayout.LayoutParams(-2,-2));
        return button;
    }
    private Button action(String text,boolean accent,Runnable fn){
        return action(sheet.actions,text,accent,fn);
    }
    private Button action(LinearLayout container,String text,boolean accent,Runnable fn){
        Button button=AssistDialogs.button(a,text);
        if(accent)ActionStyle.primary(button);
        else ActionStyle.compactSize(button,0,34);
        if(quick){
            button.setIncludeFontPadding(true);
            button.setSingleLine(false);
            button.setMaxLines(2);
        }
        int bound=version;
        button.setOnClickListener(v->{
            if(bound==version&&v.getParent()==container&&v.isEnabled()&&sheet.navigation.top(sheet.dialog))fn.run();
        });
        container.addView(button,new LinearLayout.LayoutParams(-2,-2));
        return button;
    }
    private void order(){
        if(check.order==LIBRARY||rating)sheet.images.sort(Comparator.comparingInt(m->index.position(m.id)));
        else index.sort(sheet.images,row,check.order==LOW_FIRST);
    }
    private void render(boolean reorder,long anchor,int offset){
        List<MediaItem> visible=new ArrayList<>();
        int position=-1;
        for(MediaItem image:sheet.images){
            if(image.id==anchor)position=visible.size();
            if(check.matches(image,row,sheet.existing))visible.add(image);
        }
        if(reorder)sheet.thumbnails.replace(visible);else sheet.thumbnails.show(visible);
        if(!visible.isEmpty()){
            int to=position<0?0:Math.min(position,visible.size()-1);
            ((androidx.recyclerview.widget.GridLayoutManager)sheet.grid.getLayoutManager())
                    .scrollToPositionWithOffset(to,position<0?0:offset);
        }
        sheet.grid.setVisibility(visible.isEmpty()?View.GONE:View.VISIBLE);
        if(visible.isEmpty())sheet.grid.hideProgress();
        if(quick)empty.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));
        empty.setVisibility(visible.isEmpty()?View.VISIBLE:View.GONE);
        empty.setText(check.hasFilter()?"没有符合条件的图片 · 清除筛选":"暂无可核对的图片");
        empty.setOnClickListener(check.hasFilter()?v->clear():null);
        if(opened&&!quick)sheet.sizeGrid();
        ActionStyle.choice(filter,check.hasFilter());
        if(quick)filter.setIncludeFontPadding(true);
        filter.setText(check.hasFilter()?(check.sample>0?"抽查":check.below>0?"低于 "+check.below+"%":
                check.filter==UNTAGGED?"仅未标":check.filter==SELECTED?"仅已选":"仅未选"):"筛选");
        filter.setContentDescription("筛选");
        if(android.os.Build.VERSION.SDK_INT>=30){
            String state=check.filter==SELECTED?"仅已选":check.filter==UNSELECTED?"仅未选":
                    check.filter==UNTAGGED?"仅未标":"全部图片";
            filter.setStateDescription(state+(check.sample>0?"，抽查":check.below>0?"，低于 "+check.below+"%":""));
        }
        count();
    }
    private void refresh(boolean reorder){
        remember();
        if(reorder)order();
        render(reorder,check.anchor,check.offset);
    }
    private void refreshChecks(){
        updateExisting();
        if(check.filter==SELECTED||check.filter==UNSELECTED)refresh(false);
        sheet.thumbnails.checksChanged();
        count();
    }
    private void updateExisting(){
        alreadySelected=0;
        for(Long id:sheet.existing)if(check.selected.contains(id))alreadySelected++;
    }
    // Mirror confirm(): merged decisions from another source can have members outside this grid.
    private void updateRetained(){
        retainedOutside=0;
        var prior=flow.state.staged.get(stage);
        if(prior==null||prior.tag!=target.id())return;
        Set<Long> shown=new HashSet<>();
        for(MediaItem image:sheet.images)shown.add(image.id);
        for(MediaItem image:prior.images)
            if(!shown.contains(image.id)&&!check.excluded.contains(image.id))retainedOutside++;
    }
    void count(){
        if(check==null||loading)return;
        if(quick)updateStep();
        int n=check.selected.size(),display=sheet.thumbnails.getItemCount();
        int pending=n-alreadySelected+retainedOutside;
        String text="已选 "+n+" / "+sheet.images.size()+" 张";
        if(check.hasFilter())text+=" · 当前显示 "+display+" 张";
        else if(row.scores.hasPersonal())text+=" · 点此查看推荐依据";
        else if(!quick)text+=" · 点按勾选，长按看大图";
        if(!sheet.existing.isEmpty()||retainedOutside!=0){
            text+="\n本批 "+pending+" 张";
            if(alreadySelected>0)text+=" · 已标 "+alreadySelected+" 张不重复加入";
            if(retainedOutside>0)text+=" · 含已暂存的其他 "+retainedOutside+" 张";
        }
        sheet.count.setText(text);
        sheet.count.setOnClickListener(row.scores.hasPersonal()?v->showEvidence():null);
        sheet.count.setClickable(row.scores.hasPersonal());
        if(primary!=null){
            boolean remove=pending==0&&flow.state.staged.containsKey(stage);
            boolean compact=a.getResources().getConfiguration().screenWidthDp<370
                    ||a.getResources().getConfiguration().fontScale>1.15f;
            primary.setEnabled(pending>0||remove);
            primary.setText(remove?"移出本批":pending==0?"无新增":!quick?"加入本批":compact?"确认并继续":"确认 "+pending+" 张并继续");
            primary.setContentDescription(remove?"移出本批":pending==0?"无新增":"确认本项 "+pending+" 张"+(quick?"并继续":""));
        }
    }
    void toggle(int position,long id){
        if(loading)return;
        check.toggle(id,!check.selected.contains(id));
        if(sheet.existing.contains(id))alreadySelected+=check.selected.contains(id)?1:-1;
        if(check.filter==SELECTED||check.filter==UNSELECTED){
            var first=sheet.grid.anchor();
            sheet.thumbnails.hide(position);
            if(first!=null)sheet.grid.restore(first,first.position()-(position<first.position()?1:0));
            if(sheet.thumbnails.getItemCount()==0)refresh(false);
        }else sheet.thumbnails.checkChanged(position);
        count();
    }
    void viewer(Collection<Long> selected){
        check.viewer(selected,sheet.images);refreshChecks();
    }
    void append(AssistStore.ReviewImages page,boolean hasMore,AssistThumbnailGrid.Anchor anchor){
        sheet.existing.addAll(page.tagged());
        sheet.more.setVisibility(hasMore?View.VISIBLE:View.GONE);
        Set<Long> known=new HashSet<>();
        for(MediaItem m:sheet.images)known.add(m.id);
        List<MediaItem> added=new ArrayList<>();
        for(MediaItem m:page.eligible())if(known.add(m.id)){
            sheet.images.add(m);check.extras.add(m.id);
            if(check.matches(m,row,sheet.existing))added.add(m);
        }
        sheet.thumbnails.append(added);
        updateRetained();
        updateExisting();
        if(!added.isEmpty()){
            sheet.grid.setVisibility(View.VISIBLE);empty.setVisibility(View.GONE);
        }
        count();sheet.sizeGrid();
        if(anchor!=null)sheet.grid.restore(anchor,anchor.position());
    }

    private void clear(){
        check.filter=ALL;check.sample=check.below=0;refresh(false);
    }
    private static void link(Menu menu,String label,Runnable fn){
        menu.add(label).setOnMenuItemClickListener(i->{fn.run();return true;});
    }
    private void filters(){
        new AssistReviewFilters(this,!rating&&hasScores()).show();
    }
    void applyFilters(int mode,int below,int sample,int order){
        boolean reordered=order!=check.order;
        remember();
        check.filter=mode;check.below=below;check.sample=sample;
        if(reordered){
            check.order=order;
            prefs.edit().putInt(quick?"quickOrder":"detailOrder",order).apply();
            order();
        }
        check.sample(sheet.images,row);
        render(reordered,check.anchor,check.offset);
    }
    void choosePercent(String title,int percent,IntConsumer action){
        EditText input=TagUi.field(a,"1–100");
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(percent));
        input.selectAll();
        LinearLayout body=TagUi.column(a);
        body.setPadding(dp(20),0,dp(20),0);
        body.addView(input);
        AlertDialog form=new GalleryDialogBuilder(a).setTitle(title+"（%）").setView(body)
                .setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        sheet.navigation.push(form);
        form.getButton(-1).setOnClickListener(v->{
            int p;
            try{p=Integer.parseInt(input.getText().toString());}catch(NumberFormatException e){p=0;}
            if(p<1||p>100){input.setError("请输入 1 到 100 的整数");return;}
            form.dismiss();action.accept(p);
        });
    }
    private void showEvidence(){
        if(loading||row==null||!row.scores.hasPersonal())return;
        String summary=sourceSummary(row);
        if(row.scores.rawCount()>0&&flow.state.showConfidence)
            summary+="\n模型平均置信度 "+AssistRank.percent(row.scores.rawMean())+"（"+row.scores.rawCount()+" 张）";
        if(flow.state.showConfidence)summary+="\n示例平均匹配值 "+String.format(Locale.ROOT,"%.2f",row.scores.fitMean());
        summary+="\n\n仅示例命中需手动确认。点图片可调整本批选择，取消勾选不会记为不符合。";
        new GalleryDialogBuilder(a).setTitle("推荐依据").setMessage(summary).setPositiveButton("知道了",null).show();
    }
    private void options(){
        if(loading)return;
        var manual=manuallyRemoved();
        if(manual.isEmpty()){showOptions(List.of());return;}
        int request=version;
        long tag=target.id();
        var expected=PictureBookmarks.proofs(manual);
        TaskUi.interactionWorker.execute(()->{
            List<MediaItem> active=new ArrayList<>();
            try{
                var eligible=PictureBookmarks.eligible(AppDatabase.get(a),bookmarkScope,List.copyOf(expected.keySet()),expected);
                for(var image:manual)if(eligible.containsKey(image.id))active.add(image);
            }catch(Exception unavailable){active.clear();}
            a.runOnUiThread(()->{
                if(valid(request)&&tag==target.id()&&expected.equals(PictureBookmarks.proofs(manuallyRemoved())))
                    showOptions(active);
            });
        });
    }
    private void showOptions(List<MediaItem> active){
        PopupMenu popup=new PopupMenu(a,menu);
        Menu m=popup.getMenu();
        if(check.canUndo())link(m,"撤销上次选择",()->{check.undo();refreshChecks();});
        if(row.scores.hasPersonal())link(m,"推荐依据",this::showEvidence);
        link(m,row.scores.hasPersonal()?"恢复推荐默认":"恢复模型默认",()->{check.reset(sheet.images,row);refreshChecks();});
        if(!rating&&!unmapped)link(m,"同叠补图 · 仅本次选区",this::stacks);
        if(quick||unmapped)link(m,"标记不符合",this::correction);
        addBookmarks(m,active);
        if((quick||unmapped)&&row.tag==target.id())link(m,"忽略标签",()->flow.review.ignoreMenu(row,rating,menu,sheet.dialog::dismiss));
        popup.show();
    }
    private Row destination(){
        return target.id()==row.tag?row:new Row(target.id(),row.feature,target.label());
    }
    private List<MediaItem> manuallyRemoved(){
        List<MediaItem> manual=new ArrayList<>();
        for(MediaItem m:sheet.images)if(check.manualRemovals.contains(m.id)&&!check.selected.contains(m.id))manual.add(m);
        return manual;
    }
    private void addBookmarks(Menu menu,List<MediaItem> list){
        if(check.manualRemovals.isEmpty()||!bookmarkScope.stamp().current(a))return;
        if(list.isEmpty())return;
        var initial=PictureBookmarks.proofs(manuallyRemoved());
        int outside=0;
        for(var image:list)if(!check.matches(image,row,sheet.existing))outside++;
        int request=version;
        long tag=target.id();
        var expected=PictureBookmarks.proofs(list);
        String text="将手动排除的 "+list.size()+" 张加入书签"+(outside==0?"":"（含筛选外 "+outside+" 张）");
        menu.add(0,PictureBookmarks.MENU,0,text).setOnMenuItemClickListener(item->{
            if(!valid(request)||target.id()!=tag||!initial.equals(PictureBookmarks.proofs(manuallyRemoved()))){
                Ui.toast(a,"核对范围已变化，请重新选择");
                return true;
            }
            PictureBookmarks.submit(a,bookmarkScope,List.copyOf(expected.keySet()),expected,true,null);
            return true;
        });
    }
    private void rejectManual(){
        List<MediaItem> manual=manuallyRemoved();
        if(manual.isEmpty()){Ui.toast(a,"没有可标记的手动排除项");return;}
        flow.review.reject(destination(),manual,sheet);
    }
    private void correction(){
        List<MediaItem> manual=manuallyRemoved();
        Runnable choose=()->flow.review.rejectCandidate(destination(),new ArrayList<>(sheet.images),sheet.navigation);
        if(manual.isEmpty()){choose.run();return;}
        new GalleryDialogBuilder(a).setTitle("标记不符合").setItems(new String[]{
                "仅手动排除的 "+manual.size()+" 张","另选不符合图片"},(d,w)->{
            if(w==0)rejectManual();else choose.run();
        }).show();
    }
    private void stacks(){
        if(!a.requireRecommendations())return;
        int request=version;
        var store=a.currentStore();
        var selection=index;
        var original=row;
        var tag=target.id();
        Set<Long> excluded=new HashSet<>(check.excluded);
        for(Long id:check.selected)if(!original.scores.containsKey(id))excluded.add(id);
        a.read(()->AssistStackSuggestions.load(store,selection,original,tag,excluded),result->{
            if(!valid(request))return;
            if(result.eligible().isEmpty()){Ui.toast(a,"本次选区内没有可补选的同叠图片");return;}
            var builder=new GalleryDialogBuilder(a).setTitle("同叠补图 · 仅本次选区")
                    .setMessage(result.stacks()+" 叠另有 "+result.eligible().size()+" 张未推荐。逐张补选时默认不勾选。"
                        +(result.majority().isEmpty()?"":"\n达到 80% 的 "+result.majorityStacks()+" 叠可补选 "+result.majority().size()+" 张。")
                        +(result.conflicts()>0?"\n已跳过 "+result.conflicts()+" 张冲突图片。":""))
                    .setNegativeButton("取消",null)
                    .setPositiveButton("逐张补选",(d,w)->{
                        if(!valid(request))return;
                        AssistImageSheet manual=flow.review.sheet("同叠补图 · 逐张选择",result.eligible(),new LinkedHashSet<>());
                        manual.action("补选",()->{
                            if(valid(request))supplement(manual.picked());
                        }).show(sheet.navigation);
                    });
            if(!result.majority().isEmpty())builder.setNeutralButton("补选 "+result.majority().size()+" 张",
                    (d,w)->{if(valid(request))supplement(result.majority());});
            builder.show();
        });
    }
    private void supplement(List<MediaItem> added){
        added=added.stream().filter(m->!check.selected.contains(m.id)&&!check.excluded.contains(m.id))
                .collect(java.util.stream.Collectors.toList());
        if(added.isEmpty())return;
        append(new AssistStore.ReviewImages(added,Set.of()),sheet.more.getVisibility()==View.VISIBLE,sheet.grid.anchor());
        check.supplement(added);refreshChecks();
        Ui.toast(a,"已补选 "+added.size()+" 张，可在核对选项中撤销");
    }
    private boolean valid(int request){return request==version&&a.alive()&&sheet.navigation.active()&&index==a.index();}
    private void associate(){
        int request=version;
        flow.review.chooseExisting(AssistRank.artist(row.feature),sheet.navigation,(dialog,tag)->{
            if(!valid(request))return;
            var store=a.currentStore();String feature=row.feature.key();
            a.work(()->{store.link(feature,tag.id);return tag;},saved->{
                if(!valid(request))return;
                dialog.dismiss();flow.linked(new AssistWorkflow.Target(saved.id,saved.name));
            });
        });
    }
    private void create(){
        int request=version;
        var store=a.currentStore();
        a.read(()->new TagGroups(store.library).groups(),groups->{
            if(!valid(request))return;
            LinearLayout body=TagUi.column(a);
            body.setPadding(dp(18),0,dp(18),dp(4));
            EditText input=TagUi.field(a,"标签名称");input.setText(row.title);body.addView(input);
            SearchWrap names=new SearchWrap(a);body.addView(names);
            for(String text:new LinkedHashSet<>(List.of(row.feature.label,translation()))){
                if(text.isBlank())continue;
                Button b=AssistDialogs.button(a,text);ActionStyle.choice(b,false);
                b.setOnClickListener(v->input.setText(text));names.addView(b);
            }
            long[] group={0};
            if(!groups.isEmpty()){
                Button choose=AssistDialogs.button(a,"标签组 · 默认");
                choose.setOnClickListener(v->AssistDialogs.search(a,sheet.navigation,"选择标签组",null,
                        groups,g->g.name,g->{sheet.navigation.back();group[0]=g.id;choose.setText(a.getString(R.string.assist_selected_group,g.name));}));
                body.addView(choose);
            }
            body.addView(Ui.muted(a,"保存后立即建立标签和映射。图片标注需另行应用。"));
            AlertDialog form=new GalleryDialogBuilder(a).setTitle("新建标签").setView(body)
                    .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
            sheet.navigation.push(form);
            form.getButton(-1).setOnClickListener(v->{
                String name=input.getText().toString().trim();
                if(name.isEmpty()){input.setError("请输入标签名称");return;}
                a.read(()->TagDraft.load(store.library,List.of()).names.get(name),id->{
                    if(!valid(request))return;
                    Runnable save=()->saveTag(form,name,group[0],id,request);
                    if(id==null)save.run();
                    else new GalleryDialogBuilder(a).setTitle("已有同名标签")
                            .setMessage("关联到已有的「"+name+"」？").setNegativeButton("取消",null)
                            .setPositiveButton("关联已有",(d,w)->save.run()).show();
                });
            });
        });
    }
    private void saveTag(AlertDialog form,String name,long group,Long approved,int request){
        var store=a.currentStore();String feature=row.feature.key();
        a.work(()->{
            var db=store.db();db.beginTransactionNonExclusive();
            try{
                if(!Objects.equals(approved,TagDraft.load(store.library,List.of()).names.get(name)))
                    throw new IllegalStateException("标签已变化，请重新选择");
                var created=store.createLinkedTag(feature,name);
                if(group>0&&created.created())new TagGroups(store.library).add(group,created.tag().id);
                db.setTransactionSuccessful();return created;
            }finally{db.endTransaction();}
        },created->{
            if(created.created())flow.state.createdTags.add(created.tag().id);
            if(!valid(request)){a.definitionChanged();return;}
            form.dismiss();flow.linked(new AssistWorkflow.Target(created.tag().id,created.tag().name));
        });
    }
}
