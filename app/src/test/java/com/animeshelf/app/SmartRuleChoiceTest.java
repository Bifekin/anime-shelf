package com.animeshelf.app;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class SmartRuleChoiceTest {
    @Before public void setup() throws Exception { new MediaBrowseTest().setup(); }

    @Test public void addPickReopenAndRestoreLeaveChangesStaged() {
        Bundle saved = new Bundle();
        try (var host = Robolectric.buildActivity(SmartAlbumActivity.class).setup()) {
            SmartAlbumActivity a = host.get();
            ActivitySmokeTest.text(a.editor.mode, "任意满足").performClick();
            assertEquals("any", a.draft().match);
            a.editor.add.performClick();
            var f = a.activeForm;
            assertTrue(f.field.expanded());
            ViewGroup groups = (ViewGroup) f.field.getChildAt(1);
            assertEquals(23, checkButtons(groups, true));
            f.field.measure(View.MeasureSpec.makeMeasureSpec(296, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            f.field.layout(0, 0, 296, f.field.getMeasuredHeight());
            assertEquals(23, checkButtons(groups, false));
            ActivitySmokeTest.text(groups, "文件名").performClick();
            assertFalse(f.field.expanded());
            assertEquals("name", f.value().field);
            ActivitySmokeTest.text(f.op, "开头是").performClick();
            assertEquals("startsWith", f.value().op);
            f.value.setText("holiday");
            f.field.getChildAt(0).performClick();
            ActivitySmokeTest.text(groups, "文件名").performClick();
            assertEquals("holiday", f.value().value);
            f.field.getChildAt(0).performClick();
            assertTrue(a.draft().conditions.isEmpty());
            host.saveInstanceState(saved);
        }
        try (var host = Robolectric.buildActivity(SmartAlbumActivity.class).setup(saved)) {
            SmartAlbumActivity a = host.get();
            var f = a.activeForm;
            assertTrue(f.field.expanded());
            assertEquals("holiday", f.value().value);
            assertEquals("startsWith", f.value().op);
            ActivitySmokeTest.text(f.field, "标签").performClick();
            assertEquals("", f.value().value);
            a.activeDialog.close.performClick();
            assertTrue(a.draft().conditions.isEmpty());
        }
    }

    private static SmartAlbumActivity.ConditionForm select(SmartAlbumActivity a,
            SmartAlbumActivity.GroupEditor parent,String title){
        parent.add.performClick();
        var form=a.activeForm;
        assertTrue(form.field.expanded());
        var button=ActivitySmokeTest.text(form.field.getChildAt(1),title);
        assertNotNull(title,button);
        button.performClick();
        assertFalse(form.field.expanded());
        assertEquals(title,form.field.getSelectedItem());
        return form;
    }

    @Test public void commonFieldsAreAvailableInsideNestedGroupsWithoutDuplicatingShortcuts() throws Exception {
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class,
                new android.content.Intent().putExtra("editTree","")).setup()){
            var a=host.get();
            a.editor.addGroup(new SmartRule.Group());
            var nested=a.editor.gs.get(0);
            for(String label:new String[]{"正式标签组","图库","来源相册","堆叠状态","待保存元数据","媒体文字","文件大小","宽度","高度"})
                assertNull(label,ActivitySmokeTest.text(a.body,label));
            var stack=select(a,nested,"堆叠状态");
            assertEquals("stacked",stack.value().value);
            assertEquals(View.VISIBLE,stack.inlineChoices.getVisibility());
            stack.inlineChoices.getChildAt(2).performClick();
            a.activeDialog.confirm.performClick();
            assertEquals("cover",nested.cs.get(0).condition.value);
            var pending=select(a,nested,"待保存元数据");
            assertEquals("1",pending.value().value);
            a.activeDialog.confirm.performClick();
            assertEquals("待保存元数据",nested.cs.get(1).summary.getText().toString());
            assertTrue(a.editor.cs.isEmpty());
            for(String label:new String[]{"文件大小","宽度","高度"}){
                var number=select(a,nested,label);
                assertEquals("gte",number.value().op);
                number.value.setText("128");
                a.activeDialog.confirm.performClick();
                assertNull(a.activeDialog);
            }
            var saved=SmartRule.fromJson(a.collect().toJson());
            assertNull(saved.error);
            assertEquals(5,saved.groups.get(0).conditions.size());
            assertEquals("stack",saved.groups.get(0).conditions.get(0).field);
            assertEquals("pending",saved.groups.get(0).conditions.get(1).field);
            nested.cs.get(0).root.performClick();
            assertEquals("堆叠状态",a.activeForm.field.getSelectedItem());
            assertEquals("cover",a.activeForm.value().value);
            a.activeDialog.close.performClick();
        }
    }

    @Test public void formalGroupAndTextUseTheirEditorsAndRoundTrip() throws Exception {
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            var a=host.get();
            long tag=a.db.createTag("蓝");
            long id=new TagGroups(a.db).saveDefinition(0,"色调",java.util.List.of(tag),5,5);
            var group=select(a,a.editor,"正式标签组");
            group.choose.performClick();
            ActivitySmokeTest.drain();
            var chooser=ShadowAlertDialog.getLatestAlertDialog();
            ListView list=chooser.findViewById(android.R.id.list);
            assertNotNull(list);
            list.performItemClick(null,0,list.getItemIdAtPosition(0));
            assertEquals(Long.toString(id),group.value().value);
            assertTrue(group.choose.getText().toString().contains("色调"));
            a.activeDialog.confirm.performClick();
            assertTrue(a.editor.cs.get(0).summary.getText().toString().contains("色调"));
            var text=select(a,a.editor,"媒体文字");
            text.choose.performClick();
            var dialog=ShadowAlertDialog.getLatestAlertDialog();
            EditText input=findInput(dialog.getWindow().getDecorView());
            assertNotNull(input);
            dialog.getButton(-1).performClick();
            assertTrue(dialog.isShowing());
            assertEquals("",text.value().value);
            input.setText("海风");
            dialog.getButton(-1).performClick();
            assertFalse(dialog.isShowing());
            a.activeDialog.confirm.performClick();
            var tree=SmartRule.fromJson(a.collect().toJson());
            assertNull(tree.error);
            assertEquals("海风",QueryDefinition.textSpec(tree.conditions.get(1).value).term);
            assertEquals("媒体文字 · 包含 海风",a.editor.cs.get(1).summary.getText().toString());
        }
    }

    private static EditText findInput(View view){
        if(view instanceof EditText input)return input;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            EditText input=findInput(group.getChildAt(i));
            if(input!=null)return input;
        }
        return null;
    }

    private static int checkButtons(ViewGroup parent, boolean enlarge) {
        int count = 0;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof Button button) {
                count++;
                if (enlarge) button.setTextSize(21);
                else {
                    assertEquals(Math.max(30,button.getLineHeight()+6),button.getHeight());
                    assertTrue(button.getLeft() >= 0 && button.getRight() <= parent.getWidth());
                    assertTrue(button.getBottom() <= parent.getHeight());
                }
            } else if (child instanceof ViewGroup nested) count += checkButtons(nested, enlarge);
        }
        return count;
    }

    @Test public void longCatalogIsBoundedAndKeepsOriginalIndexAfterFiltering() {
        try (var host = Robolectric.buildActivity(SmartAlbumActivity.class).setup()) {
            SmartAlbumActivity a = host.get();
            String[] labels = new String[1000];
            for (int i = 0; i < labels.length; i++) labels[i] = "分组 " + i;
            var selector = RuleChoice.catalog(new SearchStyle(a), "标签分组", labels);
            a.body.addView(selector);
            selector.setSelection(10);
            selector.getChildAt(0).performClick();
            var dialog = ShadowAlertDialog.getLatestAlertDialog();
            ListView list = dialog.findViewById(android.R.id.list);
            View frame = (View) list.getParent();
            assertTrue(frame.getLayoutParams().height <= 640 / 3);
            assertEquals(1000, list.getCount());
            EditText search = (EditText) ((ViewGroup) frame.getParent()).getChildAt(0);
            search.setText("分组 978");
            assertEquals(1, list.getCount());
            list.performItemClick(null, 0, list.getItemIdAtPosition(0));
            assertEquals(978, selector.getSelectedItemPosition());
            assertFalse(dialog.isShowing());
            selector.getChildAt(0).performClick();
            ShadowAlertDialog.getLatestAlertDialog().cancel();
            assertEquals(978, selector.getSelectedItemPosition());
        }
    }
}
