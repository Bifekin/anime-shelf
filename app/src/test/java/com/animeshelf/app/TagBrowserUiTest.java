package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagBrowserUiTest {
    Context c;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);}
    Object field(Object owner,String name)throws Exception{java.lang.reflect.Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    void drain(){
        for(int i=0;i<4;i++){
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
            ActivitySmokeTest.drain();
        }
    }
    @Test public void groupDropdownUnderlinesSelectionAndInlineFilterReplacesTitle()throws Exception{
        String full="这是一个非常长的标签组名称";long group=new TagGroups(db).create(full);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity a=host.get();TagBrowser browser=(TagBrowser)field(a,"tagBrowser");drain();
            assertSame(a.findViewById(R.id.title).getParent(),browser.groupButton.getParent());
            assertEquals("全部标签",browser.groupButton.getText().toString());
            assertNotNull(browser.groupButton.getCompoundDrawablesRelative()[2]);
            PopupWindow menu=browser.chooseGroup();
            LinearLayout rows=(LinearLayout)((ScrollView)menu.getContentView()).getChildAt(0);
            assertTrue(((TextView)rows.getChildAt(0)).isSelected());
            assertFalse(rows.getChildAt(0) instanceof CompoundButton);
            assertEquals(full,((TextView)rows.getChildAt(2)).getText());
            rows.getChildAt(2).performClick();drain();
            assertEquals(group,browser.group);
            assertEquals(full,browser.groupButton.getText().toString());
            assertFalse(browser.groupButton.hasPendingCallbacks());
            int sortWidth=a.findViewById(R.id.btnSort).getLayoutParams().width;
            a.findViewById(R.id.btnSearch).performClick();
            assertEquals(sortWidth,a.findViewById(R.id.btnSort).getLayoutParams().width);
            assertSame(browser.groupButton.getParent(),browser.search.getParent());
            assertEquals(View.GONE,browser.groupButton.getVisibility());
            assertEquals(View.VISIBLE,browser.search.getVisibility());
            browser.search.setText("没有匹配");drain();
            assertEquals(0,browser.adapter.getCount());assertFalse(a.isFinishing());assertEquals(group,browser.group);
            a.onBackPressed();assertFalse(browser.searchVisible());assertEquals("",browser.search.getText().toString());
            a.showSection(0);assertNull(browser.groupButton.getParent());assertEquals(View.VISIBLE,a.findViewById(R.id.title).getVisibility());
        }
    }
    @Test public void coldLaunchRemembersGroupWithDefaultStartupAndRecoversFromDeletedGroup()throws Exception{
        TagGroups groups=new TagGroups(db);
        long group=groups.create("作品");
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            host.get().navigate(NavigationMenu.TAGS);
            TagBrowser browser=(TagBrowser)field(host.get(),"tagBrowser");
            drain();
            PopupWindow popup=browser.chooseGroup();
            SettingsLayoutTest.text(popup.getContentView(),"作品").performClick();
            drain();
            assertEquals(group,browser.group);
        }
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            assertNull(field(host.get(),"tagBrowser"));
            host.get().navigate(NavigationMenu.TAGS);
            TagBrowser browser=(TagBrowser)field(host.get(),"tagBrowser");
            drain();
            assertEquals(group,browser.group);
            assertEquals("作品",browser.groupButton.getText().toString());
            groups.delete(group);
            browser.reload();
            drain();
            assertEquals(TagGroups.ALL,StartupView.lastTagGroup(c));
        }
    }

    private long sampleMedia(String name){
        Models.MediaItem media=new Models.MediaItem();
        media.name=name;
        media.uri="content://tag-browser/"+name;
        return db.upsertMedia(media);
    }
    @Test public void toolbarChangesDisplayedOrderEvenWhileCatalogReadsAreBusy()throws Exception{
        long a=db.createTag("Alpha"),b=db.createTag("Beta"),g=db.createTag("Gamma");
        long first=sampleMedia("first"),second=sampleMedia("second"),third=sampleMedia("third");
        db.addTagToMedia(first,a,"MANUAL",1);
        db.addTagToMedia(first,b,"MANUAL",1);
        db.addTagToMedia(second,b,"MANUAL",1);
        db.addTagToMedia(first,g,"MANUAL",1);
        db.addTagToMedia(second,g,"MANUAL",1);
        db.addTagToMedia(third,g,"MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE tags SET created_at=CASE name WHEN 'Alpha' THEN 2 WHEN 'Beta' THEN 3 ELSE 1 END");
        CategoryOrderEditor.put(db.getWritableDatabase(),CategoryOrderEditor.TAG_ORDER+TagGroups.ALL,
                new org.json.JSONArray(java.util.List.of(Long.toString(b),Long.toString(a),Long.toString(g))).toString());
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            ActivitySmokeTest.choose(host.get(),R.id.navigationTags);
            TagBrowser browser=(TagBrowser)field(host.get(),"tagBrowser");
            drain();
            assertOrder(browser,a,b,g);
            var release=new java.util.concurrent.CountDownLatch(1);
            TagBrowser.catalogWorker.execute(()->{
                try{release.await();}catch(InterruptedException stop){Thread.currentThread().interrupt();}
            });
            try{
                PopupWindow sort=browser.sort();
                ActivitySmokeTest.text(sort.getContentView(),"媒体文件数量").performClick();
                ActivitySmokeTest.text(sort.getContentView(),"降序").performClick();
                assertOrder(browser,g,b,a);
                sort=browser.sort();
                ActivitySmokeTest.text(sort.getContentView(),"创建时间").performClick();
                assertOrder(browser,b,a,g);
                ActivitySmokeTest.text(sort.getContentView(),"自定义排序").performClick();
                assertOrder(browser,g,a,b);
                sort.dismiss();
            }finally{release.countDown();}
            browser.reload();
            drain();
            assertOrder(browser,g,a,b);
        }
    }

    @Test public void mainMenuLoadsThousandsOfTagsAndKeepsRareTagCoversAndAliases()throws Exception{
        android.database.sqlite.SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<12000)"
                    +" INSERT INTO media(id,uri,name,date_modified) SELECT i,'content://large-tags/'||i,'image-'||i, i FROM seq");
            sql.execSQL("WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<3000)"
                    +" INSERT INTO tags(id,name,created_at) SELECT i,printf('tag-%05d',i),i FROM seq");
            sql.execSQL("INSERT INTO media_tags(tag_id,media_id) SELECT id,3001-id FROM tags");
            sql.execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('Rare Album %',1842)");
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
        try(var host=Robolectric.buildActivity(MainActivity.class).setup()){
            ActivitySmokeTest.choose(host.get(),R.id.navigationTags);
            drain();
            TagBrowser browser=(TagBrowser)field(host.get(),"tagBrowser");
            assertEquals(3001,browser.adapter.getCount());
            Models.Tag rare=browser.catalog.stream().filter(tag->tag.id==1842).findFirst().orElseThrow();
            assertEquals("content://large-tags/1159",rare.coverUri);
            TagAdapter.Holder firstHolder=browser.adapter.onCreateViewHolder(browser.grid,CategoryView.GRID);
            browser.adapter.onBindViewHolder(firstHolder,0);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            TaskUi.drainAlbumReads();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals("content://large-tags/3000",browser.adapter.getItem(0).coverUri);

            var release=new java.util.concurrent.CountDownLatch(1);
            TagBrowser.filterWorker.execute(()->{
                try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}
            });
            try{
                browser.search.setText("tag-02999");
                browser.search.setText("rare album %");
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
                assertTrue(browser.filtering());
                // Non-blocking click on already-committed item succeeds without swallowing tap
                firstHolder.container.performClick();
                assertNotNull(Shadows.shadowOf(host.get()).getNextStartedActivity());
            }finally{release.countDown();}
            await(TagBrowser.filterWorker);
            assertOrder(browser,1842);
            browser.adapter.onBindViewHolder(firstHolder,0);
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            TaskUi.drainAlbumReads();
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertEquals("content://large-tags/1159",rare.coverUri);
        }
    }

    private void await(java.util.concurrent.ExecutorService worker)throws Exception{
        worker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }

    private void assertOrder(TagBrowser browser,long... expected){
        assertArrayEquals(expected,browser.adapter.items.stream().mapToLong(tag->tag.id).toArray());
    }
    @Test public void ratingSortSharesTheCompactPanelAndDirectionControls(){
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,
                new Intent(c,MainActivity.class).putExtra("section",5)).setup()){
            MainActivity a=host.get();
            RatingBrowser rating=(RatingBrowser)field(a,"ratingBrowser");
            PopupWindow popup=rating.sort();
            View body=popup.getContentView();
            View ratingField=ActivitySmokeTest.text(body,"星级");
            View count=ActivitySmokeTest.text(body,"媒体数量");
            TextView ascending=(TextView)ActivitySmokeTest.text(body,"升序");
            assertTrue(ratingField instanceof RadioButton);
            assertTrue(((RadioButton)ratingField).isChecked());
            assertNull(((RadioButton)ratingField).getButtonDrawable());
            assertTrue(ratingField.isSelected());
            assertTrue(ActivitySmokeTest.text(body,"降序").isSelected());
            assertEquals(14,((TextView)ratingField).getTextSize(),0.01);
            assertEquals(13,ascending.getTextSize(),0.01);
            assertNull(((RadioButton)ascending).getButtonDrawable());
            assertTrue(ascending.getBackground().getCurrent() instanceof android.graphics.drawable.RippleDrawable);
            count.performClick();
            assertTrue(count.isSelected());
            assertTrue(((RadioButton)count).isChecked());
            assertFalse(((RadioButton)ratingField).isChecked());
            ascending.performClick();
            assertTrue(a.getSharedPreferences("display",0).getBoolean("ratingAscending",false));
            assertFalse(popup.isShowing());
        }catch(Exception e){throw new AssertionError(e);}
    }
    @Test public void onlyBrowseableTagsHaveCardsButEmptyTagsRemainInManagement(){
        long empty=db.createTag("空标签"),shared=db.createTag("共享"),offline=db.createTag("离线");
        long availableMedia=sampleMedia("online.jpg"),missing=sampleMedia("missing.jpg");
        db.addTagToMedia(availableMedia,shared,"MANUAL",1);
        db.addTagToMedia(missing,shared,"MANUAL",1);
        db.addTagToMedia(missing,offline,"MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{missing});
        java.util.List<Models.Tag> cards=TagCatalog.load(db,TagGroups.ALL,"","count",false,true);
        assertEquals(1,cards.size());
        assertEquals(shared,cards.get(0).id);
        assertEquals(1,cards.get(0).count);
        assertEquals(3,new TagGroups(db).tags(TagGroups.ALL,"",0).size());
        assertNotNull(db.getTag(empty));
        assertNotNull(db.getTag(offline));
        db.getWritableDatabase().execSQL("UPDATE media SET offline=0 WHERE id=?",new Object[]{missing});
        assertEquals(2,TagCatalog.load(db,TagGroups.ALL,"","count",false,true).size());
    }
    @Test public void filtering180TagsUpdatesOnInputAndPreservesSelection()throws Exception{
        long media=sampleMedia("tagged.jpg");
        sampleMedia("untagged.jpg");
        for(int i=0;i<180;i++)db.addTagToMedia(media,db.createTag("tag_"+i),"MANUAL",1);
        long target=db.createTag("目标");
        db.addTagToMedia(media,target,"MANUAL",1);
        db.getWritableDatabase().execSQL("INSERT INTO tag_aliases(tag_id,alias) VALUES(?,?)",
                new Object[]{target,"Special 100%"});
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,
                new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            TagBrowser browser=(TagBrowser)field(host.get(),"tagBrowser");
            drain();
            int total=browser.adapter.getCount();
            assertEquals(182,total);
            browser.search.setText(" tag_179 ");
            drain();
            assertEquals(1,browser.adapter.getCount());
            long other=browser.adapter.getItemId(0);
            browser.toggle(other);
            browser.search.setText("SPECIAL 100%");
            drain();
            assertEquals(1,browser.adapter.getCount());
            assertEquals(target,browser.adapter.getItemId(0));
            assertTrue(browser.adapter.selected.contains(other));
            browser.search.setText("");
            assertEquals(total,browser.adapter.getCount());
        }
    }
    @Test public void rootMenuMovesBothCreationActionsIntoManagement()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity a=host.get();TagBrowser browser=(TagBrowser)field(a,"tagBrowser");PopupMenu menu=browser.more();String[] labels={"更改视图","设置自定义排序","隐藏无标签入口","标签管理","标签组管理"};assertEquals(labels.length,menu.getMenu().size());for(int i=0;i<labels.length;i++)assertEquals(labels[i],menu.getMenu().getItem(i).getTitle());menu.getMenu().performIdentifierAction(0,0);Intent launched=Shadows.shadowOf(a).getNextStartedActivity();assertEquals(TagManagementActivity.class.getName(),launched.getComponent().getClassName());assertFalse(launched.getBooleanExtra("groups",true));menu.dismiss();menu=browser.more();menu.getMenu().performIdentifierAction(11,0);assertEquals("tag",Shadows.shadowOf(a).getNextStartedActivity().getStringExtra("category"));menu.dismiss();
        }
    }
    @Test public void managementRowsDimUnusedNamesButKeepTheirEditButtonsEnabled()throws Exception{
        long used=db.createTag("使用中");db.createTag("空标签");Models.MediaItem m=new Models.MediaItem();m.name="image.jpg";m.uri="content://manage/1";db.addTagToMedia(db.upsertMedia(m),used,"MANUAL",1);
        try(ActivityController<TagManagementActivity> host=Robolectric.buildActivity(TagManagementActivity.class).setup()){
            TagManagementActivity a=host.get();drain();assertEquals(2,a.adapter.getCount());View recycled=null;for(int i=0;i<2;i++){recycled=a.adapter.getView(i,recycled,a.list);TagManagementActivity.Holder row=(TagManagementActivity.Holder)recycled.getTag();assertEquals(a.rows.get(i).name,row.name.getText().toString());assertEquals(a.rows.get(i).count>0?1f:.55f,row.name.getAlpha(),.001f);assertTrue(row.edit.isEnabled());assertTrue(row.delete.isEnabled());}
        }
    }
    <T extends View>T findType(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=findType(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    void clickGroupChip(AlertDialog dialog,long id){ListView list=findType(dialog.getWindow().getDecorView(),ListView.class);assertNotNull(list);TagChipAdapter adapter=(TagChipAdapter)list.getAdapter();for(int row=0;row<adapter.getCount();row++)for(int col=0;col<adapter.getItem(row).chips.size();col++)if(adapter.getItem(row).chips.get(col).id==id){View view=adapter.getView(row,null,list);((TagChipAdapter.Holder)view.getTag()).chips.get(col).performClick();return;}fail("Missing member chip");}
    AlertDialog groupDialog(){drain();AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();assertTrue(dialog.isShowing());assertEquals("编辑此组",Shadows.shadowOf(dialog).getTitle());assertNotNull(findType(dialog.getWindow().getDecorView(),SeekBar.class));return dialog;}
    @Test public void groupPencilDirectlyEditsDefinitionAndOnlyCrossDeletesGroup()throws Exception{
        TagGroups groups=new TagGroups(db);long shared=db.createTag("共享"),kept=db.createTag("保留"),added=db.createTag("新增"),group=groups.saveDefinition(0,"作品",java.util.Arrays.asList(shared,kept),2,3),other=groups.create("其他");groups.add(other,shared);Models.MediaItem image=new Models.MediaItem();image.name="image.jpg";image.uri="content://manage-group/1";long media=db.upsertMedia(image);db.addTagToMedia(media,shared,"MANUAL",1);db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED' WHERE media_id=?",new Object[]{media});
        try(ActivityController<TagManagementActivity> host=Robolectric.buildActivity(TagManagementActivity.class,new Intent(c,TagManagementActivity.class).putExtra("groups",true)).setup()){
            TagManagementActivity a=host.get();drain();int index=0;while(a.rows.get(index).id!=group)index++;View row=a.adapter.getView(index,null,a.list);TagManagementActivity.Holder holder=(TagManagementActivity.Holder)row.getTag();assertEquals("编辑标签组：作品",holder.edit.getContentDescription());holder.edit.performClick();AlertDialog dialog=groupDialog();assertNull(org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu());EditText name=findType(dialog.getWindow().getDecorView(),EditText.class);assertEquals("作品",name.getText().toString());name.setText("取消的名称");clickGroupChip(dialog,shared);clickGroupChip(dialog,added);dialog.getButton(-2).performClick();assertEquals("作品",groups.get(group).name);assertEquals(2,groups.get(group).count);assertFalse(groups.forTag(added).contains(group));
            holder.edit.performClick();dialog=groupDialog();findType(dialog.getWindow().getDecorView(),EditText.class).setText("新作品");clickGroupChip(dialog,shared);clickGroupChip(dialog,added);dialog.getButton(-1).performClick();drain();assertFalse(dialog.isShowing());assertEquals("新作品",groups.get(group).name);assertEquals(2,groups.get(group).count);assertEquals(2,groups.get(group).recentCount);assertEquals(3,groups.get(group).frequentCount);assertEquals(java.util.Collections.singleton(other),groups.forTag(shared));assertEquals(java.util.Collections.singleton(group),groups.forTag(kept));assertEquals(java.util.Collections.singleton(group),groups.forTag(added));assertEquals(shared,db.getTagsForMedia(media).get(0).id);assertEquals("SAVED",db.getReadableDatabase().compileStatement("SELECT status FROM sidecar_jobs WHERE media_id="+media).simpleQueryForString());
            index=0;while(a.rows.get(index).id!=group)index++;
            row=a.adapter.getView(index,row,a.list);
            holder=(TagManagementActivity.Holder)row.getTag();
            assertEquals("新作品",holder.name.getText().toString());
            row.performClick();
            groupDialog().getButton(-2).performClick();
            // Each delete first checks smart-album references on the read worker.
            holder.delete.performClick();
            drain();
            dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            assertNotNull(ActivitySmokeTest.text(dialog.getWindow().getDecorView(),"删除标签组"));
            dialog.getButton(-2).performClick();
            assertNotNull(groups.get(group));
            holder.delete.performClick();
            drain();
            dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            assertEquals("删除标签组",Shadows.shadowOf(dialog).getTitle());
            dialog.getButton(-1).performClick();
            drain();
            assertNull(groups.get(group));
            assertNotNull(groups.get(other));
            assertNotNull(db.getTag(kept));
            assertEquals(shared,db.getTagsForMedia(media).get(0).id);
        }
    }
    @Test public void selectingTagsOffersPinBookmarkRenameAndRestoreInOrder()throws Exception{
        long a=db.createTag("甲"),b=db.createTag("乙");
        long media=sampleMedia("selection.jpg");
        db.addTagToMedia(media,a,"MANUAL",1);
        db.addTagToMedia(media,b,"MANUAL",1);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity main=host.get();TagBrowser browser=(TagBrowser)field(main,"tagBrowser");drain();browser.adapter.selecting=true;browser.toggle(a);
            for(int id:new int[]{R.id.btnSearch,R.id.btnSort,R.id.btnView,R.id.topBadge})assertEquals(View.GONE,main.findViewById(id).getVisibility());assertEquals(View.VISIBLE,main.findViewById(R.id.btnTagSelectionMenu).getVisibility());assertEquals(View.GONE,browser.groupButton.getVisibility());
            main.findViewById(R.id.btnTagSelectionMenu).performClick();
            PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            String[] names={"置顶","添加到书签","恢复默认缩略图","加入标签组","重命名","管理别名","修改颜色","删除标签"};
            assertEquals(8,menu.getMenu().size());
            for(int i=0;i<names.length;i++)assertEquals(names[i],menu.getMenu().getItem(i).getTitle());
            assertTrue(menu.getMenu().getItem(4).isEnabled());
            assertTrue(menu.getMenu().getItem(5).isEnabled());
            menu.getMenu().performIdentifierAction(3,0);drain();
            assertEquals(1,Bookmarks.rows(db.getReadableDatabase()).size());
            menu.dismiss();
            browser.selectVisible();
            menu=browser.selectedMenu();
            assertTrue(menu.getMenu().getItem(4).isEnabled());
            assertFalse(menu.getMenu().getItem(5).isEnabled());
            menu.getMenu().performIdentifierAction(1,0);drain();
            assertTrue(CategoryOrderEditor.tagPins(db).containsAll(java.util.Arrays.asList(a,b)));
            main.onBackPressed();
            for(int id:new int[]{R.id.btnSearch,R.id.btnSort,R.id.topBadge})assertEquals(View.VISIBLE,main.findViewById(id).getVisibility());assertEquals(View.GONE,main.findViewById(R.id.btnTagSelectionMenu).getVisibility());
        }
    }
    @Test public void narrowHeaderUsesTitleSpaceForSearch()throws Exception{
        RuntimeEnvironment.setQualifiers("w320dp-h800dp-mdpi");
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class,new Intent(c,MainActivity.class).putExtra("section",2)).setup()){
            MainActivity a=host.get();TagBrowser browser=(TagBrowser)field(a,"tagBrowser");a.findViewById(R.id.btnSearch).performClick();ViewGroup toolbar=(ViewGroup)browser.groupButton.getParent();toolbar.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(56,View.MeasureSpec.EXACTLY));toolbar.layout(0,0,320,56);assertTrue(browser.search.getWidth()>=80);assertEquals(View.GONE,browser.groupButton.getVisibility());assertTrue(browser.search.getRight()<=a.findViewById(R.id.btnSearch).getLeft());
        }
    }
}
