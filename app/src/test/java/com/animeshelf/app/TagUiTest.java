package com.animeshelf.app;
import android.app.*;
import android.content.Context;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=34,qualifiers="w360dp-h800dp-mdpi") @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class TagUiTest {
    Context context;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);}
    @Test public void filteredGroupSelectionIsStagedUntilSaveAndCancelKeepsMembership(){
        long tag=db.createTag("角色");TagGroups groups=new TagGroups(db);long a=groups.create("作品甲"),b=groups.create("作品乙");groups.add(a,tag);
        List<TagUi.Choice> rows=Arrays.asList(new TagUi.Choice(a,"作品甲","","folder"),new TagUi.Choice(b,"作品乙","","folder"));Set<Long> original=groups.forTag(tag);
        try(ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            TagUi.Chooser choose=new TagUi.Chooser(c.get(),"所属标签组","可多选",rows,original,true,"保存",ids->groups.setForTag(tag,ids),null,null);choose.show();choose.search.setText("乙");assertEquals(1,choose.adapter.getCount());choose.list.performItemClick(null,0,b);assertEquals(new HashSet<>(Arrays.asList(a,b)),choose.selected);assertEquals(Collections.singleton(a),groups.forTag(tag));choose.dialog.getButton(-2).performClick();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertEquals(Collections.singleton(a),groups.forTag(tag));assertEquals(Collections.singleton(a),original);
            TagUi.Chooser save=new TagUi.Chooser(c.get(),"所属标签组","可多选",rows,original,true,"保存",ids->groups.setForTag(tag,ids),null,null);save.show();Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();save.search.setText("乙");save.list.performItemClick(null,0,b);save.search.setText("不存在");assertEquals(0,save.adapter.getCount());save.dialog.getButton(-1).performClick();assertEquals(new HashSet<>(Arrays.asList(a,b)),groups.forTag(tag));
        }
    }
    EditText input(View view){if(view instanceof EditText)return(EditText)view;if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){EditText found=input(group.getChildAt(i));if(found!=null)return found;}}return null;}
    @Test public void invalidFormRemainsOpenAndDoesNotSubmitUntilCorrected(){
        try(ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            List<String> saved=new ArrayList<>();AlertDialog dialog=TagUi.input(c.get(),"新建标签","标签名","",name->{if(name.equals("重复"))throw new IllegalArgumentException("名称重复");saved.add(name);});EditText text=input(dialog.getWindow().getDecorView());assertNotNull(text);dialog.getButton(-1).performClick();assertTrue(dialog.isShowing());assertNotNull(text.getError());assertTrue(saved.isEmpty());text.setText("重复");dialog.getButton(-1).performClick();assertTrue(dialog.isShowing());assertEquals("名称重复",text.getError().toString());text.setText("角色甲");dialog.getButton(-1).performClick();assertEquals(Collections.singletonList("角色甲"),saved);assertFalse(dialog.isShowing());
        }
    }
    @Test public void recycledChoiceRowsResetSelectionAndOptionalSubtitles(){
        try(ActivityController<Activity> c=Robolectric.buildActivity(Activity.class).setup()){
            TagUi.Choice first=new TagUi.Choice(1,"作品甲","标签组","folder"),second=new TagUi.Choice(2,"角色乙","","tag");View row=TagUi.choiceRow(c.get(),first,true,true);TagUi.ChoiceViews holder=(TagUi.ChoiceViews)row.getTag();assertTrue(holder.check.isChecked());assertEquals(View.VISIBLE,holder.hint.getVisibility());assertSame(row,TagUi.choiceRow(c.get(),second,false,true,row));assertFalse(holder.check.isChecked());assertEquals(View.GONE,holder.hint.getVisibility());assertEquals("角色乙",holder.name.getText().toString());assertFalse(row.isActivated());
        }
    }
}
