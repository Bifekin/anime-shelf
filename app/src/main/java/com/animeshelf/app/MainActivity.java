package com.animeshelf.app;

import android.Manifest;
import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.rename.BatchRenameActivity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends BaseGalleryActivity {

    private static final int REQ_MEDIA = 100;
    static final long BACK_EXIT_INTERVAL_MS=2_000;
    private long backMenuOpenedAt=-1;

    private AppDatabase db;
    private FrameLayout content;
    private TextView title;
    private int tab;
    static final int SHUFFLE=7;
    private int beforeShuffle;
    private ShuffleGridController.State shuffleState;
    ShuffleGridController shuffle;
    private PagedGrid.Position savedPhotoAnchor;
    private long tagGroup=TagGroups.ALL;
    private TagBrowser tagBrowser;
    private FolderBrowser folderBrowser;private RatingBrowser ratingBrowser;private String[] savedFolderSelection;
    private ModelRecommendationBrowser modelRecommendations;
    private int sectionGeneration;
    private String albumSearch="";private AlbumBrowser albumBrowser;private boolean albumSearchExpanded;private long[] savedAlbumSelection;
    private String folderSearch="",tagSearch="";private boolean folderSearchExpanded;
    private boolean tagSearchVisible;
    private long[] savedTagSelection;private boolean savedTagSelecting;
    private final android.os.Handler searchHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refreshSearch=this::loadPhotos;
    private boolean firstResume = true;

    private SidecarManager sidecar;

    private MediaAdapter photosAdapter;
    private MediaRecyclerView photosGrid;
    private SelectionDrag photosDrag;
    private int photoTotal;private LinearLayout photoSelectionTop;
    private LinearLayout selectionActions;
    private EditText search;
    private MediaBrowseUi browseUi;private boolean mediaFilterExpanded;
    private LinearLayout selectionBar;
    private TextView selectionCount;
    private String filter = "all";
    private String query = "";
    private int loadSeq;
    private boolean checkingInterruptedTasks,foreground;
    BookmarkPanel drawerBookmarks;
    private boolean recoveringStartup;
    private TextView startupStatusView;
    private Runnable showStartupIndicator;
    private Bundle deferredStartupState;
    private Intent startupGallery;
    private PagedGrid photosPager;
    private final Map<String, TextView> filterChips = new LinkedHashMap<>();
    private View bottomNavContainer;
    private StudioNavigation shortcuts;
    private boolean bottomNavAutoHidden;
    private boolean keyboardRaised;
    private float bottomNavAnimationTarget = Float.NaN;
    private boolean bottomNavDragging;
    private int bottomNavLastDy;
    private int bottomNavRunDy;
    private boolean lastHideHomeShortcuts;
    private boolean lastShowGroupHeaders = true;
    private boolean lastPhotoSelectionMode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.prepare(this);
        super.onCreate(savedInstanceState);
        db = AppDatabase.get(this);
        if(getLastNonConfigurationInstance() instanceof ShuffleGridController.State retained)shuffleState=retained;

        sidecar = new SidecarManager(this, db);
        setContentView(R.layout.activity_main);
        Ui.blueChrome(this,((ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        content = findViewById(R.id.content);
        bottomNavContainer = findViewById(R.id.bottomNavContainer);
        var surface=GalleryTone.of(this);
        findViewById(R.id.bottomNav).setBackgroundColor(surface.card);
        findViewById(R.id.bottomNavDivider).setBackgroundColor(surface.edge);
        lastHideHomeShortcuts = hideHomeShortcuts();
        lastShowGroupHeaders = DisplayOptions.showGroupHeaders(this);
        title = findViewById(R.id.title);
        title.setAccessibilityHeading(true);
        TextView navBtn = findViewById(R.id.btnNavigation);
        Ui.setVectorIcon(navBtn, R.drawable.ic_nav_menu);
        navBtn.setOnClickListener(v->{if(shuffle!=null&&(shuffle.selecting()||shuffle.child())){shuffle.back();}else if(tagBrowser!=null&&tagBrowser.isSelecting())tagBrowser.cancelSelection();else if(tab==0&&photosAdapter!=null&&photosAdapter.isSelectionMode()){photosAdapter.setSelectionMode(false);updateSelectionBar();}else navigation();});
        toolbarIcon(R.id.btnSearch,"search",getString(R.string.action_search),this::searchCurrent);
        toolbarIcon(R.id.btnSort,"sort",getString(R.string.action_sort),this::sortCurrent);
        toolbarIcon(R.id.btnView,"grid",getString(R.string.action_view_mode),this::viewCurrent);
        TextView moreBtn = findViewById(R.id.topBadge);
        Ui.setVectorIcon(moreBtn, R.drawable.ic_nav_more);
        moreBtn.setOnClickListener(v->moreCurrent());
        toolbarIcon(R.id.btnAlbumAdd,"add",getString(R.string.action_new_album),()->{if(albumBrowser!=null)albumBrowser.createMenu();});
        shortcuts=new StudioNavigation(this,()->navigate(NavigationMenu.SEARCH));
        bindBottomNav();
        observeFilenameKeyboard();
        findViewById(R.id.btnSearch).setOnLongClickListener(v->{
            if(shuffle!=null||recoveringStartup||isPhotoSelectionMode())return false;
            navigate(NavigationMenu.SEARCH);
            return true;
        });
        getWindow().setStatusBarColor(GalleryPalette.toolbar(this));
        getWindow().getDecorView().setSystemUiVisibility(getWindow().getDecorView().getSystemUiVisibility()&~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        tagGroup=StartupView.lastTagGroup(this);
        if(savedInstanceState!=null){tagGroup=savedInstanceState.getLong("tagGroup",tagGroup);filter=savedInstanceState.getString("filter","all");query=savedInstanceState.getString("query","");albumSearch=savedInstanceState.getString("albumSearch","");folderSearch=savedInstanceState.getString("folderSearch","");tagSearch=savedInstanceState.getString("tagSearch","");tagSearchVisible=savedInstanceState.getBoolean("tagSearchVisible");}
        if(savedInstanceState!=null)savedFolderSelection=savedInstanceState.getStringArray("folderSelection");
        if(savedInstanceState!=null&&savedInstanceState.containsKey("homeAnchor")){
            savedPhotoAnchor=new PagedGrid.Position(savedInstanceState.getLongArray("homeAnchor"),
                    savedInstanceState.getInt("homeIndex"),-1,savedInstanceState.getInt("homeOffset"),
                    savedInstanceState.getLong("homeStack"),savedInstanceState.getInt("homeHeight"));
        }
        if(savedInstanceState!=null)savedAlbumSelection=savedInstanceState.getLongArray("albumSelection");
        if(savedInstanceState!=null)albumSearchExpanded=savedInstanceState.getBoolean("albumSearchExpanded",!albumSearch.isEmpty());
        if(savedInstanceState!=null)folderSearchExpanded=savedInstanceState.getBoolean("folderSearchExpanded",!folderSearch.isEmpty());
        if(savedInstanceState!=null)mediaFilterExpanded=savedInstanceState.getBoolean("mediaFilterExpanded",!query.isEmpty());
        if(savedInstanceState!=null){savedTagSelection=savedInstanceState.getLongArray("tagSelection");savedTagSelecting=savedInstanceState.getBoolean("tagSelecting");}
        if(!db.isOpened()&&AppDatabase.hasExistingDatabaseFile(this)){
            warmUpStartup(savedInstanceState);
            return;
        }
        try{
            if(FolderOps.needsRecovery(this)){
                recoverStartup(savedInstanceState);
                return;
            }
        }catch(Exception error){Ui.toast(this,SidecarManager.message(error));}
        openStartupView(savedInstanceState);
    }

    private void warmUpStartup(Bundle savedInstanceState){
        recoveringStartup=true;
        deferredStartupState=savedInstanceState;
        startupControls(false);
        boolean upgrading=AppDatabase.needsUpgrade(this);
        TextView message=Ui.muted(this,getString(upgrading?R.string.startup_upgrading_library:R.string.startup_loading_library));
        message.setGravity(android.view.Gravity.CENTER);
        message.setVisibility(upgrading?View.VISIBLE:View.INVISIBLE);
        startupStatusView=message;
        content.addView(message,new FrameLayout.LayoutParams(-1,-1));
        if(!upgrading){
            showStartupIndicator=()->{
                if(recoveringStartup&&startupStatusView!=null)startupStatusView.setVisibility(View.VISIBLE);
            };
            searchHandler.postDelayed(showStartupIndicator,180L);
        }
        android.content.Context app=getApplicationContext();
        TaskUi.worker.execute(()->{
            String warning=null;
            try{
                AppDatabase appDb=AppDatabase.get(app);
                appDb.prepareForUpgradeIfNeeded();
                appDb.getWritableDatabase();
                if(FolderOps.needsRecovery(app)){
                    runOnUiThread(()->{
                        if(isFinishing()||isDestroyed()||!recoveringStartup||startupStatusView==null)return;
                        if(showStartupIndicator!=null){searchHandler.removeCallbacks(showStartupIndicator);showStartupIndicator=null;}
                        startupStatusView.setText(R.string.startup_recovering_folders);
                        startupStatusView.setVisibility(View.VISIBLE);
                    });
                    FolderOps.recover(app);
                }
            }catch(Exception error){
                warning=SidecarManager.message(error);
            }
            String result=warning;
            runOnUiThread(()->{
                if(showStartupIndicator!=null){searchHandler.removeCallbacks(showStartupIndicator);showStartupIndicator=null;}
                if(isFinishing()||isDestroyed())return;
                if(startupStatusView!=null){content.removeView(startupStatusView);startupStatusView=null;}
                recoveringStartup=false;
                startupControls(true);
                openStartupView(deferredStartupState);
                deferredStartupState=null;
                if(result!=null)Ui.toast(this,result);
                if(foreground){
                    AutoScan.resume(this);
                    resumeLibrary(false);
                }
            });
        });
    }

    private void recoverStartup(Bundle savedInstanceState){
        recoveringStartup=true;
        deferredStartupState=savedInstanceState;
        startupControls(false);
        TextView message=Ui.muted(this,getString(R.string.startup_recovering_folders));
        message.setGravity(android.view.Gravity.CENTER);
        startupStatusView=message;
        content.addView(message,new FrameLayout.LayoutParams(-1,-1));
        TaskUi.worker.execute(()->{
            String warning=null;
            try{FolderOps.recover(getApplicationContext());}
            catch(Exception error){warning=SidecarManager.message(error);}
            String result=warning;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                if(startupStatusView!=null){content.removeView(startupStatusView);startupStatusView=null;}
                recoveringStartup=false;
                startupControls(true);
                openStartupView(deferredStartupState);
                deferredStartupState=null;
                if(result!=null)Ui.toast(this,result);
                if(foreground){
                    AutoScan.resume(this);
                    resumeLibrary(false);
                }
            });
        });
    }

    private void startupControls(boolean enabled){
        if(shortcuts!=null)shortcuts.enabled(enabled);
        for(int id:new int[]{R.id.btnNavigation,R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge,R.id.btnAlbumAdd,R.id.navTabAll,R.id.navTabFolders,R.id.navTabAlbums,R.id.navTabTags,R.id.navTabShuffle})
            findViewById(id).setEnabled(enabled);
    }

    private void openStartupView(Bundle savedInstanceState){
        if(savedInstanceState!=null&&savedInstanceState.containsKey("tab"))showSection(savedInstanceState.getInt("tab",3));
        else if(getIntent().hasExtra("section"))showSection(getIntent().getIntExtra("section",3));
        else{
            int startup=StartupView.destination(this);
            startupGallery=startup==StartupView.LAST?StartupView.lastGallery(this):null;
            navigate(startup==StartupView.LAST?StartupView.lastHome(this):startup);
        }
        if(tab==0&&photosPager!=null)photosPager.restoreFilenameAnchor(savedInstanceState);
    }

    @Override protected boolean allowsAutoScan(){return !recoveringStartup;}
    // The last media filter survives a trip to another tab. It only belongs to tab 0.
    @Override boolean browsingPage(){
        return !recoveringStartup&&tab!=6&&(tab!=0||!managementFilter(filter));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (db == null||themeRestarting()) return;
        if(photosGrid!=null){
            photosGrid.refreshPresentation();
            photosGrid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(this));
        }
        foreground=true;
        if(drawerBookmarks!=null)drawerBookmarks.resume();
        boolean hideShortcuts=hideHomeShortcuts();
        int visibility=hideShortcuts?View.GONE:View.VISIBLE;
        findViewById(R.id.bottomNav).setVisibility(visibility);
        findViewById(R.id.bottomNavDivider).setVisibility(visibility);
        if(hideShortcuts!=lastHideHomeShortcuts){
            lastHideHomeShortcuts=hideShortcuts;
            if(!hideShortcuts&&!isPhotoSelectionMode())setBottomNavAutoHidden(false,false);
        }
        applyBottomChromePadding();
        boolean showHeaders=DisplayOptions.showGroupHeaders(this);
        boolean headerPrefChanged=showHeaders!=lastShowGroupHeaders;
        lastShowGroupHeaders=showHeaders;
        if(!recoveringStartup)resumeLibrary(headerPrefChanged&&tab==0);
    }

    private static final int SEARCH_REQUEST=5301;
    private String searchRevision;
    private volatile int libraryGeneration;
    private void resumeLibrary(boolean reloadPhotoOptions){
        int token=++libraryGeneration;
        if(tab!=SHUFFLE)StartupView.home(this,selectedNavigation());
        else if(shuffle!=null){
            if(shuffle.session.current(this))shuffle.resume();
            else restartShuffle(shuffle);
        }
        checkInterruptedTasks();
        View rootView=((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);
        if(rootView instanceof ViewGroup)FileTaskBanner.refresh(this,(ViewGroup)rootView,1);
        android.content.Context app=getApplicationContext();
        TaskUi.worker.execute(()->{
            try{MetadataQueue.changed(app);}
            catch(Exception error){android.util.Log.w("AnimeShelf","Cannot refresh pending metadata",error);}
        });
        boolean verifyGallery=!firstResume&&tab==0&&photosPager!=null&&photosPager.onGalleryResume();
        String before=verifyGallery?null:searchRevision;
        searchRevision=null;
        if(firstResume)com.animeshelf.app.hidden.HiddenRecovery.request(AppDatabase.get(app));
        else if(shuffle==null&&reloadPhotoOptions)filterPhotos();
        else if(shuffle==null&&before==null)refreshSection();
        else if(shuffle==null)TaskUi.worker.execute(()->{
            if(token!=libraryGeneration)return;
            boolean changed=true;
            try{changed=!before.equals(BrowseIndexCache.revision(AppDatabase.get(app)));}
            finally{
                if(changed)runOnUiThread(()->{
                    if(token==libraryGeneration&&foreground&&!isDestroyed())refreshSection();
                });
            }
        });
        firstResume=false;
        if(startupGallery!=null){
            Intent last=startupGallery;
            startupGallery=null;
            startActivity(last);
        }
    }
    @Override protected void onPause(){
        libraryGeneration++;
        foreground=false;
        if(shuffle!=null)shuffle.pause();
        backMenuOpenedAt=-1;
        super.onPause();
    }

    private void checkInterruptedTasks(){
        FileJobs jobs=FileJobs.get(this);
        if(jobs.interruptionNoticeShown||checkingInterruptedTasks)return;
        checkingInterruptedTasks=true;
        TaskUi.worker.execute(()->{
            int count;
            try{jobs.recoverConvergences();count=jobs.interruptedCount();}
            catch(Exception error){count=0;}
            int interrupted=count;
            runOnUiThread(()->{
                checkingInterruptedTasks=false;
                if(!foreground||isFinishing()||isDestroyed()||jobs.interruptionNoticeShown)return;
                jobs.interruptionNoticeShown=true;
                if(interrupted==0)return;
                new GalleryDialogBuilder(this).setTitle("有未完成的文件任务")
                        .setMessage("上次退出时有 "+interrupted+" 个文件任务尚未完成。可以在文件任务中查看结果或继续。")
                        .setNegativeButton("稍后",null)
                        .setPositiveButton("查看任务",(dialog,which)->startActivity(
                                new Intent(this,FileJobsActivity.class).putExtra("onlyUnfinished",true))).show();
            });
        });
    }

    @Override protected void clearSubmittedSelection(java.util.Set<Long> ids){
        if(shuffle!=null)shuffle.submitted(ids);
        else if(photosAdapter!=null&&photosAdapter.removeSubmittedSelection(ids))updateSelectionBar();
    }
    void completeFileSelection(){if(shuffle!=null){shuffle.clearSelection();shuffle.reloadAll();}else if(photosAdapter!=null){photosAdapter.setSelectionMode(false);updateSelectionBar();}}
    @Override protected void onFilesChanged(){
        View rootView=((ViewGroup)findViewById(android.R.id.content)).getChildAt(0);
        if(rootView instanceof ViewGroup)FileTaskBanner.refresh(this,(ViewGroup)rootView,1);
        libraryGeneration++;
        if(!recoveringStartup)refreshSection();
    }

    private void refreshSection(){
        if(shuffle!=null)shuffle.reload();
        else if(tab==0&&photosPager!=null)photosPager.refreshVisible(photosGrid);
        else if(albumBrowser!=null)albumBrowser.reload();
        else if(folderBrowser!=null)folderBrowser.reload();
        else if(tagBrowser!=null)tagBrowser.reload();
        else if(ratingBrowser!=null)ratingBrowser.reload();
        else if(modelRecommendations!=null)modelRecommendations.reload();
        else showSection(tab);
    }

    @Override protected void onModelStateChanged() {
        if(shuffle!=null)shuffle.reload();
        else if (!recoveringStartup && tab == 0 && photosPager != null) photosPager.refreshVisible(photosGrid);
    }

    @Override public void onBackPressed(){
        if(recoveringStartup){super.onBackPressed();return;}
        if(shuffle!=null&&shuffle.back())return;
        if(folderBrowser!=null&&folderBrowser.selection!=null&&folderBrowser.selection.active())folderBrowser.selection.cancel();
        else if(albumBrowser!=null&&albumBrowser.selection.active())albumBrowser.selection.cancel();
        else if(tagBrowser!=null&&tagBrowser.isSelecting())tagBrowser.cancelSelection();
        else if(ratingBrowser!=null&&ratingBrowser.selection.active())ratingBrowser.selection.cancel();
        else if(modelRecommendations!=null&&modelRecommendations.selection.active())modelRecommendations.selection.cancel();
        else if(tab==0&&photosAdapter!=null&&photosAdapter.isSelectionMode()){photosAdapter.setSelectionMode(false);updateSelectionBar();}
        else if(tagBrowser!=null&&tagBrowser.searchVisible())tagBrowser.toggleSearch();
        else if(albumBrowser!=null&&albumBrowser.header!=null&&albumBrowser.header.expanded())albumBrowser.search();
        else if(folderBrowser!=null&&folderBrowser.header!=null&&folderBrowser.header.expanded())folderBrowser.search();
        else if(tab==0&&browseUi!=null&&browseUi.expanded())browseUi.toggle();
        else navigation(true);
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        if(!intent.hasExtra("section"))return;
        int section=intent.getIntExtra("section",3);
        if(recoveringStartup){
            if(deferredStartupState==null)deferredStartupState=new Bundle();
            deferredStartupState.putInt("tab",section);
        }else showSection(section);
    }
    private void toolbarIcon(int id,String icon,String label,Runnable action){android.widget.ImageButton b=findViewById(id);b.setImageDrawable(new ToolbarIcons.Icon(icon,android.graphics.Color.WHITE));b.setContentDescription(label);b.setTooltipText(label);ActionStyle.icon(b);b.setOnClickListener(v->action.run());}
    private void searchCurrent(){
        if(tab==0&&browseUi!=null){browseUi.toggle();return;}
        if(tab==2&&tagBrowser!=null){tagBrowser.toggleSearch();return;}if(folderBrowser!=null){folderBrowser.search();return;}
        if(albumBrowser!=null){albumBrowser.search();return;}
        if(search==null)return;boolean show=search.getVisibility()!=View.VISIBLE;search.setVisibility(show?View.VISIBLE:View.GONE);android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(show){search.requestFocus();search.post(()->keyboard.showSoftInput(search,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));}else{keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);search.setText("");}
    }
    private void sortCurrent(){if(modelRecommendations!=null)modelRecommendations.sort();else if(ratingBrowser!=null)ratingBrowser.sort();else if(tab==0)DisplayOptions.show(this,findViewById(R.id.btnSort),photosQuery(),photosPager!=null&&photosPager.ready()?photosPager.activeQuery():null,this::loadPhotos);else if(albumBrowser!=null)albumBrowser.sort();else if(tagBrowser!=null)tagBrowser.sort();else if(folderBrowser!=null)folderBrowser.sort();}
    private void viewCurrent(){if(modelRecommendations!=null)modelRecommendations.presentation();else if(ratingBrowser!=null)ratingBrowser.presentation();else if(tab==0)DisplayOptions.views(this,photosGrid,this::refreshPhotoPresentation);else if(albumBrowser!=null)albumBrowser.presentation();else if(tagBrowser!=null)tagBrowser.presentation();else if(folderBrowser!=null)folderBrowser.presentation();}
    private void moreCurrent(){
        if(shuffle!=null){shuffle.menu();return;}
        if(tab==0&&photosPager!=null){if(photosAdapter.isSelectionMode())SelectionUi.menu(this,findViewById(R.id.topBadge),photosAdapter.getSelectedList(),photosPager.query,this::loadPhotos);else MediaBrowseUi.menu(this,findViewById(R.id.topBadge),photosPager.query,this::refreshPhotoPresentation,()->{
            CustomOrder.show(this,photosPager.query,java.util.Collections.emptyList(),this::loadPhotos);
        },photosPager,null);}
        else if(albumBrowser!=null)albumBrowser.more();
        else if(tagBrowser!=null)tagBrowser.more();
        else if(folderBrowser!=null&&!folderBrowser.nested)folderBrowser.more();
    }
    private void bindBottomNav(){
        View all=findViewById(R.id.navTabAll),folders=findViewById(R.id.navTabFolders),
                albums=findViewById(R.id.navTabAlbums),tags=findViewById(R.id.navTabTags),
                shuffle=findViewById(R.id.navTabShuffle);
        if(all!=null)all.setOnClickListener(v->{filter="all";showSection(0);});
        if(folders!=null)folders.setOnClickListener(v->showSection(3));
        if(albums!=null)albums.setOnClickListener(v->showSection(1));
        if(tags!=null)tags.setOnClickListener(v->showSection(2));
        shuffle.setOnClickListener(v->{
            if(tab==SHUFFLE)return;
            if(foreground&&!recoveringStartup&&!isPhotoSelectionMode())showSection(SHUFFLE);
        });
    }
    private void updateBottomNav(int activeTab){
        int[] ids={R.id.navTabAll,R.id.navTabFolders,R.id.navTabAlbums,R.id.navTabTags,R.id.navTabShuffle};
        int[] icons={R.drawable.ic_tab_all,R.drawable.ic_tab_folders,R.drawable.ic_tab_albums,R.drawable.ic_tab_tags,0};
        int[] mapped={0,3,1,2,SHUFFLE};
        boolean pending=activeTab==0&&"pending".equals(filter);
        int activeColor=GalleryPalette.accent(this);
        int mutedColor=getColor(R.color.muted);
        int iconSize=Ui.dp(this,20);
        for(int i=0;i<ids.length;i++){
            TextView tv=findViewById(ids[i]);
            if(tv==null)continue;
            boolean active=!pending&&((mapped[i]==activeTab)||(mapped[i]==3&&activeTab==4));
            int tint=active?activeColor:mutedColor;
            tv.setTextColor(tint);
            tv.setTypeface(null,active?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL);
            shortcuts.mark(tv,active);
            tv.setSelected(active);
            android.graphics.drawable.Drawable d=icons[i]==0?new ToolbarIcons.Icon("shuffle",tint):getDrawable(icons[i]);
            if(d!=null){
                d=d.mutate();
                if(icons[i]!=0)d.setTint(tint);
                d.setBounds(0,0,iconSize,iconSize);
                tv.setCompoundDrawablesRelative(null,d,null,null);
            }
        }
    }
    void showSection(int index){
        if(index==SHUFFLE&&shuffle!=null)return;
        if(index==SHUFFLE&&tab!=SHUFFLE){
            beforeShuffle=tab;
            if(tab==0&&photosPager!=null)savedPhotoAnchor=photosPager.position();
        }
        releaseShuffle(true);
        photosDrag=null;
        MediaBrowseUi.saveAction(this,false);
        if(browseUi!=null){mediaFilterExpanded=browseUi.expanded();browseUi.close();browseUi=null;}
        toolbarIcon(R.id.btnSearch,"search",getString(R.string.action_search),this::searchCurrent);
        toolbarIcon(R.id.btnSort,"sort",getString(R.string.action_sort),this::sortCurrent);
        toolbarIcon(R.id.btnView,"grid",getString(R.string.action_view_mode),this::viewCurrent);
        if(photoSelectionTop!=null){((ViewGroup)photoSelectionTop.getParent()).removeView(photoSelectionTop);photoSelectionTop=null;}
        if(index<0||index>SHUFFLE)index=3;
        if(albumBrowser!=null){albumSearch=albumBrowser.text;albumSearchExpanded=albumBrowser.header.expanded();albumBrowser.selection.cancel();albumBrowser.header.close();}
        if(folderBrowser!=null){if(folderBrowser.selection!=null)folderBrowser.selection.cancel();folderSearch=folderBrowser.text;if(folderBrowser.header!=null){folderSearchExpanded=folderBrowser.header.expanded();folderBrowser.header.close();}}
        if(tagBrowser!=null){tagSearch=tagBrowser.search.getText().toString();tagSearchVisible=tagBrowser.searchVisible();tagBrowser.detachHeader();}
        if(ratingBrowser!=null&&ratingBrowser.selection.active())ratingBrowser.selection.cancel();
        if(modelRecommendations!=null&&modelRecommendations.selection.active())modelRecommendations.selection.cancel();
        searchHandler.removeCallbacks(refreshSearch);
        tab=index;ratingBrowser=null;modelRecommendations=null;sectionGeneration++;if(photosPager!=null){photosPager.close();photosPager=null;}content.removeAllViews();filterChips.clear();photosAdapter=null;photosGrid=null;photoTotal=0;search=null;selectionBar=null;selectionCount=null;tagBrowser=null;folderBrowser=null;albumBrowser=null;
        // Revoke any outgoing image before attaching the next section's controls.
        recheckThemeArt();
        lastPhotoSelectionMode=false;bottomNavDragging=false;bottomNavLastDy=0;bottomNavRunDy=0;
        if(index!=0)setBottomNavAutoHidden(false,false);
        applyBottomChromePadding();
        TextView nav=findViewById(R.id.btnNavigation);Ui.setVectorIcon(nav,R.drawable.ic_nav_menu);nav.setContentDescription(getString(R.string.nav_drawer_desc));nav.setTooltipText(nav.getContentDescription());
        findViewById(R.id.btnAlbumAdd).setVisibility(index==1?View.VISIBLE:View.GONE);
        findViewById(R.id.btnSearch).setVisibility(index>=5?View.GONE:View.VISIBLE);findViewById(R.id.btnSort).setVisibility(index==SHUFFLE?View.GONE:View.VISIBLE);findViewById(R.id.btnView).setVisibility(index<=3||index==SHUFFLE?View.GONE:View.VISIBLE);findViewById(R.id.topBadge).setVisibility(index>=4?View.GONE:View.VISIBLE);
        title.setOnClickListener(null);title.setOnLongClickListener(null);
        MarqueeTitleUi.enable(title);
        title.setText(switch(index){
            case 1->R.string.nav_dest_albums;
            case 2->R.string.nav_dest_tags;
            case 3->R.string.nav_dest_folders;
            case 4->R.string.nav_dest_nested;
            case 5->R.string.nav_dest_ratings;
            case 6->R.string.nav_dest_model_recommendations;
            case SHUFFLE->R.string.shuffle_browse;
            default->R.string.nav_dest_all;
        });
        updateBottomNav(index);
        if(foreground&&index!=SHUFFLE)StartupView.home(this,selectedNavigation());
        if(index==SHUFFLE)showShuffle();else if(index==0)showPhotos();else if(index==1)showAlbums();else if(index==2)showTags();else if(index==3||index==4){folderBrowser=new FolderBrowser(this,index==4,folderSearch);content.addView(folderBrowser);folderBrowser.attachHeader(title,folderSearchExpanded||!folderSearch.isEmpty());folderBrowser.selection.restore(savedFolderSelection);savedFolderSelection=null;}else if(index==5)showRatings();else{
            modelRecommendations=new ModelRecommendationBrowser(this);
            content.addView(modelRecommendations,new FrameLayout.LayoutParams(-1,-1));
        }
        if(pageArt!=null)pageArt.refreshControls();
    }

    @Override public boolean onKeyShortcut(int key,android.view.KeyEvent event){
        if(shuffle!=null&&shuffle.shortcut(key,event))return true;
        if(event.hasModifiers(android.view.KeyEvent.META_CTRL_ON)&&!recoveringStartup
                &&!(getCurrentFocus() instanceof EditText)){
            if(key==android.view.KeyEvent.KEYCODE_K&&!isPhotoSelectionMode()){
                navigate(NavigationMenu.SEARCH);return true;
            }
            if(shuffle==null&&key==android.view.KeyEvent.KEYCODE_F&&findViewById(R.id.btnSearch).isShown()&&findViewById(R.id.btnSearch).isEnabled())
                return findViewById(R.id.btnSearch).performClick();
            if(key==android.view.KeyEvent.KEYCODE_A&&isPhotoSelectionMode()&&photosPager!=null){
                photosPager.toggleAll();return true;
            }
        }
        return super.onKeyShortcut(key,event);
    }

    private boolean hideHomeShortcuts(){
        return getSharedPreferences("display",0).getBoolean("hideHomeShortcuts",false);
    }

    private boolean isPhotoSelectionMode(){
        return shuffle!=null?shuffle.selecting():tab==0&&photosAdapter!=null&&photosAdapter.isSelectionMode();
    }

    private float bottomNavHideDistance(){
        if(bottomNavContainer!=null&&bottomNavContainer.getHeight()>0)return bottomNavContainer.getHeight();
        return Ui.dp(this,60);
    }

    private void refreshPhotoPresentation(){
        if(photosGrid==null)return;
        photosGrid.refreshPresentation();
        applyBottomChromePadding();
    }

    // Observe the host before fitsSystemWindows consumes the IME insets on the page root.
    // Leave the existing system-bar handling, grid padding and scroll animation alone.
    private void observeFilenameKeyboard(){
        if(shortcuts.rail)return;
        View host=findViewById(android.R.id.content);
        host.setOnApplyWindowInsetsListener((v,insets)->{
            if(Build.VERSION.SDK_INT>=30){
                int ime=android.view.WindowInsets.Type.ime();
                keyboardRaised=insets.isVisible(ime)&&insets.getInsets(ime).bottom>
                        insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
            }else keyboardRaised=insets.getSystemWindowInsetBottom()>insets.getStableInsetBottom();
            updateFilenameNavigation();
            return v.onApplyWindowInsets(insets);
        });
        content.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(keyboardRaised&&b-t!=ob-ot)updateFilenameNavigation();
        });
    }

    private void updateFilenameNavigation(){
        if(shortcuts.rail||isPhotoSelectionMode())return;
        // Reserve space for a date header and a useful part of the first row in short windows.
        boolean makeRoom=keyboardRaised&&tab==0&&!lastHideHomeShortcuts&&browseUi!=null
                &&browseUi.expanded()&&search.hasFocus()
                &&content.getHeight()<bottomNavHideDistance()+Ui.dp(this,120);
        // INVISIBLE removes touch and accessibility targets but keeps the bar measured.
        bottomNavContainer.setVisibility(makeRoom?View.INVISIBLE:View.VISIBLE);
    }

    private void applyBottomChromePadding(){
        if(content==null)return;
        boolean navEnabled=!hideHomeShortcuts();
        shortcuts.present(navEnabled);
        updateFilenameNavigation();
        if(shortcuts.rail)navEnabled=false;
        int nonPhotoBottom=navEnabled&&tab!=0&&tab!=SHUFFLE?Ui.dp(this,59):0;
        content.setPadding(0,0,0,nonPhotoBottom);
        if(photosGrid!=null){
            int edge=photosGrid.effectiveGapPx();
            int bottomPad=gridInset();
            photosGrid.setPadding(edge,edge,edge,bottomPad);
            photosGrid.recyclerAdapter().setCellSide(photosGrid.mediaSide());
        }
    }

    private void cancelBottomNavAnimation(){
        bottomNavContainer.animate().cancel();
        bottomNavAnimationTarget=Float.NaN;
    }

    void setBottomNavAutoHidden(boolean hidden,boolean animate){
        if(shortcuts!=null&&shortcuts.rail)return;
        bottomNavAutoHidden=hidden;
        if(bottomNavContainer==null)return;
        float targetY=hidden?bottomNavHideDistance():0f;
        float targetAlpha=hidden?0f:1f;
        boolean canAnimate=animate&&bottomNavContainer.isAttachedToWindow()
                &&android.animation.ValueAnimator.areAnimatorsEnabled();
        // A fling repeats the same request every frame. Preserve its original end time.
        if(canAnimate&&bottomNavAnimationTarget==targetY)return;
        if(!Float.isNaN(bottomNavAnimationTarget))cancelBottomNavAnimation();
        if(bottomNavContainer.getTranslationY()==targetY&&bottomNavContainer.getAlpha()==targetAlpha)return;
        if(!canAnimate){
            bottomNavContainer.setTranslationY(targetY);
            bottomNavContainer.setAlpha(targetAlpha);
            return;
        }
        bottomNavAnimationTarget=targetY;
        bottomNavContainer.animate()
                .translationY(targetY)
                .alpha(targetAlpha)
                .setDuration(140)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                .withEndAction(()->bottomNavAnimationTarget=Float.NaN)
                .start();
    }

    boolean isBottomNavAutoHidden(){
        return bottomNavAutoHidden;
    }

    @Override public Object onRetainNonConfigurationInstance(){return shuffle==null?shuffleState:shuffle.retained();}

    @Override protected void onStop(){
        if(drawerBookmarks!=null)drawerBookmarks.suspend();
        if(!isChangingConfigurations()&&shuffleState!=null)ShuffleHistory.background();
        super.onStop();
    }

    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=TRIM_MEMORY_RUNNING_LOW&&shuffle==null)shuffleState=null;
    }

    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(drawerBookmarks!=null)drawerBookmarks.reload();
        if(shuffle!=null)shuffle.checkPrivacy();
        else if(shuffleState!=null&&!shuffleState.session.current(this))shuffleState=null;
    }

    private void showShuffle(){
        if(shuffleState==null||!shuffleState.session.current(this))
            shuffleState=ShuffleGridController.State.home(this);
        var body=new FrameLayout(this);
        body.setClipToPadding(false);
        Ui.themeContent(body,GalleryTone.of(this).page);
        getLayoutInflater().inflate(R.layout.gallery_grid,body,true);
        content.addView(body,new FrameLayout.LayoutParams(-1,-1));
        findViewById(R.id.btnView).setVisibility(View.GONE);
        shuffle=new ShuffleGridController(this,shuffleState,body);
        followNavigation(shuffle.pager.grid);
        if(foreground)shuffle.resume();
    }
    void restartShuffle(ShuffleGridController owner){
        if(shuffle!=owner||!foreground||isFinishing()||isDestroyed()||
                com.animeshelf.app.security.AppLockManager.needsUnlock(this))return;
        releaseShuffle(true);
        shuffleState=null;
        showSection(SHUFFLE);
    }
    void leaveShuffle(ShuffleGridController owner){
        if(shuffle==owner)showSection(beforeShuffle);
    }
    void shuffleSelectionChanged(boolean selecting){
        if(!hideHomeShortcuts())setBottomNavAutoHidden(selecting,selecting);
    }
    int gridInset(){
        if(hideHomeShortcuts()||shortcuts.rail)return Ui.dp(this,2);
        return Math.round(bottomNavHideDistance())+Ui.dp(this,8);
    }
    private void releaseShuffle(boolean switching){
        if(shuffle==null)return;
        shuffle.detach();
        if(switching)shuffle.selection.picked.clear();
        shuffle=null;
    }

    private void followNavigation(MediaRecyclerView grid){
        int generation=sectionGeneration;
        // The preference is refreshed on resume. Keep the frame callback off SharedPreferences.
        int slop=Ui.dp(this,4);
        grid.addOnScrollListener(new androidx.recyclerview.widget.RecyclerView.OnScrollListener(){
            @Override public void onScrollStateChanged(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView rv,int newState){
                if(generation!=sectionGeneration||shortcuts.rail||lastHideHomeShortcuts||isPhotoSelectionMode()||bottomNavContainer==null)return;
                if(newState==androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING){
                    bottomNavDragging=true;
                    bottomNavRunDy=0;
                    bottomNavLastDy=0;
                    cancelBottomNavAnimation();
                }else if(newState==androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE){
                    bottomNavDragging=false;
                    if(!rv.canScrollVertically(-1)&&(shuffle==null||shuffle.pager.firstVisibleIndex()==0)){
                        setBottomNavAutoHidden(false,true);
                    }else if(bottomNavLastDy>0){
                        setBottomNavAutoHidden(true,true);
                    }else if(bottomNavLastDy<0){
                        setBottomNavAutoHidden(false,true);
                    }else{
                        setBottomNavAutoHidden(bottomNavContainer.getTranslationY()>bottomNavHideDistance()*0.45f,true);
                    }
                    bottomNavRunDy=0;
                    bottomNavLastDy=0;
                }
            }
            @Override public void onScrolled(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView rv,int dx,int dy){
                if(dy==0||generation!=sectionGeneration||shortcuts.rail||lastHideHomeShortcuts
                        ||bottomNavContainer==null||isPhotoSelectionMode())return;
                if(shuffle!=null&&!bottomNavDragging&&rv.getScrollState()==androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE)return;
                if((dy>0&&bottomNavRunDy<0)||(dy<0&&bottomNavRunDy>0))bottomNavRunDy=0;
                bottomNavRunDy+=dy;
                bottomNavLastDy=dy;
                if(bottomNavDragging){
                    float dist=bottomNavHideDistance();
                    float next=Math.max(0f,Math.min(dist,bottomNavContainer.getTranslationY()+dy));
                    bottomNavContainer.setTranslationY(next);
                    bottomNavContainer.setAlpha(1f-(next/dist)*0.25f);
                    bottomNavAutoHidden=next>=dist*0.5f;
                }else{
                    if(!bottomNavAutoHidden&&bottomNavRunDy>=slop)setBottomNavAutoHidden(true,true);
                    else if(bottomNavAutoHidden&&bottomNavRunDy<=-slop)setBottomNavAutoHidden(false,true);
                }
            }
        });
    }

    // ============================================================
    // Photos
    // ============================================================

    private void showPhotos() {
        MediaBrowseUi.saveAction(this,"pending".equals(filter));
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        Ui.themeContent(root,GalleryTone.of(this).page);

        browseUi=new MediaBrowseUi(this,title,findViewById(R.id.btnSearch),query,mediaFilterExpanded||!query.isEmpty(),value->{query=value;filterPhotos();});
        search=browseUi.input;
        search.setOnFocusChangeListener((v,focused)->updateFilenameNavigation());

        PullScanLayout frame = new PullScanLayout(this);

        photosGrid = new MediaRecyclerView(this);
        photosGrid.setMasonrySupported(!managementFilter(filter) && !"hidden".equals(filter));
        photosGrid.setAdaptiveThumbnails(true);
        photosGrid.recyclerAdapter().setShowInlineStackOutline(DisplayOptions.showInlineStackOutline(this));
        photosGrid.setClipToPadding(false);
        applyBottomChromePadding();
        photosAdapter = new MediaAdapter(this);
        photosGrid.setMediaAdapter(photosAdapter);
        photosGrid.setOnMediaClickListener(position -> {
            Models.MediaItem item = photosAdapter.getItem(position);
            if (photosAdapter.isSelectionMode()) {
                photosAdapter.toggleFromTap(item.id);photosDrag.tapped(position);
                updateSelectionBar();
            } else {
                openViewer(position);
            }
        });
        photosGrid.setOnGroupLongClickListener((groupKey,headerView)->{
            if(photosPager==null||!photosPager.ready())return;
            Haptics.perform(headerView,android.view.HapticFeedbackConstants.LONG_PRESS);
            photosPager.selectGroup(groupKey,this::updateSelectionBar);
        });
        followNavigation(photosGrid);
        photosDrag=new SelectionDrag(photosGrid,photosAdapter,this::updateSelectionBar);
        photosDrag.bindContextMenu(this::loadPhotos);
        frame.bind(this,photosGrid,photosAdapter::isSelectionMode);
        frame.addView(photosGrid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(frame,new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        selectionCount=Ui.muted(this,"");
        selectionBar=SelectionUi.bar(this,()->photosAdapter.getSelectedList(),()->photosPager.query,this::loadPhotos);
        selectionBar.setId(R.id.selectionBar);
        selectionBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams barLp=new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        int barMargin=Ui.dp(this,12);
        barLp.setMargins(barMargin,0,barMargin,barMargin);
        root.addView(selectionBar,barLp);
        photoSelectionTop=SelectionUi.top(this,()->photosAdapter.getSelectedList(),()->photosPager.query,"trash".equals(filter));((ViewGroup)title.getParent()).addView(photoSelectionTop);
        title.setOnClickListener(v->{if(photosAdapter.isSelectionMode()&&photosPager!=null)photosPager.toggleAll();});


        content.addView(root);
        loadPhotos();
    }

    @Override void requestPullScan(){
        if(tab==0&&"offline".equals(filter))OfflineMedia.start(this,false,null,true);
        else super.requestPullScan();
    }

    private void addChip(LinearLayout parent, String key, String label) {
        TextView chip = Ui.chip(this, label, key.equals(filter));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        lp.rightMargin = Ui.dp(this, 6);
        parent.addView(chip, lp);
        filterChips.put(key, chip);
        chip.setOnClickListener(v -> {
            filter = key;
            for (Map.Entry<String, TextView> e : filterChips.entrySet()) {
                boolean selected = e.getKey().equals(filter);
                e.getValue().setBackgroundResource(selected
                        ? R.drawable.bg_chip_selected : R.drawable.bg_chip);
                e.getValue().setTextColor(getColor(selected ? R.color.ink : R.color.text));
            }
            loadPhotos();
        });
    }

    private void addSelectionButton(String text, Runnable action) {
        Button b = Ui.button(this, text);
        b.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 48));
        lp.leftMargin = Ui.dp(this, 4);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> action.run());
        selectionActions.addView(b);
    }

    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);
        if(shuffle!=null)shuffle.result(request,result);
        if(request==SEARCH_REQUEST){searchRevision=result==RESULT_OK&&data!=null?data.getStringExtra("revision"):null;return;}
        if(request==Bookmarks.OPEN_REQUEST){navigation();return;}if(result!=RESULT_OK)return;if(request==93&&tab==0){photosAdapter.setSelectionMode(false);loadPhotos();}else if(request==BatchRenameActivity.REQUEST&&tab==0)completeFileSelection();else if(request==CategoryOrderEditor.REQUEST){if(tagBrowser!=null)tagBrowser.reload();if(folderBrowser!=null)folderBrowser.reload();}}
    private void loadPhotos() {
        filterPhotos();
    }

    private void filterPhotos() {
        if(photosGrid==null)return;
        photosGrid.setMasonrySupported(!managementFilter(filter) && !"hidden".equals(filter));
        if(photosPager==null){
            photosPager=new PagedGrid(this,photosGrid,photosAdapter,count->{
                photoTotal=count;
                photosGrid.setVisibility(count==0?View.GONE:View.VISIBLE);updateSelectionBar();
            });
            photosPager.onGalleryResume();
        }
        LibraryQuery q=photosQuery();
        DisplayOptions.applyMedia(this,q);
        if(savedPhotoAnchor!=null){
            photosPager.load(q,savedPhotoAnchor);
            savedPhotoAnchor=null;
        }else photosPager.filter(q);

    }

    private LibraryQuery photosQuery(){LibraryQuery q=new LibraryQuery();q.filter=filter;q.filename=query;return q;}

    private void updateSelectionBar() {
        if (photosAdapter == null || selectionBar == null) return;
        boolean mode = photosAdapter.isSelectionMode();
        boolean modeChanged = mode != lastPhotoSelectionMode;
        lastPhotoSelectionMode = mode;
        if(browseUi!=null)browseUi.selecting(mode);
        if(mode){
            if(!hideHomeShortcuts()&&(modeChanged||!bottomNavAutoHidden))setBottomNavAutoHidden(true,true);
            SlideChrome.vertical(selectionBar,!"trash".equals(filter),1);
        }else{
            SlideChrome.vertical(selectionBar,false,1);
            if(modeChanged&&!hideHomeShortcuts())setBottomNavAutoHidden(true,false);
            if(modeChanged)updateFilenameNavigation();
        }
        boolean active=mode&&!photosAdapter.getSelected().isEmpty();
        if(photoSelectionTop!=null){
            SelectionUi.updateScope(photoSelectionTop,photosAdapter.selected,selectionBar);
            photoSelectionTop.setVisibility(mode?View.VISIBLE:View.GONE);
            SelectionUi.buttonsEnabled(photoSelectionTop,active);
        }
        SelectionUi.enabled(selectionBar,active&&!"trash".equals(filter));
        for(int key:new int[]{R.id.btnSearch,R.id.btnSort,R.id.topBadge})findViewById(key).setVisibility(mode?View.GONE:View.VISIBLE);findViewById(R.id.btnView).setVisibility(View.GONE);MediaBrowseUi.saveAction(this,!mode&&"pending".equals(filter));
        String label=getString(switch(filter==null?"all":filter){
            case "favorites"->R.string.nav_dest_favorites;
            case "videos"->R.string.nav_dest_videos;
            case "untagged"->R.string.nav_dest_untagged;
            case "rated"->R.string.studio_rated;
            case "offline"->R.string.nav_dest_offline;
            case "pending"->R.string.nav_dest_pending;
            case "trash"->R.string.nav_dest_trash;
            default->R.string.nav_dest_all;
        });
        if(mode){
            MarqueeTitleUi.disable(title);
            SelectionUi.count(title,photosAdapter.selected,photosPager==null?photoTotal:photosPager.displayedTotal());
        }else{
            title.setText(label+" · "+photoTotal);
            title.setContentDescription(null);
            MarqueeTitleUi.enable(title);
        }
        TextView nav=findViewById(R.id.btnNavigation);Ui.setVectorIcon(nav,mode?R.drawable.ic_nav_close:R.drawable.ic_nav_menu);
        nav.setContentDescription(mode?"取消选择":"分类导航");nav.setTooltipText(nav.getContentDescription());
        if (mode && photosAdapter.getSelected().isEmpty()) {
            // keep bar visible so user can cancel
        }
    }

    private void openViewer(int position) {
        Intent it=new Intent(this,ViewerActivity.class);
        long itemId=photosAdapter.getItem(position).id, representative=photosPager.representativeId(itemId);
        it.putExtra("query",photosPager.query.json());it.putExtra("selection",photosPager.selectionToken);it.putExtra("selectedId",representative);it.putExtra("index",photosPager.absolutePosition(position));
        if(itemId!=representative)it.putExtra("stackVersion",itemId);
        long[] order=photosPager.expandedStackOrder(photosAdapter.getItem(position));
        if(order!=null)it.putExtra("stackOrder",order);
        View thumb=photosGrid!=null?photosGrid.findViewWithTag(photosAdapter.getItem(position).id):null;
        photosPager.rememberMasonryViewer(itemId,thumb);
        android.os.Bundle transition=Ui.viewerTransitionBundle(this,thumb);
        if(transition!=null)startActivity(it,transition);else startActivity(it);
    }

    // ============================================================
    // Albums
    // ============================================================

    private void showAlbums(){albumBrowser=new AlbumBrowser(this,albumSearch,this::openAlbum,()->newAlbumDialog(null),this::newSmartAlbumDialog);content.addView(albumBrowser);albumBrowser.attachHeader(title,albumSearchExpanded||!albumSearch.isEmpty());albumBrowser.selection.restore(savedAlbumSelection);savedAlbumSelection=null;}

    private void openAlbum(Models.Album a) {
        Intent it = new Intent(this, GalleryActivity.class);
        it.putExtra("mode", a.smart ? "smart" : "album");
        it.putExtra("id", a.id);
        it.putExtra("title", a.name);
        it.putExtra("rule", a.ruleJson);
        startActivity(it);
    }

    private void newAlbumDialog(Long parentId) {AlbumUi.ordinary(this,parentId,()->showSection(1));}
    private void newSmartAlbumDialog() {AlbumUi.smart(this,null);}

    // ============================================================
    // Tags
    // ============================================================

    private void showTags(){tagBrowser=new TagBrowser(this,db,tagGroup,tagSearch,tagSearchVisible,id->{tagGroup=id;StartupView.tagGroup(this,id);});tagBrowser.selectionChanged=()->{
        boolean selecting=tagBrowser.isSelecting();
        if(!selecting)title.setText(R.string.nav_dest_tags);
        TextView nav=findViewById(R.id.btnNavigation);
        Ui.setVectorIcon(nav,selecting?R.drawable.ic_nav_close:R.drawable.ic_nav_menu);
        nav.setContentDescription(selecting?"取消标签选择":"分类导航");
    };tagBrowser.restoreSelection(savedTagSelecting,savedTagSelection);savedTagSelecting=false;savedTagSelection=null;content.addView(tagBrowser);tagBrowser.attachHeader(title);}

    private int selectedNavigation(){
        if(tab==SHUFFLE)return -1;
        if(tab==1)return NavigationMenu.ALBUMS;if(tab==2)return NavigationMenu.TAGS;if(tab==3)return NavigationMenu.FOLDERS;if(tab==4)return NavigationMenu.NESTED;if(tab==5)return NavigationMenu.RATINGS;
        if(tab==6)return NavigationMenu.MODEL_RECOMMENDATIONS;
        switch(filter){case "favorites":return NavigationMenu.FAVORITES;case "videos":return NavigationMenu.VIDEOS;case "untagged":return NavigationMenu.UNTAGGED;case "offline":return NavigationMenu.OFFLINE;case "pending":return NavigationMenu.PENDING;case "trash":return NavigationMenu.TRASH;default:return NavigationMenu.ALL;}
    }
    private void navigation(){navigation(false);}
    private void navigation(boolean fromBack){
        backMenuOpenedAt=fromBack?android.os.SystemClock.elapsedRealtime():-1;
        if(fromBack)Ui.toast(this,"再按一次返回退出");
        NavigationMenu.show(this,selectedNavigation(),index->{backMenuOpenedAt=-1;navigate(index);},()->{
            long opened=backMenuOpenedAt;backMenuOpenedAt=-1;
            if(opened>=0&&android.os.SystemClock.elapsedRealtime()-opened<=BACK_EXIT_INTERVAL_MS)finish();
        });
    }
    void navigate(int index){
        if(index==NavigationMenu.INSIGHTS){startActivity(new Intent(this,LibraryInsightsActivity.class));return;}
        if(index==NavigationMenu.SEARCH){startActivityForResult(new Intent(this,GlobalSearchActivity.class),SEARCH_REQUEST);return;}
        query="";mediaFilterExpanded=false;if(browseUi!=null&&browseUi.expanded())browseUi.toggle();
        if(index==NavigationMenu.METADATA_TASKS){startActivity(new Intent(this,MetadataStatusActivity.class));return;}
        if(index==NavigationMenu.FILE_TASKS){startActivity(new Intent(this,FileJobsActivity.class));return;}
        if(index==NavigationMenu.IMAGE_SEARCH){startActivity(new Intent(this,com.animeshelf.app.imagesearch.ImageSearchActivity.class));return;}
        if(index==NavigationMenu.IMAGE_STACKS){
            startActivity(new Intent(this,com.animeshelf.app.imagesearch.SimilarImagesActivity.class));
            return;
        }
        if(index==NavigationMenu.MODEL_TASKS){startActivity(new Intent(this,com.animeshelf.app.ModelTasksActivity.class));return;}
        if(index==NavigationMenu.MODEL_RECOMMENDATIONS){showSection(6);return;}
        if(index==NavigationMenu.HIDDEN||index==NavigationMenu.PROTECTION){
            // Detach before Android snapshots the outgoing page for a private destination.
            if(drawerArt!=null)drawerArt.clear();
            if(pageArt!=null)pageArt.clear();
        }
        if(index==NavigationMenu.HIDDEN){
            LibraryQuery hidden=new LibraryQuery();hidden.filter="hidden";
            startActivity(new Intent(this,GalleryActivity.class).putExtra("query",hidden.json())
                    .putExtra("title",getString(R.string.nav_dest_hidden)));
            return;
        }
        if(index==NavigationMenu.PROTECTION){startActivity(new Intent(this,VaultActivity.class));return;}
        if(index==NavigationMenu.ALBUMS)showSection(1);else if(index==NavigationMenu.FOLDERS)showSection(3);else if(index==NavigationMenu.NESTED)showSection(4);else if(index==NavigationMenu.TAGS)showSection(2);else if(index==NavigationMenu.RATINGS)showSection(5);
        else if(index==NavigationMenu.SETTINGS)startActivity(new Intent(this,ToolsActivity.class));else if(index==NavigationMenu.IMPORT)importMedia();
        else{switch(index){case NavigationMenu.FAVORITES:filter="favorites";break;case NavigationMenu.VIDEOS:filter="videos";break;case NavigationMenu.UNTAGGED:filter="untagged";break;case NavigationMenu.OFFLINE:filter="offline";break;case NavigationMenu.PENDING:filter="pending";break;case NavigationMenu.TRASH:filter="trash";break;default:filter="all";}showSection(0);}
    }
    private void showRatings(){ratingBrowser=new RatingBrowser(this);PullScanLayout refresh=new PullScanLayout(this);refresh.addView(ratingBrowser,new FrameLayout.LayoutParams(-1,-1));refresh.bind(this,ratingBrowser,ratingBrowser.selection::active);content.addView(refresh);}

    private void showAbout() {
        new GalleryDialogBuilder(this)
                .setTitle("关于次元相册")
                .setMessage("这是一个本地优先的动漫图库管理器：\n\n" +
                        "· 照片/视频、树形相册、标签组、评分/收藏、智能相册\n" +
                        "· 扫描读取同名 XMP、标签与评分整理\n" +
                        "· 所有数据在本机 SQLite，不上传、不登录、无广告\n" +
                        "· 标签/评分/收藏写入同名 .xmp 侧车，不改原图，兼容 F-Stop\n" +
                        "· 侧车默认 foo.xmp（F-Stop sidecarFilenameFormat=1），也兼容 foo.jpg.xmp\n" +
                        "· 扫描图片时读取同名 XMP 元数据\n\n" +
                        "标签示例：横图/竖图/长图、高饱和/低饱和、黑白、线稿、白底、粉色调、像素风、截图、壁纸、漫画、插画……")
                .setPositiveButton("知道了", null)
                .show();
    }

    // ============================================================
    // Import / suggestions
    // ============================================================

    private void importMedia() {
        if (hasMediaPermission()||!new StorageAccess(this).roots().isEmpty()) {
            startScan();
        } else {
            requestPermissions(neededPermissions(), REQ_MEDIA);
        }
    }

    private boolean hasMediaPermission() {
        return MediaScanner.canRead(this,false)||MediaScanner.canRead(this,true);
    }

    private static String[] neededPermissions() {
        if(Build.VERSION.SDK_INT>=34)return new String[]{Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MEDIA) {
            if (hasMediaPermission()) startScan();
            else Ui.toast(this, "没有读取权限，无法导入");
        }
    }

    private void startScan() {
        if(!ScanService.begin(this))Ui.toast(this,"暂时无法开始扫描，请重试");
    }

    // ============================================================
    // Batch actions
    // ============================================================

    private void addToAlbum(List<Long> ids) {AsyncBatch.album(this,ids,this::loadPhotos);}

    private void tagMedia(List<Long> ids) {AsyncBatch.tag(this,ids,this::loadPhotos);}

    private void newTagAndApply(List<Long> ids) {AsyncBatch.tag(this,ids,this::loadPhotos);}

    private void favoriteMedia(List<Long> ids) {SelectionUi.favorite(this,ids,this::loadPhotos);}

    private void export(List<Long> ids) {MetadataQueue.changed(this);}

    private void exportAll() {
        TaskUi.run(this,"导出全部元数据",p->{
            SQLiteExport.enqueue(db);MetadataQueue.changed(this);
            return "已加入保存队列；请保持目录授权。可在工具中查看失败与冲突，图片不受影响。";
        },null);
    }

    private void deleteMedia(List<Long> ids) {TrashUi.confirm(this,ids);}

    @Override protected void onSaveInstanceState(Bundle out){
        if(tab==0&&photosPager!=null){
            photosPager.saveFilenameAnchor(out);
            PagedGrid.Position position=photosPager.position();
            if(position!=null&&position.ids().length>0){
                out.putLongArray("homeAnchor",position.ids());
                out.putInt("homeIndex",position.index());
                out.putInt("homeOffset",position.offset());
                out.putLong("homeStack",position.stack());
                out.putInt("homeHeight",position.height());
            }
        }
        if(recoveringStartup){if(deferredStartupState!=null)out.putAll(deferredStartupState);super.onSaveInstanceState(out);return;}if(folderBrowser!=null&&folderBrowser.selection!=null)out.putStringArray("folderSelection",folderBrowser.selection.selected.toArray(new String[0]));if(albumBrowser!=null)out.putLongArray("albumSelection",albumBrowser.selection.ids());out.putBoolean("albumSearchExpanded",albumBrowser==null?albumSearchExpanded:albumBrowser.header.expanded());out.putBoolean("folderSearchExpanded",folderBrowser!=null&&folderBrowser.header!=null?folderBrowser.header.expanded():folderSearchExpanded);out.putBoolean("mediaFilterExpanded",browseUi==null?mediaFilterExpanded:browseUi.expanded());out.putInt("tab",tab);out.putLong("tagGroup",tagGroup);out.putString("filter",filter);out.putString("query",query);out.putString("albumSearch",albumBrowser==null?albumSearch:albumBrowser.text);out.putString("folderSearch",folderBrowser==null?folderSearch:folderBrowser.text);out.putString("tagSearch",tagBrowser==null?tagSearch:tagBrowser.search.getText().toString());out.putBoolean("tagSearchVisible",tagBrowser==null?tagSearchVisible:tagBrowser.searchVisible());if(tagBrowser!=null){out.putBoolean("tagSelecting",tagBrowser.isSelecting());out.putLongArray("tagSelection",tagBrowser.selectedIds());}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){releaseShuffle(false);searchHandler.removeCallbacks(refreshSearch);if(showStartupIndicator!=null){searchHandler.removeCallbacks(showStartupIndicator);showStartupIndicator=null;}if(photosPager!=null)photosPager.close();super.onDestroy();}
}
