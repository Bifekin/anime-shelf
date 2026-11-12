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
    @Test public void searchLivesInToolbarAndAddRowOnlyStagesUntilSave()throws Exception{
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();assertSame(a.save.getParent(),a.search.getParent());assertNull(ActivitySmokeTest.text(a.getWindow().getDecorView(),"新建"));assertEquals(View.GONE,a.status.getVisibility());assertEquals(View.GONE,a.addTag.getVisibility());
            a.search.setText("新建草稿标签");a.rebuild();drain();assertEquals(View.VISIBLE,a.addTag.getVisibility());assertEquals(View.GONE,a.strip.getVisibility());assertFalse(a.save.isEnabled());a.addTag.performClick();drain();assertEquals("",a.search.getText().toString());assertTrue(a.save.isEnabled());assertEquals(View.VISIBLE,a.strip.getVisibility());assertEquals(View.GONE,a.addTag.getVisibility());assertTrue(a.draft.names.containsKey("新建草稿标签"));assertEquals(3,fixture.scalar("SELECT COUNT(*) FROM tags"));assertFalse(a.isFinishing());
        }
    }
    @Test public void aliasesSuppressDuplicateCreationAndClearNeverDiscardsDraft(){
        SearchNameFixture.put(c,fixture.some,"character");
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();a.stage("新的标签");a.search.setText("character");a.rebuild();drain();assertEquals(View.GONE,a.addTag.getVisibility());assertEquals(View.VISIBLE,a.clear.getVisibility());a.clear.performClick();drain();assertEquals("",a.search.getText().toString());assertTrue(a.draft.dirty());assertTrue(a.draft.names.containsKey("新的标签"));assertFalse(a.isFinishing());
        }
    }
    @Test public void groupSelectorIsASectionHeaderAndRecycledHeadersLoseOldClickActions(){
        long group=new TagGroups(db).create("角色组");new TagGroups(db).add(group,fixture.some);
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity a=host.get();int selector=-1;for(int i=0;i<a.adapter.getCount();i++)if(a.adapter.getItem(i).groupSelector)selector=i;assertTrue(selector>=0);View header=a.adapter.getView(selector,null,a.list);header.performClick();PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();assertEquals(1,menu.getMenu().size());assertEquals("角色组",menu.getMenu().getItem(0).getTitle());assertFalse(menu.getMenu().getItem(0).isCheckable());menu.getMenu().performIdentifierAction(0,0);drain();assertEquals(group,a.group);assertEquals(Collections.singletonList(fixture.some),a.draft.candidates(group,""));assertFalse(a.draft.dirty());
            View recycled=a.adapter.getView(0,header,a.list);assertFalse(recycled.isClickable());assertFalse(a.isFinishing());assertEquals(View.GONE,a.status.getVisibility());
        }
    }
    @Test public void activeGroupColorIsUsedForItsTagsThroughoutTheEditor(){
        TagGroups groups=new TagGroups(fixture.db);
        int color=0xff29a58b;
        long group=groups.saveDefinition(0,"自定义配色",Arrays.asList(fixture.all,fixture.some),0,0,color);
        assertEquals(color,groups.get(group).chipColor);
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            drain();TagEditorActivity editor=host.get();
            assertEquals(group,editor.group);
            int matching=0;
            for(TagChipAdapter.Row row:editor.adapter.rows)for(TagChipAdapter.Chip chip:row.chips){
                if(chip.id==fixture.all||chip.id==fixture.some){assertEquals(color,chip.color);matching++;}
                if(chip.id==fixture.unrelated)assertEquals(0,chip.color);
            }
            assertEquals(6,matching);
        }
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
            for(TagChipAdapter.Row row:a.adapter.rows){if(row.header!=null)current=row.header.startsWith("当前标签");if(current)for(TagChipAdapter.Chip chip:row.chips)if(chip.id==fixture.unrelated){found=true;assertTrue(chip.dashed);assertEquals(TagDraft.NONE,chip.state);}}
            assertTrue(found);TagDraft d=a.draft;List<TagChipAdapter.Row> rows=new ArrayList<>();android.graphics.Paint p=new android.graphics.Paint();p.setTextSize(14);TagChipAdapter.section(rows,"当前标签",Arrays.asList(new TagChipAdapter.Chip(d,fixture.all),new TagChipAdapter.Chip(d,fixture.unrelated)),300,p,24,6);TagChipAdapter renderer=new TagChipAdapter(a,id->{});renderer.items(rows);View view=renderer.getView(1,null,a.list);List<TextView> chips=((TagChipAdapter.Holder)view.getTag()).chips;assertEquals(((GradientDrawable)chips.get(0).getBackground()).getColor(),((GradientDrawable)chips.get(1).getBackground()).getColor());
        }
    }
    @Test public void partialTagsUseStripedFillAndRemoveModeCannotCreateFromSearch(){
        TagDraft d=fixture.draft();List<TagChipAdapter.Row> rows=new ArrayList<>();android.graphics.Paint p=new android.graphics.Paint();p.setTextSize(14);TagChipAdapter.section(rows,"当前标签",Collections.singletonList(new TagChipAdapter.Chip(d,fixture.some)),300,p,24,6);
        try(ActivityController<TagEditorActivity> host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent().putExtra("remove",true)).setup()){
            drain();TagEditorActivity a=host.get();TagChipAdapter adapter=new TagChipAdapter(a,id->{});adapter.items(rows);View row=adapter.getView(1,null,a.list);TextView chip=((TagChipAdapter.Holder)row.getTag()).chips.get(0);assertEquals(2,((android.graphics.drawable.LayerDrawable)chip.getBackground()).getNumberOfLayers());assertEquals("角色",chip.getText().toString());assertTrue(chip.getContentDescription().toString().contains("部分已有"));a.search.setText("不应新增");a.rebuild();drain();assertEquals(View.GONE,a.addTag.getVisibility());assertFalse(a.draft.dirty());
        }
    }
}
