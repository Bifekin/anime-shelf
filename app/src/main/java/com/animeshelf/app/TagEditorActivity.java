package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.Paint;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** One tagging surface for a single image and a batch; all changes stay staged until Save. */
public final class TagEditorActivity extends BaseGalleryActivity {
    static final int REQUEST=7293, ASSIST=7294;
    private static final int ASYNC_SEARCH_THRESHOLD=250;
    private static final long SEARCH_DEBOUNCE_MS=100L;
    private int previewCount, previewGeneration;
    private record PreviewRows(List<Models.MediaItem> items,int visible) {}
    private record GalleryPreview(LibraryQuery query,int visible,PreviewRows refreshed) {}
    private record RankedTag(long id,int rank) {}
    TagDraft draft;List<Long> ids;ListView list;TagChipAdapter adapter;EditText search;ImageButton save,clear;TextView addTag;RecyclerView strip;PreviewAdapter previewAdapter;
    TextView status;long group,previous;boolean removeOnly,saving,hasGroups;String restored,activeGroupName="";final List<Long> shortcutIds=new ArrayList<>();int groupGeneration;
    private final Handler uiHandler=new Handler(Looper.getMainLooper());
    private ExecutorService searchWorker;
    private Runnable pendingSearch;
    private int renderGeneration;
    private SharedPreferences displayPrefs;
    private Paint compactPaint,regularPaint;
    private List<TagChipAdapter.Row> renderedRows;
    private List<TagGroups.Group> annotationGroups=Collections.emptyList();
    private String renderedQuery="";
    private int renderedWidth=-1,renderedCurrentLayout=-1,renderedGroupLayout=-1,renderedAllLayout=-1;
    static void open(Activity a,List<Long> selection){open(a,selection,0,false);}
    static void open(Activity a,List<Long> selection,long previous,boolean remove){
        if(selection.isEmpty())return;
        String token=SelectionStore.save(a,new ArrayList<>(new LinkedHashSet<>(selection)));
        a.startActivityForResult(new Intent(a,TagEditorActivity.class).putExtra("selection",token)
                .putExtra("previous",previous).putExtra("remove",remove),REQUEST);
    }
    private ShuffleSelection.Batch shuffleScope;

    @Override public Object onRetainNonConfigurationInstance(){return shuffleScope;}

    @Override public void onCreate(Bundle saved){
        Ui.prepare(this);super.onCreate(saved);
        try{
            if(getIntent().hasExtra(ShuffleSelection.EXTRA)){
                shuffleScope=getLastNonConfigurationInstance() instanceof ShuffleSelection.Batch keep
                        ?keep:ShuffleSelection.take(getIntent().getStringExtra(ShuffleSelection.EXTRA));
                if(shuffleScope==null||!shuffleScope.current(this))throw ShuffleSelection.Batch.changed();
                ids=shuffleScope.ids;
            }else ids=SelectionStore.read(this,getIntent().getStringExtra("selection"));
            if(ids.isEmpty())throw new IllegalArgumentException("没有选择图片");
        }catch(Exception e){Ui.toast(this,SidecarManager.message(e));finish();return;}
        displayPrefs=getSharedPreferences("display",0);
        compactPaint=createChipPaint(true);
        regularPaint=createChipPaint(false);
        previous=getIntent().getLongExtra("previous",0);removeOnly=getIntent().getBooleanExtra("remove",false);restored=saved==null?null:saved.getString("draft");group=saved==null?displayPrefs.getLong("tagEditorGroup",0):saved.getLong("group",0);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);root.setBackgroundColor(getColor(R.color.ink));
        LinearLayout toolbar=new LinearLayout(this);toolbar.setGravity(Gravity.CENTER_VERTICAL);toolbar.setBackgroundColor(GalleryPalette.toolbar(this));root.addView(toolbar,new LinearLayout.LayoutParams(-1,Ui.dp(this,56)));
        Button back=Ui.button(this,"←");back.setId(R.id.btnBack);Ui.setVectorIcon(back,R.drawable.ic_nav_back);back.setContentDescription("返回");toolbar.addView(back,new LinearLayout.LayoutParams(Ui.dp(this,48),-1));back.setOnClickListener(v->onBackPressed());
        search=new EditText(this);search.setId(R.id.tagEditorSearch);search.setSingleLine(true);search.setTextSize(14);search.setTextColor(android.graphics.Color.WHITE);search.setHintTextColor(0xffdce2ff);search.setHint(removeOnly?"查找已有标签":"查找或添加标签");search.setContentDescription(removeOnly?"查找已有标签":"查找或添加标签");search.setPadding(Ui.dp(this,4),0,Ui.dp(this,4),0);search.setMinimumWidth(0);search.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffdce2ff));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);android.graphics.drawable.Drawable icon=new ToolbarIcons.Icon("search",android.graphics.Color.WHITE);icon.setBounds(0,0,Ui.dp(this,18),Ui.dp(this,18));search.setCompoundDrawables(icon,null,null,null);search.setCompoundDrawablePadding(Ui.dp(this,6));toolbar.addView(search,new LinearLayout.LayoutParams(0,Ui.dp(this,40),1));
        search.setOnEditorActionListener((v,action,event)->{android.view.inputmethod.InputMethodManager imm=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(imm!=null)imm.hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();return true;});
        clear=ToolbarIcons.button(this,"close","清空标签搜索",()->search.setText(""));clear.setId(R.id.btnClearTagSearch);clear.setImageDrawable(new ToolbarIcons.Icon("close",android.graphics.Color.WHITE));toolbar.addView(clear,new LinearLayout.LayoutParams(Ui.dp(this,40),Ui.dp(this,48)));clear.setVisibility(View.GONE);
        save=ToolbarIcons.button(this,"check","保存标签",this::commit);save.setId(R.id.btnSaveTags);save.setImageDrawable(new ToolbarIcons.Icon("check",android.graphics.Color.WHITE));save.setEnabled(false);toolbar.addView(save,new LinearLayout.LayoutParams(Ui.dp(this,48),Ui.dp(this,48)));
        addTag=new TextView(this);addTag.setId(R.id.tagEditorAdd);addTag.setTextColor(getColor(R.color.text));addTag.setTextSize(16);addTag.setGravity(Gravity.CENTER_VERTICAL);addTag.setPadding(Ui.dp(this,16),0,Ui.dp(this,12),0);addTag.setVisibility(View.GONE);addTag.setOnClickListener(v->create());root.addView(addTag,new LinearLayout.LayoutParams(-1,Ui.dp(this,48)));
        Ui.themeText(addTag,android.graphics.Color.TRANSPARENT);
        strip=new RecyclerView(this);
        strip.setId(R.id.tagEditorPreview);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setClipToPadding(false);
        strip.setPadding(Ui.dp(this,12),Ui.dp(this,8),Ui.dp(this,6),Ui.dp(this,8));
        strip.setLayoutManager(new LinearLayoutManager(this,LinearLayoutManager.HORIZONTAL,false));
        previewAdapter=new PreviewAdapter();
        strip.setAdapter(previewAdapter);
        root.addView(strip,new LinearLayout.LayoutParams(-1,Ui.dp(this,96)));
        if(!removeOnly&&shuffleScope==null){Button assist=Ui.button(this,"推荐标签");root.addView(assist);Ui.themeText(assist,android.graphics.Color.TRANSPARENT);assist.setOnClickListener(v->{
            if(draft==null||saving)return;
            startActivityForResult(new Intent(this,com.animeshelf.app.AssistActivity.class)
                    .putExtra("selection",getIntent().getStringExtra("selection")),ASSIST);
        });}
        status=Ui.muted(this,"正在读取当前标签…");status.setPadding(Ui.dp(this,14),0,Ui.dp(this,12),Ui.dp(this,6));root.addView(status);
        list=new SafeFastScrollListView(this);list.setDivider(null);list.setPadding(0,0,0,0);list.setClipToPadding(false);list.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);list.setFastScrollEnabled(true);adapter=new TagChipAdapter(this,this::toggleTag,this::chooseGroup,this::sectionMenu);adapter.onLongClick=this::openTagGallery;list.setAdapter(adapter);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        Ui.themeText(status,android.graphics.Color.TRANSPARENT);
        Ui.themeOverlay(list,GalleryTone.of(this).settings);
        setContentView(root);SettingsUi.chrome(this,root);
        if(saved!=null)search.setText(saved.getString("search",""));updateSearchUi();search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable value){}public void onTextChanged(CharSequence s,int start,int before,int count){updateSearchUi();if(draft==null||saving||!alive())return;if(draft.tags.size()<=ASYNC_SEARCH_THRESHOLD){rebuild();list.setSelection(0);}else scheduleSearchRebuild();}});
        list.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB)->{if(r-l!=oldR-oldL)rebuild();});load();
    }
    private Paint createChipPaint(boolean compact){
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(TagChipStyle.TYPEFACE);
        paint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                compact?TagChipAdapter.COMPACT_TEXT_SIZE:14,getResources().getDisplayMetrics()));
        return paint;
    }
    private int currentListWidth(){
        int base=list.getWidth()>0?list.getWidth():getResources().getDisplayMetrics().widthPixels;
        return Math.max(1,base-list.getPaddingLeft()-list.getPaddingRight()-Ui.dp(this,16));
    }
    private ExecutorService searchExecutor(){
        if(searchWorker==null){
            searchWorker=Executors.newSingleThreadExecutor(runnable->{
                Thread thread=new Thread(runnable,"tag-editor-search");
                thread.setDaemon(true);
                return thread;
            });
        }
        return searchWorker;
    }
    private void cancelPendingSearch(){
        renderGeneration++;
        if(pendingSearch!=null){uiHandler.removeCallbacks(pendingSearch);pendingSearch=null;}
    }
    private void scheduleSearchRebuild(){
        cancelPendingSearch();
        int generation=renderGeneration;
        pendingSearch=()->{
            pendingSearch=null;
            if(!alive()||generation!=renderGeneration||draft==null||saving)return;
            String text=search.getText().toString().trim();
            int width=currentListWidth();
            int currentLayout=sectionLayout("current"),groupLayout=sectionLayout("group"),allLayout=sectionLayout("all");
            String groupTitle=activeGroupName.isEmpty()?"标签组":"标签组 · "+activeGroupName;
            boolean groupSelector=hasGroups;
            List<Long> shortcuts=new ArrayList<>(shortcutIds);
            TagDraft snapshot=snapshotDraft(draft);
            searchExecutor().execute(()->{
                if(!alive()||generation!=renderGeneration)return;
                Paint bgCompact=createChipPaint(true),bgRegular=createChipPaint(false);
                List<TagChipAdapter.Row> rows=buildRows(snapshot,text,width,currentLayout,groupLayout,allLayout,
                        groupTitle,groupSelector,shortcuts,bgCompact,bgRegular);
                uiHandler.post(()->{
                    if(!alive()||generation!=renderGeneration||draft==null||saving)return;
                    commitRenderedRows(rows,text,width,currentLayout,groupLayout,allLayout);
                    list.setSelection(0);
                });
            });
        };
        uiHandler.postDelayed(pendingSearch,SEARCH_DEBOUNCE_MS);
    }
    private static TagDraft snapshotDraft(TagDraft source){
        TagDraft copy=new TagDraft(source.media,source.counts);
        copy.tags.putAll(source.tags);
        copy.changes.putAll(source.changes);
        copy.touched.addAll(source.touched);
        copy.searchable.putAll(source.searchable);
        return copy;
    }
    private void toggleTag(long id){
        if(draft==null||saving)return;
        boolean wasCurrent=draft.current(id);
        draft.toggle(id,removeOnly);
        Haptics.perform(list,HapticFeedbackConstants.CLOCK_TICK);
        if(tryFastRefresh(id,wasCurrent))return;
        rebuild();
    }
    private boolean tryFastRefresh(long id,boolean wasCurrent){
        if(!alive()||renderedRows==null||renderedRows.isEmpty())return false;
        String text=search.getText().toString().trim();
        int width=currentListWidth();
        int currentLayout=sectionLayout("current"),groupLayout=sectionLayout("group"),allLayout=sectionLayout("all");
        if(!text.equals(renderedQuery)||width!=renderedWidth||currentLayout!=renderedCurrentLayout
                ||groupLayout!=renderedGroupLayout||allLayout!=renderedAllLayout)return false;
        cancelPendingSearch();
        TagChipAdapter.Chip updated=new TagChipAdapter.Chip(draft,id);
        if(text.isEmpty()&&!wasCurrent&&draft.current(id)){
            int groupHeading=-1;
            for(int i=0;i<renderedRows.size();i++){
                if("group".equals(renderedRows.get(i).menuKey)){groupHeading=i;break;}
            }
            if(groupHeading<0)return false;
            List<TagChipAdapter.Chip> current=new ArrayList<>();
            for(long tagId:draft.tags.keySet())if(draft.current(tagId))current.add(new TagChipAdapter.Chip(draft,tagId));
            List<TagChipAdapter.Row> nextRows=new ArrayList<>(renderedRows.size()+1);
            addSection(nextRows,"当前标签","current",current,width,currentLayout,compactPaint,regularPaint);
            for(int i=groupHeading;i<renderedRows.size();i++){
                TagChipAdapter.Row row=renderedRows.get(i);
                if(row.header==null)replaceChipInRow(row,id,updated);
                nextRows.add(row);
            }
            commitRenderedRows(nextRows,text,width,currentLayout,groupLayout,allLayout);
            return true;
        }
        for(TagChipAdapter.Row row:renderedRows){
            if(row.header==null)replaceChipInRow(row,id,updated);
        }
        adapter.notifyDataSetChanged();
        updateSaveUi();
        return true;
    }
    private static void replaceChipInRow(TagChipAdapter.Row row,long id,TagChipAdapter.Chip updated){
        for(int i=0;i<row.chips.size();i++){
            if(row.chips.get(i).id==id)row.chips.set(i,updated);
        }
    }
    void openTagGallery(long id){
        if(draft==null||saving)return;
        Models.Tag tag=draft.tags.get(id);
        if(tag==null)return;
        TagUi.openTagGallery(this,list,id,tag.name);
    }
    boolean alive(){return !isFinishing()&&!isDestroyed();}
    void load(){TaskUi.interactionWorker.execute(()->{try{
        if(shuffleScope!=null)shuffleScope.require(this,ids);
        AppDatabase db=AppDatabase.get(this);TagDraft loaded=TagDraft.load(db,ids);loaded.restore(restored);
        PreviewRows rows=previewRows(db);
        runOnUiThread(()->{if(!alive())return;draft=loaded;restored=null;setPreviews(rows);refreshGroups(group);});
    }catch(Exception error){runOnUiThread(()->{if(alive()){status.setText(SidecarManager.message(error));save.setEnabled(false);}});}});}

    private PreviewRows previewRows(AppDatabase db){
        // Match the normal gallery, including hidden and pending checks. Keep one placeholder
        // per unavailable ID so that the order and the draft's write scope do not change.
        SmartRule.Sql scope=new LibraryQuery().whereForIds(db);
        Map<Long,Models.MediaItem> visible=new HashMap<>(ids.size()*2);
        String unavailable=getString(R.string.tag_editor_no_preview);
        for(int offset=0;offset<ids.size();offset+=BulkMetadataEdit.PAGE){
            if(!alive())throw new OperationCanceledException();
            List<Long> page=ids.subList(offset,Math.min(offset+BulkMetadataEdit.PAGE,ids.size()));
            String[] args=page.stream().map(String::valueOf).toArray(String[]::new);
            // Resolve only this ID page by rowid. Keep all gallery and pending-hide predicates.
            String query="SELECT m.* FROM media m NOT INDEXED WHERE "+scope.where
                    +" AND m.id IN("+BulkMetadataEdit.marks(page.size())+")";
            for(Models.MediaItem item:db.rawMedia(query,args,false))visible.put(item.id,item);
        }
        if(shuffleScope!=null)visible.keySet().retainAll(new HashSet<>(shuffleScope.valid(this,ids)));
        List<Models.MediaItem> images=new ArrayList<>(ids.size());
        for(long id:ids){
            Models.MediaItem image=visible.get(id);
            if(image==null){
                image=new Models.MediaItem();
                image.id=id;
                image.offline=true;
                image.name=unavailable;
            }
            images.add(image);
        }
        return new PreviewRows(images,visible.size());
    }

    private void setPreviews(PreviewRows rows){
        ++previewGeneration;
        previewCount=rows.visible;
        previewAdapter.setItems(rows.items);
        updatePreviewScope();
    }

    private void updatePreviewScope(){
        if(draft==null)return;
        int total=draft.media.size();
        String scope=getString(R.string.tag_editor_draft_preview,total,previewCount,total-previewCount);
        strip.setContentDescription(shuffleScope==null?getString(R.string.tag_editor_scope_hint,scope):scope);
        status.setVisibility(previewCount<total?View.VISIBLE:View.GONE);
        if(previewCount<total)status.setText(shuffleScope==null?getString(R.string.tag_editor_scope_save,scope):scope+" · 保存时复核范围");
    }

    @Override protected void onPause(){
        if(shuffleScope!=null&&previewAdapter!=null){
            ++previewGeneration;
            previewAdapter.setItems(Collections.emptyList());
        }
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        if(shuffleScope!=null)onFilesChanged();
    }
    @Override protected void onRestart(){super.onRestart();if(shuffleScope==null)onFilesChanged();}
    @Override protected void onFilesChanged(){
        if(draft==null||saving)return;
        int token=++previewGeneration;
        TaskUi.interactionWorker.execute(()->{
            try{
                PreviewRows rows=previewRows(AppDatabase.get(this));
                runOnUiThread(()->{if(alive()&&token==previewGeneration&&draft!=null&&!saving)setPreviews(rows);});
            }catch(Exception error){
                runOnUiThread(()->{if(alive()&&token==previewGeneration){if(shuffleScope!=null)finish();Ui.toast(this,SidecarManager.message(error));}});
            }
        });
    }

    void openPreviewViewer(int position){
        if(shuffleScope!=null)return;
        if(saving||previewAdapter==null||position<0||position>=previewAdapter.items.size())return;
        Models.MediaItem clicked=previewAdapter.items.get(position);
        if(clicked.offline){Ui.toast(this,getString(R.string.tag_editor_keep_offline));return;}
        String token=getIntent().getStringExtra("selection");
        if(token==null||token.isEmpty())token=SelectionStore.save(this,ids);
        int index=ids.indexOf(clicked.id);
        if(index<0)index=position;
        startActivity(new Intent(this,ViewerActivity.class)
                .putExtra("selection",token)
                .putExtra("selectedId",clicked.id)
                .putExtra("index",index));
    }

    void openPendingGallery(){
        if(shuffleScope!=null)return;
        if(saving||draft==null||ids==null||ids.isEmpty())return;
        String title=getString(R.string.tag_editor_pending_gallery_title);
        int previousCount=previewCount;
        TaskUi.load(this,title,()->{
            AppDatabase db=AppDatabase.get(this);
            LibraryQuery query=LibraryQuery.forMediaIds(db,ids);
            boolean keep=false;
            try{
                int visible=query.count(db);
                PreviewRows refreshed=visible==previousCount?null:previewRows(db);
                keep=visible>0&&alive();
                return new GalleryPreview(query,visible,refreshed);
            }finally{
                if(!keep)GlobalSearch.discardSnapshot(db,query.rule);
            }
        },preview->{
            if(draft==null||saving)return;
            if(preview.refreshed!=null)setPreviews(preview.refreshed);
            if(preview.visible==0){
                Ui.toast(this,getString(R.string.tag_editor_none_available));
                return;
            }
            if(preview.visible<draft.media.size())Ui.toast(this,getString(R.string.tag_editor_visible_only,preview.visible,draft.media.size()));
            startActivity(new Intent(this,GalleryActivity.class)
                    .putExtra("query",preview.query.json())
                    .putExtra("title",title));
        });
    }

    static final class PreviewHolder extends RecyclerView.ViewHolder {
        final ImageView image;
        PreviewHolder(ImageView image){super(image);this.image=image;}
    }

    final class PreviewAdapter extends RecyclerView.Adapter<PreviewHolder> {
        final List<Models.MediaItem> items=new ArrayList<>();
        void setItems(List<Models.MediaItem> next){
            items.clear();
            items.addAll(next);
            notifyDataSetChanged();
        }
        @Override public int getItemCount(){return items.size();}
        @Override public PreviewHolder onCreateViewHolder(ViewGroup parent,int viewType){
            ImageView view=new ImageView(TagEditorActivity.this);
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setBackgroundColor(android.graphics.Color.BLACK);
            view.setClickable(true);
            view.setLongClickable(true);
            RecyclerView.LayoutParams lp=new RecyclerView.LayoutParams(Ui.dp(TagEditorActivity.this,80),Ui.dp(TagEditorActivity.this,80));
            lp.rightMargin=Ui.dp(TagEditorActivity.this,6);
            view.setLayoutParams(lp);
            return new PreviewHolder(view);
        }
        @Override public void onBindViewHolder(PreviewHolder holder,int position){
            Models.MediaItem image=items.get(position);
            holder.image.setContentDescription(image.name);
            if(shuffleScope==null){
                holder.image.setOnClickListener(v->{
                    if(strip!=null&&strip.getScrollState()!=RecyclerView.SCROLL_STATE_IDLE)return;
                    int pos=holder.getBindingAdapterPosition();
                    openPreviewViewer(pos!=RecyclerView.NO_POSITION?pos:position);
                });
                holder.image.setOnLongClickListener(v->{
                    openPendingGallery();
                    return true;
                });
            }
            ThumbnailLoader loader=ThumbnailLoader.get(TagEditorActivity.this);
            if(image.offline){
                loader.cancel(holder.image);
                int padding=Ui.dp(TagEditorActivity.this,26);
                holder.image.setPadding(padding,padding,padding,padding);
                holder.image.setScaleType(ImageView.ScaleType.CENTER);
                holder.image.setImageDrawable(new ToolbarIcons.Icon("offline",0xffb0b0b0));
            }else{
                holder.image.setPadding(0,0,0,0);
                holder.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                loader.load(image,holder.image,240);
            }
        }
        @Override public void onViewRecycled(PreviewHolder holder){
            ThumbnailLoader.get(TagEditorActivity.this).cancel(holder.image);
            holder.image.setImageDrawable(null);
            super.onViewRecycled(holder);
        }
    }
    void rebuild(){
        cancelPendingSearch();
        updateSearchUi();
        if(draft==null||saving||!alive())return;
        String text=search.getText().toString().trim();
        int width=currentListWidth();
        int currentLayout=sectionLayout("current"),groupLayout=sectionLayout("group"),allLayout=sectionLayout("all");
        String groupTitle=activeGroupName.isEmpty()?"标签组":"标签组 · "+activeGroupName;
        List<TagChipAdapter.Row> rows=buildRows(draft,text,width,currentLayout,groupLayout,allLayout,
                groupTitle,hasGroups,shortcutIds,compactPaint,regularPaint);
        commitRenderedRows(rows,text,width,currentLayout,groupLayout,allLayout);
    }
    private List<TagChipAdapter.Row> buildRows(TagDraft source,String text,int width,int currentLayout,int groupLayout,
            int allLayout,String groupTitle,boolean groupSelector,List<Long> shortcuts,Paint compact,Paint regular){
        List<Long> matched=rankedCandidates(source,text);
        List<TagChipAdapter.Chip> all=new ArrayList<>(matched.size());
        for(long id:matched)all.add(new TagChipAdapter.Chip(source,id));
        List<TagChipAdapter.Row> rows=new ArrayList<>();
        if(text.isEmpty()){
            List<TagChipAdapter.Chip> current=new ArrayList<>(),quick=new ArrayList<>(shortcuts.size());
            for(long id:source.tags.keySet())if(source.current(id))current.add(new TagChipAdapter.Chip(source,id));
            for(long id:shortcuts)if(source.tags.containsKey(id))quick.add(new TagChipAdapter.Chip(source,id));
            addSection(rows,"当前标签","current",current,width,currentLayout,compact,regular);
            int groupHeading=rows.size();
            addSection(rows,groupTitle,"group",quick,width,groupLayout,compact,regular);
            rows.get(groupHeading).header=groupTitle;
            rows.get(groupHeading).groupSelector=groupSelector;
        }
        addSection(rows,text.isEmpty()?"全部标签 ("+all.size()+")":"搜索结果 ("+all.size()+")","all",all,width,allLayout,compact,regular);
        return rows;
    }
    private static List<Long> rankedCandidates(TagDraft source,String text){
        List<Long> matched=source.candidates(TagGroups.ALL,text);
        if(text.isEmpty()||matched.size()<=1)return matched;
        String query=text.toLowerCase(Locale.ROOT);
        List<RankedTag> ranked=new ArrayList<>(matched.size());
        for(long id:matched)ranked.add(new RankedTag(id,matchRank(source,id,query)));
        ranked.sort(Comparator.comparingInt(RankedTag::rank));
        List<Long> ordered=new ArrayList<>(ranked.size());
        for(RankedTag item:ranked)ordered.add(item.id());
        return ordered;
    }
    private static int matchRank(TagDraft source,long id,String query){
        String name=source.label(id).toLowerCase(Locale.ROOT);
        if(name.equals(query))return 0;
        if(name.startsWith(query))return 1;
        String searchable=source.searchable.getOrDefault(id,"");
        int nl=searchable.indexOf('\n');
        boolean prefixAlias=false;
        while(nl>=0){
            int start=nl+1;
            int next=searchable.indexOf('\n',start);
            String alias=next<0?searchable.substring(start):searchable.substring(start,next);
            if(alias.equals(query))return 2;
            if(alias.startsWith(query))prefixAlias=true;
            nl=next;
        }
        if(prefixAlias)return 3;
        if(name.contains(query))return 4;
        return 5;
    }
    private void commitRenderedRows(List<TagChipAdapter.Row> rows,String text,int width,
            int currentLayout,int groupLayout,int allLayout){
        renderedRows=rows;
        renderedQuery=text;
        renderedWidth=width;
        renderedCurrentLayout=currentLayout;
        renderedGroupLayout=groupLayout;
        renderedAllLayout=allLayout;
        adapter.items(rows);
        updatePreviewScope();
        updateSaveUi();
    }
    private void updateSaveUi(){
        save.setEnabled(draft.dirty());
        save.setAlpha(save.isEnabled()?1f:.4f);
        save.setContentDescription("保存标签，"+ids.size()+" 张图片，"+draft.changes.size()+" 项更改");
    }
    private int sectionLayout(String section){
        SharedPreferences prefs=displayPrefs!=null?displayPrefs:getSharedPreferences("display",0);
        return prefs.getInt(layoutKey(section),0);
    }
    private void addSection(List<TagChipAdapter.Row> rows,String title,String section,List<TagChipAdapter.Chip> chips,
            int width,int layout,Paint compact,Paint regular){
        Paint paint=layout==0?compact:regular;
        int heading=rows.size();
        TagChipAdapter.section(rows,title,chips,width,paint,Ui.dp(this,layout==0?14:24),Ui.dp(this,layout==0?4:6),layout);
        rows.get(heading).menuKey=section;
        if("current".equals(section)){
            for(int i=heading+1;i<rows.size();i++)rows.get(i).markDraftChanges=true;
        }
    }
    private String layoutKey(String section){
        if("group".equals(section))return "tagEditorGroupLayout";
        if("current".equals(section))return "tagEditorCurrentLayout";
        return "tagEditorAllLayout";
    }
    void updateSearchUi(){
        String text=search.getText().toString().trim();
        clear.setVisibility(search.length()>0?View.VISIBLE:View.GONE);
        boolean searching=!text.isEmpty();
        strip.setVisibility(searching?View.GONE:View.VISIBLE);
        boolean canAdd=draft!=null&&!saving&&!removeOnly&&searching&&!draft.names.containsKey(text);
        addTag.setVisibility(canAdd?View.VISIBLE:View.GONE);
        if(canAdd){
            addTag.setText(getString(R.string.tag_editor_add_name,text));
            addTag.setContentDescription(getString(R.string.tag_editor_add_accessible,text));
        }
    }
    void chooseGroup(View anchor){if(draft==null||saving)return;TagGroupUi.chooseAnnotationGroup(this,anchor,annotationGroups,selected->refreshGroups(selected.id));}
    void refreshGroups(long preferred){
        int token=++groupGeneration;TaskUi.interactionWorker.execute(()->{try{
            TagGroups store=new TagGroups(AppDatabase.get(this));List<TagGroups.Group> groups=store.groups();TagGroups.Group choice=null;for(TagGroups.Group g:groups)if(g.id==preferred)choice=g;if(choice==null&&!groups.isEmpty())choice=groups.get(0);final TagGroups.Group active=choice;List<Long> ids=active==null?Collections.emptyList():store.shortcuts(active.id);
            runOnUiThread(()->{if(!alive()||token!=groupGeneration)return;annotationGroups=groups;group=active==null?0:active.id;activeGroupName=active==null?"":active.name;hasGroups=!groups.isEmpty();shortcutIds.clear();shortcutIds.addAll(ids);displayPrefs.edit().putLong("tagEditorGroup",group).apply();rebuild();});
        }catch(Exception error){runOnUiThread(()->{if(alive()&&token==groupGeneration)Ui.toast(this,SidecarManager.message(error));});}});
    }
    private void applySectionView(String section,int columns,int headerTop){
        displayPrefs.edit().putInt(layoutKey(section),columns).apply();
        rebuild();
        for(int i=0;i<adapter.getCount();i++){
            if(section.equals(adapter.getItem(i).menuKey)){
                list.setSelectionFromTop(i,headerTop-list.getPaddingTop());
                break;
            }
        }
    }
    PopupMenu sectionMenu(String section,View anchor){
        PopupMenu menu=new PopupMenu(this,anchor,Gravity.END);
        boolean groups="group".equals(section);
        if(groups){
            menu.getMenu().add(0,0,0,"创建新组");
            menu.getMenu().add(0,1,1,"编辑此组").setEnabled(group>0);
            menu.getMenu().add(0,2,2,"删除此组").setEnabled(group>0);
        }
        SubMenu views=menu.getMenu().addSubMenu(0,50,3,"视图");
        String[] labels={"流","1列","2列","3列","4列"};
        for(int i=0;i<labels.length;i++)views.add(0,100+i,i,labels[i]);
        int headerTop=anchor.getParent() instanceof View?((View)anchor.getParent()).getTop():0;
        menu.setOnMenuItemClickListener(item->{
            int n=item.getItemId();
            if(n>=100&&n<100+labels.length){
                applySectionView(section,n-100,headerTop);
                return true;
            }
            if(n==50)return false;
            if(groups&&n==0)TagGroupEditor.open(this,0,id->{sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refreshGroups(id);});
            if(groups&&n==1)TagGroupEditor.open(this,group,id->{sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refreshGroups(id);});
            if(groups&&n==2){long deleting=group;String label=activeGroupName;
                AlbumReferences.beforeDeletion(this,java.util.Collections.singleton(deleting),true,false,impact->
                Ui.confirmDanger(this,"删除此组","是否删除“"+label+"”？标签与图片标注保留。"+impact,()->TaskUi.notice(this,"删除标签组",p->{new TagGroups(AppDatabase.get(this)).delete(deleting);return "已删除标签组";},()->{sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));refreshGroups(0);})));}return true;
        });menu.show();return menu;
    }
    void create(){if(draft==null||saving)return;if(removeOnly){Ui.toast(this,"移除模式只处理已有标签");return;}String name=search.getText().toString().trim();if(name.isEmpty())TagUi.input(this,"新建标签","标签名称","",this::stage);else stage(name);}
    void stage(String name){
        if(draft==null||saving)return;
        String value=name.trim();if(value.isEmpty()){Ui.toast(this,"请输入标签名");return;}
        TaskUi.load(this,"新建标签",()->{
            AppDatabase db=AppDatabase.get(this);Long existing=draft.names.get(value);
            return db.getTag(existing!=null&&existing>0?existing:db.createTag(value));
        },tag->{if(draft==null)return;draft.register(tag);draft.set(tag.id,TagDraft.ADD);setResult(RESULT_OK);
            sendBroadcast(new Intent(getPackageName()+".FILES_CHANGED").setPackage(getPackageName()));
            if(search.length()>0)search.setText("");else rebuild();});
    }
    void more(){
        if(draft==null||saving)return;PopupMenu menu=new PopupMenu(this,save);menu.getMenu().add(0,0,0,"选择标签组");if(previous>0)menu.getMenu().add(0,4,1,"复制上一张的标签");
        menu.setOnMenuItemClickListener(item->{int n=item.getItemId();if(n==0)chooseGroup(save);if(n==2)bulkInput();if(n==3){draft.changes.clear();rebuild();}if(n==4)TaskUi.load(this,"读取上一张标签",()->AppDatabase.get(this).getTagsForMedia(previous),tags->{for(Models.Tag tag:tags)draft.add(tag.name);rebuild();});return true;});menu.show();
    }
    void bulkInput(){
        LinearLayout body=TagUi.column(this);body.setPadding(Ui.dp(this,16),0,Ui.dp(this,16),Ui.dp(this,8));
        EditText value=TagUi.field(this,"每行一个标签");value.setSingleLine(false);
        value.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        value.setMinLines(4);value.setGravity(Gravity.TOP);body.addView(value);
        AlertDialog dialog=TagUi.dialog(this,removeOnly?"批量移除标签":"批量添加标签","内容先加入草稿，点击保存后生效")
                .setView(body).setPositiveButton("加入草稿",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            String text=value.getText().toString();
            Button submit=dialog.getButton(-1);
            submit.setEnabled(false);
            TaskUi.interactionWorker.execute(()->{
                try{
                    Set<String> names=BatchTagEditor.parse(AppDatabase.get(this),text);
                    if(names.isEmpty())throw new IllegalArgumentException("请输入标签");
                    runOnUiThread(()->{
                        if(!alive()||!dialog.isShowing()||draft==null)return;
                        submit.setEnabled(true);
                        for(String name:names){
                            if(removeOnly){
                                Long id=draft.names.get(name);
                                if(id!=null)draft.set(id,TagDraft.REMOVE);
                            }else draft.add(name);
                        }
                        dialog.dismiss();rebuild();
                    });
                }catch(Exception error){runOnUiThread(()->{
                    if(!alive()||!dialog.isShowing())return;
                    submit.setEnabled(true);value.setError(SidecarManager.message(error));
                });}
            });
        }));
        dialog.show();
    }
    void commit(){
        if(draft==null||!draft.dirty()||saving)return;saving=true;save.setEnabled(false);cancelPendingSearch();
        ProgressDialog dialog=new ProgressDialog(this);dialog.setTitle("保存标签");dialog.setMessage("正在保存到图库…");dialog.setCancelable(false);dialog.setButton(-2,"取消",(d,n)->{});dialog.show();ActionStyle.dialog(dialog,false);TaskUi.Progress progress=new TaskUi.Progress(this,dialog);dialog.getButton(-2).setOnClickListener(v->{progress.cancelled=true;dialog.setMessage("正在取消，尚未提交的更改将撤回…");});
        TaskUi.worker.execute(()->{
            try{
                if(shuffleScope==null)draft.commit(this,progress);
                else synchronized(SidecarManager.LOCK){
                    var valid=shuffleScope.valid(this,ids);
                    if(valid.size()!=ids.size()){
                        runOnUiThread(()->confirmSubset(dialog,valid));
                        return;
                    }
                    draft.commit(this,progress);
                }
                MetadataQueue.changed(this);
                runOnUiThread(()->{if(alive()){
                    dialog.dismiss();setResult(RESULT_OK);
                    Ui.toast(this,"标签已存入图库 · "+ids.size()+" 张");
                    finish();
                }});
            }catch(Exception error){runOnUiThread(()->{if(alive()){
                dialog.dismiss();saving=false;rebuild();
                Ui.toast(this,progress.cancelled?"已取消保存":"标签保存失败 · "+SidecarManager.message(error));
            }});}
        });
    }

    private void confirmSubset(ProgressDialog dialog,List<Long> valid){
        if(!alive())return;
        dialog.dismiss();
        saving=false;
        if(valid.isEmpty()){Ui.toast(this,"选区已失效，未修改");finish();return;}
        rebuild();
        onFilesChanged();
        new GalleryDialogBuilder(this).setTitle("所选图片已变化")
                .setMessage("跳过 "+(ids.size()-valid.size())+" 张。只保存剩余 "+valid.size()+" 张的标签？")
                .setNegativeButton("取消",null)
                .setPositiveButton("继续",(d,n)->{
                    shuffleScope=shuffleScope.narrow(valid);
                    ids=shuffleScope.ids;
                    draft.media.retainAll(new HashSet<>(ids));
                    commit();
                }).show();
    }
    @Override public void onBackPressed(){
        if(saving)return;
        if(draft==null||!draft.dirty()){super.onBackPressed();return;}
        new GalleryDialogBuilder(this,true).setTitle("放弃本次标签更改？")
                .setMessage("未保存的图片标注将放弃；已经新建的标签会保留在图库。")
                .setNegativeButton("继续编辑",null)
                .setPositiveButton("放弃",(dialog,which)->finish()).show();
    }
    @Override protected void onSaveInstanceState(Bundle out){out.putLong("group",group);out.putString("search",search.getText().toString());try{out.putString("draft",draft==null?restored:draft.json());}catch(JSONException ignored){}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){groupGeneration++;cancelPendingSearch();uiHandler.removeCallbacksAndMessages(null);if(searchWorker!=null)searchWorker.shutdownNow();super.onDestroy();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==ASSIST&&result==RESULT_OK&&alive()){
            setResult(RESULT_OK);
            try{if(draft!=null)restored=draft.json();}catch(JSONException ignored){}
            draft=null;renderedRows=null;save.setEnabled(false);load();
        }
    }
}
