package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34},qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagEditorUiTest {
    TagDraftTest fixture;Context c;AppDatabase db;
    @Before public void setup()throws Exception{fixture=new TagDraftTest();fixture.setup();c=fixture.context;db=fixture.db;}
    void drain(){TagDraftTest.drain();}
    @Test public void searchCreatesTagDefinitionImmediatelyAndOnlyStagesMediaChanges()throws Exception{
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();assertSame(a.save.getParent(),a.search.getParent());assertNull(ActivitySmokeTest.text(a.getWindow().getDecorView(),"新建"));assertEquals(View.GONE,a.status.getVisibility());assertEquals(View.GONE,a.addTag.getVisibility());
            a.search.setText("新建草稿标签");a.rebuild();drain();assertEquals(View.VISIBLE,a.addTag.getVisibility());assertEquals(View.GONE,a.strip.getVisibility());assertFalse(a.save.isEnabled());a.addTag.performClick();drain();assertEquals("",a.search.getText().toString());assertTrue(a.save.isEnabled());assertEquals(View.VISIBLE,a.strip.getVisibility());assertEquals(View.GONE,a.addTag.getVisibility());assertTrue(a.draft.names.containsKey("新建草稿标签"));assertEquals(4,fixture.scalar("SELECT COUNT(*) FROM tags"));assertFalse(a.isFinishing());
        }
    }
    @Test public void abandoningImageChangesKeepsTheExplicitlyCreatedTag()throws Exception{
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity activity=host.get();int original=fixture.scalar("SELECT COUNT(*) FROM media_tags");
            activity.search.setText("立即创建");activity.addTag.performClick();drain();
            long id=activity.draft.names.get("立即创建");assertTrue(id>0);assertNotNull(db.getTag(id));assertEquals(original,fixture.scalar("SELECT COUNT(*) FROM media_tags"));
            activity.onBackPressed();org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getButton(-1).performClick();
            assertNotNull(db.getTag(id));assertEquals(original,fixture.scalar("SELECT COUNT(*) FROM media_tags"));
        }
    }
    @Test public void aliasesSuppressDuplicateCreationAndClearNeverDiscardsDraft(){
        SearchNameFixture.put(c,fixture.some,"character");
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();a.stage("新的标签");drain();a.search.setText("character");a.rebuild();drain();assertEquals(View.GONE,a.addTag.getVisibility());assertEquals(View.VISIBLE,a.clear.getVisibility());a.clear.performClick();drain();assertEquals("",a.search.getText().toString());assertTrue(a.draft.dirty());assertTrue(a.draft.names.containsKey("新的标签"));assertFalse(a.isFinishing());
        }
    }
    @Test public void groupSelectorIsASectionHeaderAndRecycledHeadersLoseOldClickActions(){
        long group=new TagGroups(db).create("角色组");new TagGroups(db).add(group,fixture.some);
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();int selector=-1;for(int i=0;i<a.adapter.getCount();i++)if(a.adapter.getItem(i).groupSelector)selector=i;assertTrue(selector>=0);View header=a.adapter.getView(selector,null,a.list);header.performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(1,menu.getMenu().size());assertEquals("角色组",menu.getMenu().getItem(0).getTitle());assertFalse(menu.getMenu().getItem(0).isCheckable());menu.getMenu().performIdentifierAction(0,0);drain();assertEquals(group,a.group);assertEquals(Collections.singletonList(fixture.some),a.draft.candidates(group,""));assertFalse(a.draft.dirty());
            View recycled=a.adapter.getView(0,header,a.list);assertFalse(recycled.isClickable());assertFalse(a.isFinishing());assertEquals(View.GONE,a.status.getVisibility());
        }
    }
    @Test public void currentGroupAndAllTagsShowTheSameStateForAColorCustomizedTag(){
        TagGroups groups=new TagGroups(fixture.db);
        int color=0xff29a58b;
        long group=groups.saveDefinition(0,"角色组",Collections.singletonList(fixture.some),0,0);
        long other=groups.saveDefinition(0,"其他组",Collections.singletonList(fixture.some),0,0);
        assertTrue(TagColors.save(db,fixture.some,color));
        c.getSharedPreferences("display",0).edit().putLong("tagEditorGroup",group).commit();
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity editor=host.get();
            assertEquals(group,editor.group);
            verifyCopies(editor,editor.getColor(R.color.tag_partial_fill));
            renderChip(editor,"group",fixture.some).performClick();
            verifyCopies(editor,editor.getColor(R.color.tag_selected_fill));
            editor.refreshGroups(other);drain();assertEquals(other,editor.group);
            verifyCopies(editor,editor.getColor(R.color.tag_selected_fill));
            renderChip(editor,"current",fixture.some).performClick();
            verifyCopies(editor,Color.TRANSPARENT);
            renderChip(editor,"all",fixture.some).performClick();
            verifyCopies(editor,editor.getColor(R.color.tag_partial_fill));
            assertFalse(editor.save.isEnabled());
            assertEquals(color,db.getTag(fixture.some).color);
        }
    }
    private void verifyCopies(TagEditorActivity editor,int fill){
        for(String section:new String[]{"current","group","all"}){
            TextView chip=renderChip(editor,section,fixture.some);
            assertEquals(section,fill,((GradientDrawable)chip.getBackground()).getColor().getDefaultColor());
        }
    }
    private TextView renderChip(TagEditorActivity editor,String section,long id){
        String active=null;
        for(int i=0;i<editor.adapter.getCount();i++){
            TagChipAdapter.Row row=editor.adapter.getItem(i);
            if(row.header!=null)active=row.menuKey;
            if(!section.equals(active))continue;
            for(int j=0;j<row.chips.size();j++){
                if(row.chips.get(j).id!=id)continue;
                View rendered=editor.adapter.getView(i,null,editor.list);
                return ((TagChipAdapter.Holder)rendered.getTag()).chips.get(j);
            }
        }
        throw new AssertionError("Missing tag "+id+" in "+section);
    }
    @Test public void noGroupsLeavesAnEmptyGroupHeadingAndAllTagsBelowWithoutAnOverflowIcon(){
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();assertEquals(0,a.group);assertEquals("",a.activeGroupName);assertFalse(a.hasGroups);assertNull(a.findViewById(R.id.btnTagEditorMore));int groupRow=-1,allRow=-1;Set<Long> candidates=new HashSet<>();boolean inAll=false;
            for(int i=0;i<a.adapter.rows.size();i++){TagChipAdapter.Row row=a.adapter.rows.get(i);if(row.header!=null){inAll=row.header.startsWith("全部标签");if(row.header.equals("标签组")){groupRow=i;assertFalse(row.groupSelector);}if(inAll)allRow=i;}if(inAll)for(TagChipAdapter.Chip chip:row.chips)candidates.add(chip.id);}
            assertTrue(groupRow>=0);assertTrue(allRow>groupRow);assertEquals(new HashSet<>(Arrays.asList(fixture.all,fixture.some,fixture.unrelated)),candidates);assertFalse(a.draft.dirty());
        }
    }
    @Test public void cancelledTagsStayInCurrentSectionAndRenderEmptyInsteadOfRed(){
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();a.draft.toggle(fixture.unrelated,false);a.draft.toggle(fixture.unrelated,false);a.draft.toggle(fixture.all,false);a.rebuild();drain();boolean current=false,found=false;
            for(TagChipAdapter.Row row:a.adapter.rows){
                if(row.header!=null)current="current".equals(row.menuKey);
                else assertEquals(current,row.markDraftChanges);
                if(current)for(TagChipAdapter.Chip chip:row.chips)if(chip.id==fixture.unrelated){
                    found=true;assertTrue(chip.cancelledAddition);assertEquals(TagDraft.NONE,chip.state);
                }
            }
            assertTrue(found);
            for(long id:new long[]{fixture.all,fixture.unrelated}){
                TextView chip=renderChip(a,"current",id);
                assertEquals(Color.TRANSPARENT,((GradientDrawable)chip.getBackground()).getColor().getDefaultColor());
            }
        }
    }
    @Test public void partialTagsUseSolidGrayFillAndRemoveModeCannotCreateFromSearch(){
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent().putExtra("remove",true)).setup()){
            drain();TagEditorActivity a=host.get();TextView chip=renderChip(a,"current",fixture.some);assertEquals(a.getColor(R.color.tag_partial_fill),((GradientDrawable)chip.getBackground()).getColor().getDefaultColor());assertEquals("角色",chip.getText().toString());assertTrue(chip.getContentDescription().toString().contains("部分已有"));a.search.setText("不应新增");a.rebuild();drain();assertEquals(View.GONE,a.addTag.getVisibility());assertFalse(a.draft.dirty());
        }
    }

    @Test @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void colorWheelPreviewsAndSavesTheChosenColor(){
        try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){
            int[] selected={0};
            Activity activity=host.get();
            TagColors.choose(activity,"颜色预览",Color.GREEN,value->selected[0]=value);
            AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            View decor=dialog.getWindow().getDecorView();
            GalleryInteractionTest.layout(decor,360,660);
            View wheel=decor.findViewWithTag("tag-color-wheel");
            assertNotNull(wheel);
            assertTrue(wheel.getWidth()>100);
            long time=android.os.SystemClock.uptimeMillis();
            for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP}){
                MotionEvent tap=MotionEvent.obtain(time,time,action,wheel.getWidth()-9,wheel.getHeight()/2f,0);
                assertTrue(wheel.dispatchTouchEvent(tap));tap.recycle();
            }
            View preview=ActivitySmokeTest.text(decor,"颜色预览");
            assertNotNull(preview);
            int previewColor=((GradientDrawable)preview.getBackground()).getColor().getDefaultColor();
            dialog.getButton(-1).performClick();
            assertEquals(previewColor,selected[0]);
            assertTrue(Color.red(selected[0])>240);
            assertTrue(Color.green(selected[0])<35);
        }
    }
}
