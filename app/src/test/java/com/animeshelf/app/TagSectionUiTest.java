package com.animeshelf.app;
import android.app.*;
import android.view.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowPopupMenu;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagSectionUiTest {
    TagDraftTest f;TagGroups groups;
    @Before public void setup()throws Exception{f=new TagDraftTest();f.setup();groups=new TagGroups(f.db);}
    void drain(){TagDraftTest.drain();TagDraftTest.drain();}
    @Test public void groupEditorUsesTheManualEditorsCompactChips(){
        for(int i=0;i<20;i++)f.db.createTag("短标签"+i);
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,f.intent()).setup()){
            drain();TagGroupEditor group=new TagGroupEditor(host.get(),0,new TagGroupEditor.Data(f.db,0),id->{});group.show();group.list.layout(0,0,320,280);group.render();
            assertTrue(group.adapter.compactFlow);boolean packed=false;
            for(int i=0;i<group.adapter.getCount();i++)if(group.adapter.getItem(i).header==null){
                TagChipAdapter.Row row=group.adapter.getItem(i);if(row.chips.size()>2)packed=true;
                View rendered=group.adapter.getView(i,null,group.list);TextView chip=((TagChipAdapter.Holder)rendered.getTag()).chips.get(0);
                assertEquals(Ui.dp(host.get(),7),chip.getPaddingLeft());assertEquals(Ui.dp(host.get(),4),chip.getPaddingTop());
            }
            assertTrue(packed);
        }
    }
    @Test public void layoutsAreIndependentAndSurviveReopening(){
        long g=groups.saveDefinition(0,"组",Arrays.asList(f.all,f.some,f.unrelated),0,0);
        try(ActivityController<TagEditorActivity> h=Robolectric.buildActivity(TagEditorActivity.class,f.intent()).setup()){
            drain();TagEditorActivity a=h.get();assertEquals(g,a.group);
            for(int cols:new int[]{1,0,1,2,3,4}){chooseLayout(a,"all",cols);assertColumns(a,"全部标签",cols);assertColumns(a,"当前标签",0);assertColumns(a,"标签组",0);}
            chooseLayout(a,"group",2);assertColumns(a,"标签组",2);assertColumns(a,"全部标签",4);assertColumns(a,"当前标签",0);assertFalse(a.draft.dirty());
            for(int cols=0;cols<=4;cols++){chooseLayout(a,"current",cols);assertColumns(a,"当前标签",cols);assertColumns(a,"标签组",2);assertColumns(a,"全部标签",4);}assertFalse(a.draft.dirty());
        }
        try(ActivityController<TagEditorActivity> h=Robolectric.buildActivity(TagEditorActivity.class,f.intent()).setup()){drain();assertColumns(h.get(),"当前标签",4);assertColumns(h.get(),"标签组",2);assertColumns(h.get(),"全部标签",4);}
    }
    void chooseLayout(TagEditorActivity activity,String section,int columns){
        for(int i=0;i<activity.adapter.getCount();i++){
            if(!section.equals(activity.adapter.getItem(i).menuKey))continue;
            assertTrue(activity.adapter.isEnabled(i));
            View header=activity.adapter.getView(i,null,activity.list);
            ((TagChipAdapter.Header)header.getTag()).more.performClick();
            PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();
            assertNotNull(menu);
            SubMenu options=menu.getMenu().findItem(50).getSubMenu();
            assertEquals(5,options.size());
            assertTrue(menu.getMenu().performIdentifierAction(100+columns,0));
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
            menu.dismiss();
            return;
        }
        fail("Missing header: "+section);
    }
    void assertColumns(TagEditorActivity a,String section,int columns){boolean active=false,found=false;for(TagChipAdapter.Row r:a.adapter.rows){if(r.header!=null){active=r.header.startsWith(section);continue;}if(active){found=true;assertEquals(columns,r.columns);if(columns>0){assertTrue(r.chips.size()<=columns);assertEquals(new HashSet<>(r.widths).size(),1);}}}assertTrue(section,found);}
    @Test public void groupDialogStagesOnlyFixedMembersAndSavingDoesNotTagPhotos(){
        long g=groups.saveDefinition(0,"原组",Collections.singleton(f.all),1,1);TagGroups.recordUse(f.db,f.unrelated,100);
        try(ActivityController<TagEditorActivity> h=Robolectric.buildActivity(TagEditorActivity.class,f.intent()).setup()){
            drain();TagEditorActivity a=h.get();TagGroupEditor editor=new TagGroupEditor(a,g,new TagGroupEditor.Data(f.db,g),id->{});editor.show();assertEquals(Collections.singleton(f.all),editor.selected);editor.adapter.clicked.accept(f.some);editor.name.setText("取消改名");editor.dialog.getButton(-2).performClick();assertEquals("原组",groups.get(g).name);assertEquals(1,groups.get(g).count);
            final long[] result={0};TagGroupEditor create=new TagGroupEditor(a,0,new TagGroupEditor.Data(f.db,0),id->result[0]=id);create.show();create.name.setText("新组");create.recent.setProgress(2);create.frequent.setProgress(3);create.adapter.clicked.accept(f.some);int before=f.scalar("SELECT COUNT(*) FROM media_tags");int pending=f.scalar("SELECT COUNT(*) FROM sidecar_jobs");create.dialog.getButton(-1).performClick();drain();assertTrue(result[0]>0);assertFalse(create.dialog.isShowing());assertEquals(2,groups.get(result[0]).recentCount);assertEquals(3,groups.get(result[0]).frequentCount);assertEquals(f.some,groups.tags(result[0],"",0).get(0).id);assertEquals(before,f.scalar("SELECT COUNT(*) FROM media_tags"));assertEquals(pending,f.scalar("SELECT COUNT(*) FROM sidecar_jobs"));
        }
    }
    @Test public void deletingRequiresConfirmationAndFallsBackToFirstOrEmpty(){
        long first=groups.create("A"),last=groups.create("Z");
        try(ActivityController<TagEditorActivity> h=Robolectric.buildActivity(TagEditorActivity.class,f.intent()).setup()){
            drain();TagEditorActivity a=h.get();a.refreshGroups(last);drain();a.sectionMenu("group",a.save).getMenu().performIdentifierAction(2,0);drain();AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(ActivitySmokeTest.text(confirm.getWindow().getDecorView(),"删除此组"));confirm.getButton(-2).performClick();drain();assertEquals(last,a.group);assertNotNull(groups.get(last));
            a.sectionMenu("group",a.save).getMenu().performIdentifierAction(2,0);drain();ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();drain();assertEquals(first,a.group);assertNull(groups.get(last));
            a.sectionMenu("group",a.save).getMenu().performIdentifierAction(2,0);drain();ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();drain();assertEquals(0,a.group);assertEquals("",a.activeGroupName);assertFalse(a.hasGroups);assertFalse(a.sectionMenu("group",a.save).getMenu().findItem(1).isEnabled());assertEquals(3,f.scalar("SELECT COUNT(*) FROM tags"));assertFalse(a.draft.dirty());
        }
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void completeFixedRowsStretchToTheirLongestLabelAndPartialRowsDoNot(){
        android.content.Context context=RuntimeEnvironment.getApplication();
        TagChipAdapter adapter=new TagChipAdapter(context,id->{});
        String longLabel=String.join("",Collections.nCopies(12,"非常长的标签"));
        List<TagChipAdapter.Chip> chips=new ArrayList<>();
        for(String name:Arrays.asList("短",longLabel,"短","短","短",longLabel)){
            chips.add(new TagChipAdapter.Chip(chips.size()+1,name,false));
        }
        List<TagChipAdapter.Row> rows=new ArrayList<>();
        TagChipAdapter.section(rows,"全部标签",chips,342,new android.graphics.Paint(),24,6,4);
        adapter.items(rows);
        ViewGroup parent=new android.widget.ListView(context);
        View row=adapter.getView(1,null,parent);
        measureRow(row);
        List<TextView> views=((TagChipAdapter.Holder)row.getTag()).chips;
        assertTrue(views.get(1).getLineCount()>1);
        int height=views.get(1).getMeasuredHeight();
        for(TextView chip:views){
            assertEquals(height,chip.getMeasuredHeight());
            assertEquals(views.get(0).getMeasuredWidth(),chip.getMeasuredWidth());
        }
        adapter.getView(2,row,parent);
        measureRow(row);
        assertTrue(views.get(0).getMeasuredHeight()<views.get(1).getMeasuredHeight());
        assertEquals(View.GONE,views.get(2).getVisibility());
    }
    private void measureRow(View row){
        row.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        row.layout(0,0,row.getMeasuredWidth(),row.getMeasuredHeight());
    }
    @Test public void headerMenusAndColumnRowsRecycleWithoutLeakingActions(){
        groups.saveDefinition(0,"组",Arrays.asList(f.all,f.some),0,0);
        try(ActivityController<TagEditorActivity> h=Robolectric.buildActivity(TagEditorActivity.class,f.intent()).setup()){
            drain();TagEditorActivity a=h.get();int group=0,all=0;for(int i=0;i<a.adapter.getCount();i++){String key=a.adapter.getItem(i).menuKey;if("group".equals(key))group=i;if("all".equals(key))all=i;}View header=a.adapter.getView(group,null,a.list);TagChipAdapter.Header holder=(TagChipAdapter.Header)header.getTag();assertTrue(header.isClickable());assertEquals(View.VISIBLE,holder.more.getVisibility());a.adapter.getView(all,header,a.list);assertFalse(header.isClickable());assertEquals("全部标签视图",holder.more.getContentDescription());a.adapter.getView(0,header,a.list);assertEquals(View.VISIBLE,holder.more.getVisibility());assertEquals("当前标签视图",holder.more.getContentDescription());assertFalse(header.isClickable());holder.more.performClick();PopupMenu popup=ShadowPopupMenu.getLatestPopupMenu();assertNotNull(popup.getMenu().findItem(50).getSubMenu());popup.dismiss();
            chooseLayout(a,"all",4);View row=null;for(int i=0;i<a.adapter.getCount();i++)if(a.adapter.getItem(i).columns==4){row=a.adapter.getView(i,null,a.list);break;}assertNotNull(row);for(int i=0;i<a.adapter.getCount();i++)if(a.adapter.getItem(i).header==null&&a.adapter.getItem(i).columns==0){a.adapter.getView(i,row,a.list);TagChipAdapter.Holder chips=(TagChipAdapter.Holder)row.getTag();assertEquals(Gravity.CENTER,chips.chips.get(0).getGravity());break;}
        }
    }
}
