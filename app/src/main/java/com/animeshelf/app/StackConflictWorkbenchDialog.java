package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.SimilarReview.Candidate;
import com.animeshelf.app.SimilarReview.Group;
import com.animeshelf.app.hidden.HiddenPrefs;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A bounded two-column preview. Keep only IDs for other groups until they are needed. */
public final class StackConflictWorkbenchDialog {
    public interface Host {
        void onChanged(boolean clearSelection);
        void openPreview(MediaItem image);
        boolean canIgnore();
        boolean isActive();
    }

    // The retained fragment keeps only session data between activities. It never
    // retains a confirmation or replays a submitted file job.
    public static final class SingleSession extends android.app.Fragment {
        private static final String TAG="stack-comparison";
        private StackConflictWorkbenchDialog open;
        private Queue restore;
        public SingleSession(){}
        @Override public void onCreate(android.os.Bundle saved){
            super.onCreate(saved);
            setRetainInstance(true);
        }
        static SingleSession forActivity(Activity activity){
            var manager=activity.getFragmentManager();
            SingleSession session=(SingleSession)manager.findFragmentByTag(TAG);
            if(session==null&&!manager.isStateSaved()){
                session=new SingleSession();
                manager.beginTransaction().add(session,TAG).commitNow();
            }
            return session;
        }
        @Override public void onStart(){
            super.onStart();
            if(restore!=null&&restore.valid(getActivity())&&restore.showing&&!restore.submitting){
                Queue old=restore;
                restore=null;
                showSingle(getActivity(),old.groups.get(0).selected(),old.scope,null,old);
            }
        }
        @Override public void onDetach(){
            if(open!=null){
                if(open.queue.showing&&!open.queue.submitting)restore=open.queue;
                open.detach();
                open=null;
            }
            super.onDetach();
        }
    }

    /** Ordinary multi-select uses no similarity tables and carries the original query ID. */
    static void showSingle(Activity activity,List<Long> selected,LibraryQuery query,Runnable changed){
        showSingle(activity,selected,query,changed,null);
    }

    private static void showSingle(Activity activity,List<Long> selected,LibraryQuery query,Runnable changed,Queue saved){
        List<Long> ids=List.copyOf(selected);
        LibraryQuery scope=LibraryQuery.parse(query.json());
        SimilarReview store=new SimilarReview(activity);
        long epoch=FileJobs.epoch(activity);
        long visibility=HiddenPrefs.visibilityRevision();
        TaskUi.loadRead(activity,"读取跨目录图片",()->store.singleCrossDirectoryGroup(ids,scope),snapshot->{
            if(epoch!=FileJobs.epoch(activity)||visibility!=HiddenPrefs.visibilityRevision()){
                Ui.toast(activity,"图库或显隐范围已变化，请重新选择");
                return;
            }
            Queue queue=new Queue(List.of(snapshot.group()),scope,epoch);
            if(saved!=null){
                if(!saved.valid(activity)||!saved.groups.get(0).signature().equals(snapshot.group().signature()))return;
                queue.manual.putAll(saved.manual);
                queue.scroll=saved.scroll;
                queue.scrollGroup=saved.scrollGroup;
            }
            Host host=new Host(){
                @Override public void onChanged(boolean clearSelection){
                    if(clearSelection)BaseGalleryActivity.clearSubmittedSelection(activity,ids);
                    if(changed!=null)changed.run();
                }
                @Override public void openPreview(MediaItem image){preview(activity,image);}
                @Override public boolean canIgnore(){return false;}
                @Override public boolean isActive(){return !activity.isFinishing()&&!activity.isDestroyed();}
            };
            var session=SingleSession.forActivity(activity);
            if(session==null||session.open!=null&&session.open.live())return;
            session.open=new StackConflictWorkbenchDialog(activity,host,store,queue,snapshot);
            session.open.session=session;
            session.open.show();
        });
    }

    public static void preview(Activity owner,MediaItem image){
        owner.startActivity(new Intent(owner,ViewerActivity.class)
                .putExtra("ids",new long[]{image.id}).putExtra("readOnlyReview",true));
    }

    public static final class Queue {
        final List<Group> groups;
        final LibraryQuery scope;
        final long epoch,visibility;
        final Set<Long> completed=new HashSet<>();
        final Map<Long,Group> mergeable=new java.util.LinkedHashMap<>();
        final Map<Long,Long> manual=new HashMap<>();
        int position;
        boolean showing,submitting;
        android.os.Parcelable scroll;
        int scrollGroup=-1;
        final java.util.NavigableSet<Integer> available=new java.util.TreeSet<>();

        public Queue(List<Group> groups,LibraryQuery scope,long epoch){
            this.groups=List.copyOf(groups);
            this.scope=LibraryQuery.parse(scope.json());
            this.epoch=epoch;
            visibility=HiddenPrefs.visibilityRevision();
            for(int i=0;i<groups.size();i++){
                available.add(i);
                Group group=groups.get(i);
                if(group.identical()&&!group.ignored())mergeable.put(group.leader(),group);
            }
        }

        private int mask;
        private int filteredTotal;
        private final Map<Integer,Integer> ordinals=new HashMap<>();
        private boolean matches(Group group){
            return (mask&LibraryQuery.SAME)==0
                    &&((mask&LibraryQuery.NAMED)==0||group.sameName())
                    &&((mask&LibraryQuery.EXACT)==0||group.identical());
        }
        public void filter(int next){
            if(next==mask||showing||submitting)return;
            mask=next;
            scope.groupFilters(next);
            available.clear();
            ordinals.clear();
            filteredTotal=0;
            for(int i=0;i<groups.size();i++){
                Group group=groups.get(i);
                if(!matches(group))continue;
                ordinals.put(i,++filteredTotal);
                if(!completed.contains(group.leader()))available.add(i);
            }
        }
        private List<Group> duplicates(){
            List<Group> result=new ArrayList<>();
            for(Group group:mergeable.values())if(matches(group))result.add(group);
            return result;
        }
        private int duplicateCount(){
            if((mask&LibraryQuery.NAMED)==0)return mergeable.size();
            int count=0;
            for(Group group:mergeable.values())if(group.sameName())count++;
            return count;
        }
        private int number(){return mask==0?position+1:ordinals.getOrDefault(position,position+1);}
        private int total(){return mask==0?groups.size():filteredTotal;}
        public int remaining(){return available.size();}
        public boolean showing(){return showing;}
        public boolean submitting(){return submitting;}
        public boolean valid(Context c){
            return epoch==FileJobs.epoch(c)&&visibility==HiddenPrefs.visibilityRevision();
        }
        int find(int start,int step){
            Integer index=step>0?available.ceiling(start):available.floor(start);
            return index==null?-1:index;
        }
    }

    private SingleSession session;
    private final Activity owner;
    private final Host host;
    private final SimilarReview.SingleSelection single;
    // Long reads on removable storage must not block menus, previews or folder selection.
    static final java.util.concurrent.ExecutorService contentChecks=TaskUi.serial("StackContentChecks");
    private java.util.concurrent.Future<?> digestCheck;
    private final SimilarReview store;
    private final Queue queue;
    private final AlertDialog dialog;
    private final StackComparisonAdapter cards;
    private final RecyclerView grid;
    private final TextView title,kind,hint;
    private final Button previous,skip,ignore,merge,move,bulk,other;
    private final LinearLayout head,summary,navigation,actions;
    private final Button compact;
    private final View divider;
    private AlertDialog confirmation;
    private Map<String,Long> folderTimes;
    private List<Candidate> candidates=List.of();
    private long chosen;
    private int generation;
    private boolean canMerge,changed,disposed;

    public StackConflictWorkbenchDialog(Activity owner,Host host,SimilarReview store,Queue queue){
        this(owner,host,store,queue,null);
    }

    private StackConflictWorkbenchDialog(Activity owner,Host host,SimilarReview store,Queue queue,
                                          SimilarReview.SingleSelection single){
        this.owner=owner;
        this.host=host;
        this.single=single;
        this.store=store;
        this.queue=queue;
        LinearLayout body=new Panel();
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(10),dp(6),dp(10),dp(4));
        Ui.bg(body,owner.getColor(R.color.dialog_panel),18);
        dialog=new AlertDialog.Builder(owner).setView(body).create();
        dialog.setOnDismissListener(d->{
            if(disposed)return;
            queue.showing=false;
            if(session!=null&&session.open==this)session.open=null;
            disposeViews();
            if(changed&&host.isActive())host.onChanged(true);
        });
        head=row(body);
        title=Ui.title(owner,"",17);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        head.addView(ToolbarIcons.button(owner,"close","关闭跨目录处理",dialog::dismiss));
        summary=row(body);
        kind=Ui.title(owner,"",13);
        kind.setMaxLines(2);
        kind.setEllipsize(android.text.TextUtils.TruncateAt.END);
        kind.setTextColor(owner.getColor(R.color.dialog_action));
        summary.addView(kind,new LinearLayout.LayoutParams(0,-2,1));
        bulk=action("一键去重同图",this::confirmBatch);
        summary.addView(bulk,new LinearLayout.LayoutParams(-2,dp(48)));
        other=action(owner.getString(R.string.stack_other),this::chooseDirectory);
        other.setVisibility(single==null?View.GONE:View.VISIBLE);
        summary.addView(other,new LinearLayout.LayoutParams(-2,dp(48)));

        int width=Math.min(680,owner.getResources().getConfiguration().screenWidthDp-20);
        cards=new StackComparisonAdapter(owner,this::select,host::openPreview,dp(Math.max(96,Math.min(255,(width-62)/2))));
        grid=new RecyclerView(owner);
        grid.setLayoutManager(new GridLayoutManager(owner,2));
        grid.setItemAnimator(null);
        grid.setAdapter(cards);
        body.addView(grid,new LinearLayout.LayoutParams(-1,-2));

        hint=Ui.muted(owner,"");
        hint.setPadding(dp(5),dp(4),dp(5),dp(4));
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(hint,new LinearLayout.LayoutParams(-1,-2));
        divider=Ui.divider(owner);
        body.addView(divider);
        navigation=row(body);
        if(single!=null)navigation.setVisibility(View.GONE);
        previous=action(owner.getString(R.string.stack_previous),()->navigate(-1));
        skip=action(owner.getString(R.string.stack_skip),()->{queue.mergeable.remove(current().leader());navigate(1);});
        ignore=action(owner.getString(R.string.stack_ignore),this::ignore);
        if(!host.canIgnore())ignore.setVisibility(View.GONE);
        for(Button b:List.of(previous,skip,ignore))navigation.addView(b,new LinearLayout.LayoutParams(0,dp(48),1));
        actions=row(body);
        merge=action(owner.getString(R.string.stack_merge),this::confirmOne);
        move=action(owner.getString(R.string.stack_move),this::converge);
        Ui.bg(merge,Ui.alpha(owner.getColor(R.color.dialog_action),36),12);
        actions.addView(merge,new LinearLayout.LayoutParams(0,dp(48),1.2f));
        actions.addView(move,new LinearLayout.LayoutParams(0,dp(48),1));
        compact=action(owner.getString(R.string.stack_actions),this::allActions);
        body.addView(compact,new LinearLayout.LayoutParams(-1,-2));
    }

    // Only the recycled preview is flexible. Its parent never supplies an unbounded height.
    private final class Panel extends LinearLayout {
        private final android.graphics.Rect frame=new android.graphics.Rect();
        Panel(){super(owner);}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            owner.getWindow().getDecorView().getWindowVisibleDisplayFrame(frame);
            int windowHeight=frame.height()>0?frame.height():dp(getResources().getConfiguration().screenHeightDp);
            if(MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED)
                windowHeight=Math.min(windowHeight,MeasureSpec.getSize(heightSpec));
            int width=MeasureSpec.getSize(widthSpec),inner=width-getPaddingLeft()-getPaddingRight();
            int cap=Math.round(windowHeight*.91f);
            int spec=MeasureSpec.makeMeasureSpec(Math.max(1,inner),MeasureSpec.EXACTLY);
            int pad=getPaddingTop()+getPaddingBottom();
            int h=measureFixed(head,spec),s=measureFixed(summary,spec);
            int nav=single==null?measureFixed(navigation,spec):0;
            int controls=measureFixed(actions,spec),menu=measureFixed(compact,spec);
            int info=hint.length()==0?0:measureFixed(hint,spec);
            int space=cap-pad-h-s-controls-dp(1);
            boolean simple=space-nav<dp(142)||!fits(navigation)||!fits(actions)
                    ||(other.getVisibility()==VISIBLE&&other.getMeasuredWidth()>inner*0.63f)
                    ||(bulk.getVisibility()==VISIBLE&&bulk.getMeasuredWidth()>inner*0.70f);
            boolean tiny=simple&&cap-pad-h-s-menu<dp(135);
            if(tiny)cap=windowHeight;
            boolean showHeader=cap-pad-h-menu>dp(64);
            head.setVisibility(showHeader?VISIBLE:GONE);
            summary.setVisibility(tiny?GONE:VISIBLE);
            navigation.setVisibility(simple||single!=null?GONE:VISIBLE);
            actions.setVisibility(simple?GONE:VISIBLE);
            compact.setVisibility(simple?VISIBLE:GONE);
            int fixed=pad+(showHeader?h:0)+(tiny?0:s)+(simple?menu:nav+controls)+dp(1);
            boolean describe=info>0&&cap-fixed-info>=dp(145);

            if(describe)fixed+=info;
            divider.measure(spec,MeasureSpec.makeMeasureSpec(dp(1),MeasureSpec.EXACTLY));
            int available=Math.max(0,cap-fixed);
            grid.measure(spec,MeasureSpec.makeMeasureSpec(available,MeasureSpec.AT_MOST));
            int preview=cards.getItemCount()==0?Math.min(dp(96),available):available;
            // Some GridLayoutManager versions report the entire AT_MOST spec. When
            // every card fit, sum only the actual laid-out row heights and margins.
            if(cards.getItemCount()>0&&grid.getChildCount()==cards.getItemCount()){
                int rows=0,currentRow=0;
                for(int i=0;i<grid.getChildCount();i++){
                    View child=grid.getChildAt(i);
                    var lp=(RecyclerView.LayoutParams)child.getLayoutParams();
                    currentRow=Math.max(currentRow,child.getMeasuredHeight()+lp.topMargin+lp.bottomMargin);
                    if((i&1)==1||i+1==grid.getChildCount()){rows+=currentRow;currentRow=0;}
                }
                if(describe&&rows>available&&rows<=available+info){
                    describe=false;
                    fixed-=info;
                    preview+=info;
                }
                if(rows>0)preview=Math.min(preview,rows+grid.getPaddingTop()+grid.getPaddingBottom());
            }
            hint.setVisibility(describe?VISIBLE:GONE);
            grid.measure(spec,MeasureSpec.makeMeasureSpec(preview,MeasureSpec.EXACTLY));
            setMeasuredDimension(width,Math.min(cap,fixed+preview));
        }
        private int measureFixed(View view,int width){
            view.measure(width,MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
            return view.getMeasuredHeight();
        }
        private boolean fits(LinearLayout row){
            if(row==navigation&&single!=null)return true;
            for(int i=0;i<row.getChildCount();i++){
                Button b=(Button)row.getChildAt(i);
                if(b.getVisibility()==GONE)continue;
                if(b.getPaint().measureText(b.getText().toString())+b.getCompoundPaddingLeft()
                        +b.getCompoundPaddingRight()>b.getMeasuredWidth()+1||b.getLineHeight()>b.getMeasuredHeight())return false;
            }
            return true;
        }
        @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
            int y=getPaddingTop();
            for(int i=0;i<getChildCount();i++){
                View v=getChildAt(i);
                if(v.getVisibility()==GONE)continue;
                v.layout(getPaddingLeft(),y,getPaddingLeft()+v.getMeasuredWidth(),y+v.getMeasuredHeight());
                y+=v.getMeasuredHeight();
            }
        }
    }

    private void allActions(){
        if(!valid())return;
        List<Button> available=new ArrayList<>();
        for(Button b:List.of(merge,move,other,bulk,previous,skip,ignore)){
            if(single!=null&&(b==previous||b==skip||b==ignore))continue;
            if(b.getVisibility()==View.VISIBLE&&b.isEnabled())available.add(b);
        }
        CharSequence[] labels=new CharSequence[available.size()];
        for(int i=0;i<labels.length;i++)labels[i]=available.get(i).getText();
        var rows=new android.widget.ArrayAdapter<CharSequence>(owner,android.R.layout.simple_list_item_1,labels){
            @Override public View getView(int i,View recycled,android.view.ViewGroup parent){
                TextView row=(TextView)super.getView(i,recycled,parent);
                row.setSingleLine(false);
                row.setEllipsize(null);
                row.setMinHeight(dp(48));
                row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,-2));
                return row;
            }
        };
        confirmation=new AlertDialog.Builder(owner).setTitle(R.string.stack_actions).setAdapter(rows,(d,n)->{
            Button b=available.get(n);
            d.dismiss();
            if(live()&&b.isEnabled()&&!queue.submitting)b.performClick();
        }).setNegativeButton(android.R.string.cancel,null).show();
    }


    private int dp(int n){return Ui.dp(owner,n);}
    private LinearLayout row(LinearLayout parent){
        LinearLayout row=new LinearLayout(owner);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4),0,dp(4),0);
        parent.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }
    private Button action(String name,Runnable run){
        Button button=Ui.dialogActionButton(owner,name);
        button.setOnClickListener(v->{if(!queue.submitting&&live()&&(confirmation==null||!confirmation.isShowing()))run.run();});
        return button;
    }

    public void show(){
        if(queue.remaining()==0||queue.submitting)return;
        int position=queue.find(queue.position,1);
        queue.position=position<0?queue.find(0,1):position;
        queue.showing=true;
        dialog.show();
        Window window=dialog.getWindow();
        var config=owner.getResources().getConfiguration();
        if(window!=null){
            window.setBackgroundDrawable(new ColorDrawable(android.graphics.Color.TRANSPARENT));
            window.setLayout(dp(Math.max(1,Math.min(680,config.screenWidthDp-16))),-2);
        }
        if(single!=null)showSingleSelection();else load();
    }

    public void detach(){
        if(grid.getLayoutManager()!=null&&cards.getItemCount()>0){
            queue.scrollGroup=queue.position;
            queue.scroll=grid.getLayoutManager().onSaveInstanceState();
        }
        disposeViews();
        dialog.dismiss();
    }
    private void disposeViews(){
        disposed=true;
        if(digestCheck!=null)digestCheck.cancel(true);
        generation++;
        if(confirmation!=null)confirmation.dismiss();
        grid.setAdapter(null);
    }
    private boolean live(){return !disposed&&dialog.isShowing()&&host.isActive();}
    private boolean valid(){
        if(queue.valid(owner))return true;
        Ui.toast(owner,"图库或显隐范围已变化，请重新选择");
        dialog.dismiss();
        return false;
    }
    private Group current(){return queue.groups.get(queue.position);}

    private void controls(){
        boolean idle=!queue.submitting;
        boolean ready=idle&&!candidates.isEmpty();
        cards.enabled(ready);
        previous.setEnabled(idle&&queue.find(queue.position-1,-1)>=0);
        skip.setEnabled(idle);
        ignore.setEnabled(ready&&host.canIgnore());
        other.setEnabled(ready);
        move.setEnabled(ready);
        merge.setEnabled(ready&&canMerge);
        bulk.setEnabled(ready);
        for(Button b:List.of(previous,skip,ignore,move,merge,bulk))b.setAlpha(b.isEnabled()?1f:.45f);
    }

    private void present(Group group,List<Candidate> items,Map<Long,SimilarReview.Annotations> annotations){
        candidates=items;
        long recommended=StackKeepPolicy.LATEST_FOLDER.choose(items);
        chosen=queue.manual.getOrDefault(group.leader(),recommended);
        cards.replace(items,annotations);
        cards.select(chosen,!queue.manual.containsKey(group.leader()));
        if(queue.scrollGroup==queue.position&&queue.scroll!=null){
            grid.getLayoutManager().onRestoreInstanceState(queue.scroll);
            queue.scroll=null;
        }else grid.scrollToPosition(0);
        describe();
        controls();
    }

    private void showSingleSelection(){
        title.setText("跨目录堆叠处理");
        kind.setText("正在核对内容 · "+single.items().size()+" 张");
        bulk.setVisibility(View.GONE);
        present(single.group(),single.items(),single.details());
        // Display the comparison immediately. File reads must not hold up choosing a folder.
        digestCheck=contentChecks.submit(()->{
            String digest=store.commonDigest(single.items(),()->Thread.currentThread().isInterrupted());
            if(Thread.currentThread().isInterrupted())return;
            owner.runOnUiThread(()->{
                if(!live()||!valid())return;
                canMerge=digest!=null;
                if(canMerge)for(Candidate c:candidates)c.image().hash=digest;
                kind.setText((canMerge?"完全同图":"跨目录")+(single.group().sameName()?" · 同名":"")
                        +" · "+single.items().size()+" 张");
                if(!queue.submitting)describe();
                controls();
            });
        });
    }

    private void chooseDirectory(){
        if(!valid()||single==null)return;
        dialog.dismiss();
        FileActionUi.get(owner).chooseConverge(single.group().selected(),queue.scope,null);
    }

    private void load(){
        if(!valid())return;
        int token=++generation;
        Group group=current();
        queue.mergeable.remove(group.leader());
        title.setText("跨目录处理 · "+queue.number()+" / "+queue.total());
        candidates=List.of();
        cards.replace(List.of(),Map.of());
        kind.setText("跨目录 · "+group.selected().size()+" 张");
        hint.setText("正在读取图片和标注…");
        merge.setVisibility(View.GONE);
        bulk.setVisibility(View.GONE);
        controls();
        TaskUi.worker.execute(()->{
            try{
                if(folderTimes==null)folderTimes=store.folderTimes();
                var data=store.candidates(List.of(group),folderTimes);
                List<Candidate> items=ordered(group,data);
                var annotations=store.annotations(group);
                owner.runOnUiThread(()->{
                    if(!live()||generation!=token||!valid())return;

                    canMerge=group.identical()&&!group.ignored()&&identical(items);
                    String label=canMerge?"完全同图":group.members().size()>items.size()?"部分选中":"跨目录相似";
                    kind.setText(label+(group.sameName()?" · 同名":"")+" · "+items.size()+" 张");
                    merge.setVisibility(canMerge?View.VISIBLE:View.GONE);
                    if(canMerge)queue.mergeable.put(group.leader(),group);
                    int count=queue.duplicateCount();
                    bulk.setVisibility(count>=2?View.VISIBLE:View.GONE);
                    bulk.setText(owner.getString(R.string.stack_bulk,count));
                    present(group,items,annotations);
                });
            }catch(Exception error){
                owner.runOnUiThread(()->{
                    if(live()&&generation==token)hint.setText(SidecarManager.message(error)+"，可跳过此组");
                });
            }
        });
    }

    private static List<Candidate> ordered(Group group,Map<Long,Candidate> data){
        List<Candidate> items=new ArrayList<>(group.selected().size());
        for(long id:group.selected())items.add(data.get(id));
        return items;
    }

    private static boolean identical(List<Candidate> items){
        String digest=items.get(0).image().hash;
        if(!MediaMetadataMerger.isValidSha256(digest))return false;
        for(Candidate item:items)if(item.image().hidden||!digest.equalsIgnoreCase(item.image().hash))return false;
        return true;
    }

    private void describe(){
        String instruction=queue.manual.containsKey(current().leader())?"已手选保留图":
                candidates.stream().allMatch(c->c.folderModified()>0)?"默认保留最近更新目录中的图片":"默认保留最近修改的图片";
        hint.setText(instruction+" · 点按切换，长按查看大图\n"
                +(canMerge?"去重会合并标注和相册。汇聚会保留全部图片，同名自动编号。"
                :"仅汇聚所选图片到主图目录，保留全部版本，同名自动编号。"));
    }

    private void select(long id){
        if(!live()||queue.submitting||!valid())return;
        chosen=id;
        queue.manual.put(current().leader(),id);
        cards.select(id,false);
        describe();
    }

    private void navigate(int step){
        int next=queue.find(queue.position+step,step);
        if(next<0){dialog.dismiss();return;}
        queue.position=next;
        load();
    }

    private void busy(String message){
        queue.submitting=true;
        hint.setText(message);
        controls();
    }
    private void failed(){
        queue.submitting=false;
        if(live()){
            hint.setText(single==null?"未完成，请检查任务提示或跳过此组。":"未完成，请检查任务提示后重试。");
            controls();
        }
    }
    private void accepted(List<Group> groups){
        for(Group group:groups){
            queue.completed.add(group.leader());
            queue.mergeable.remove(group.leader());
        }
        if(groups.size()==1)queue.available.remove(queue.position);
        else queue.available.removeIf(i->queue.completed.contains(queue.groups.get(i).leader()));
        queue.submitting=false;
        changed=true;
        if(!live()){
            if(host.isActive())host.onChanged(single!=null);
            return;
        }
        if(queue.completed.contains(current().leader()))navigate(1);
        else load();
    }

    private void ignore(){
        if(!valid()||!host.canIgnore())return;
        Group group=current();
        busy("正在忽略此组…");
        TaskUi.worker.execute(()->{
            try{
                if(!queue.valid(owner))throw new IOException("图库已变化");
                store.ignore(List.of(group));
                owner.runOnUiThread(()->accepted(List.of(group)));
            }catch(Exception error){owner.runOnUiThread(()->{failed();Ui.toast(owner,SidecarManager.message(error));});}
        });
    }

    private void converge(){
        if(!valid())return;
        Group group=current();
        busy("正在提交移动任务，同名文件自动编号…");
        StackConvergeDialog.submit(owner,group,queue.scope,chosen,()->accepted(List.of(group)),this::failed);
    }

    private void confirmOne(){
        if(!valid()||!canMerge)return;
        MediaItem keep=candidates.stream().map(Candidate::image).filter(m->m.id==chosen).findFirst().orElseThrow();
        Group group=current();
        confirmation=new AlertDialog.Builder(owner).setTitle("合并元数据并去重")
                .setMessage("保留 "+keep.relativePath+keep.name+"\n合并标签、普通相册、收藏和最高评分。核对文件内容一致后，将其余 "
                        +(candidates.size()-1)+" 张移入回收站，保留图的 XMP 将标为待保存。")
                .setNegativeButton("取消",null).setPositiveButton(R.string.stack_merge,(d,w)->
                        submit(List.of(group),StackKeepPolicy.LATEST_FOLDER)).show();
    }

    private void confirmBatch(){
        if(!valid())return;
        List<Group> groups=queue.duplicates();
        if(groups.size()<2)return;
        int copies=0;
        for(Group group:groups)copies+=group.selected().size()-1;
        RadioGroup choices=new RadioGroup(owner);
        choices.setPadding(dp(16),dp(8),dp(16),0);
        TextView note=Ui.muted(owner,"仅处理完整选中的 "+groups.size()+" 组同图。核验内容后合并标注与普通相册，将 "
                +copies+" 张副本移入回收站。跳过的组不处理。手选保留图优先，其余按下列规则选择。");
        choices.addView(note);
        StackKeepPolicy[] policies=StackKeepPolicy.values();
        for(var policy:policies){
            RadioButton button=new RadioButton(owner);
            button.setId(View.generateViewId());
            button.setText(policy.label());
            button.setMinHeight(dp(48));
            choices.addView(button);
        }
        choices.check(choices.getChildAt(1).getId());
        android.widget.ScrollView scroll=new android.widget.ScrollView(owner);
        scroll.addView(choices);
        confirmation=new AlertDialog.Builder(owner).setTitle("一键去重同图").setView(scroll)
                .setNegativeButton("取消",null).setPositiveButton("确认去重",(d,w)->{
                    int which=choices.indexOfChild(choices.findViewById(choices.getCheckedRadioButtonId()))-1;
                    if(which>=0)submit(groups,policies[which]);
                }).show();
    }

    private void submit(List<Group> groups,StackKeepPolicy policy){
        if(!live()||queue.submitting||!valid())return;
        Map<Long,Long> manual=Map.copyOf(queue.manual);
        List<Candidate> viewed=candidates;
        Group here=current();
        Context app=owner.getApplicationContext();
        busy("正在校验 "+groups.size()+" 组文件并合并标注…");
        FileWorkUi.submit(owner,"同图去重",false,()->{
            if(!queue.valid(app))throw new IOException("图库或显隐范围已变化");
            List<MediaMetadataMerger.Choice> batch=new ArrayList<>();
            for(int start=0;start<groups.size();start+=100){
                List<Group> part=groups.subList(start,Math.min(groups.size(),start+100));
                Map<Long,Candidate> data=single==null?store.candidates(part,folderTimes):Map.of();
                for(Group group:part){
                    List<Candidate> items=group==here?viewed:ordered(group,data);
                    if(!identical(items))throw new IOException("文件摘要已变化，请重新选择");
                    long keep=manual.getOrDefault(group.leader(),policy.choose(items));
                    List<MediaItem> images=new ArrayList<>();
                    for(Candidate item:items)images.add(item.image());
                    batch.add(new MediaMetadataMerger.Choice(group,keep,images));
                }
            }
            return MediaMetadataMerger.mergeUnion(app,batch,queue.epoch);
        },()->accepted(groups),this::failed);
    }
}
