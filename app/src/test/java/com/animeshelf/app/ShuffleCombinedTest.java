package com.animeshelf.app;

import android.view.View;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowPopupMenu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.animeshelf.app.SettingsLayoutTest.text;
import static com.animeshelf.app.ShuffleGridTest.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-night-mdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShuffleCombinedTest {
    private final ShuffleGridTest grid=new ShuffleGridTest();
    private final LibraryDatabaseTest f=grid.f;
    @Before public void init()throws Exception{grid.init();}
    @After public void close(){grid.cleanup();}

    @Test public void allSevenConditionsUseOneDraftAndResetCannotEscapeEntryAlbum()throws Exception{
        long entry=f.db.createAlbum("夏日",null,false,null);
        long extra=f.db.createAlbum("晴天",null,false,null);
        long character=f.db.createTag("蓝发"),work=f.db.createTag("积雨云");
        var groups=new TagGroups(f.db);
        long group=groups.create("作品");
        groups.add(group,work);
        // 1–2 survive; each other sample fails exactly one condition, including the entry.
        var ids=new ArrayList<Long>();
        for(int i=1;i<=9;i++){
            long id=grid.make(i,i!=3);
            ids.add(id);
            f.db.setRating(id,i==4?4:5);
            if(i!=5)f.db.addToAlbum(extra,List.of(id));
            if(i!=6)f.db.addTagToMedia(id,character,"MANUAL",1);
            if(i!=7)f.db.addTagToMedia(id,work,"MANUAL",1);
            if(i==8)f.db.getWritableDatabase().execSQL(
                    "UPDATE media SET folder_key='Other',relative_path='Other/' WHERE id="+id);
            if(i!=9)f.db.addToAlbum(entry,List.of(id));
        }
        new StackRepository(f.db).group(ids.subList(0,2),null);
        var q=new LibraryQuery();
        q.mode="album";
        q.id=entry;
        try(var host=grid.openScope(q)){
            var a=host.get();
            steady(a);
            var c=a.controller;
            var initial=c.session.round;
            long before=c.session.number;
            var panel=rangePanel(c);
            choose(panel,"文件夹","primary|Test");
            choose(panel,"相册",extra);
            choose(panel,"标签",character);
            choose(panel,"标签组",group);
            text(panel,"只看收藏").performClick();
            text(panel,"5 星").performClick();
            text(panel,"每张独立").performClick();
            assertSame(initial,c.session.round);
            assertEquals(before,c.session.number);
            ShufflePanelTest.draw(panel,"all-seven",360,706);
            assertTrue(text(panel,"应用并重排").performClick());
            steady(a);
            var applied=c.session.round;
            assertEquals(before+1,c.session.number);
            assertEquals(new ShuffleScope("primary|Test",extra,false,character,group),applied.source().limits);
            assertEquals(new ShuffleSession.Options(true,1<<5,true),applied.options());
            assertArrayEquals(new long[]{ids.get(0),ids.get(1)},Arrays.stream(applied.order().ids()).sorted().toArray());

            panel=rangePanel(c);
            assertFalse(text(panel,"应用并重排").isEnabled());
            for(String value:List.of("只看收藏","5 星","每张独立"))assertTrue(text(panel,value).isSelected());
            text(panel,"重置").performClick();
            assertTrue(text(panel,"每叠一张").isSelected());
            assertFalse(text(panel,"5 星").isSelected());
            text(panel,"取消").performClick();
            assertSame(applied,c.session.round);

            panel=rangePanel(c);
            text(panel,"重置").performClick();
            text(panel,"应用并重排").performClick();
            steady(a);
            assertEquals(before+2,c.session.number);
            assertEquals(ShuffleSettings.defaults(initial.source()),ShuffleSettings.of(c.session.round));
            assertEquals(8,c.session.round.order().memberTotal());
            assertEquals(7,c.session.round.size());
            assertEquals(-1,c.session.round.order().position(ids.get(8)));
        }
    }

    private static int labels(View root,String expected){
        if(root instanceof android.widget.TextView label&&expected.contentEquals(label.getText()))return 1;
        int total=0;
        if(root instanceof android.view.ViewGroup group){
            for(int i=0;i<group.getChildCount();i++)total+=labels(group.getChildAt(i),expected);
        }
        return total;
    }

    @Test public void multiChoiceIntersectsClassesAndKeepsTheChosenDepthAcrossColdEntry()throws Exception{
        long blue=f.db.createTag("蓝发"),silver=f.db.createTag("银发");
        long rain=f.db.createTag("细雨"),wind=f.db.createTag("微风");
        var groups=new TagGroups(f.db);
        long g1=groups.create("雨天"),g2=groups.create("晴天");
        groups.add(g1,rain);
        groups.add(g2,wind);
        long album=f.db.createAlbum("夏日",null,false,null);
        var rule=new SmartRule();
        rule.conditions.add(new SmartRule.Condition("favorite","eq","1"));
        long smart=f.db.createAlbum("偏爱",null,true,rule.toJson());
        long[] ids=new long[9];
        for(int i=1;i<=8;i++){
            long id=ids[i]=grid.make(i,i==2||i>=5&&i<8);
            String folder=switch(i){
                case 1,4 -> "Test";
                case 3 -> "Test/Nested";
                case 5 -> "Elsewhere";
                default -> "Archive";
            };
            f.db.getWritableDatabase().execSQL("UPDATE media SET folder_key=?,relative_path=? WHERE id=?",
                    new Object[]{folder,folder+"/",id});
            if(i!=1)f.db.setRating(id,i==4?3:5);
            if(i==1||i==3||i==4)f.db.addToAlbum(album,List.of(id));
            if(i!=6)f.db.addTagToMedia(id,i%2==0?silver:blue,"MANUAL",1);
            if(i!=7)f.db.addTagToMedia(id,i%2==0?wind:rain,"MANUAL",1);
        }
        var narrow=new ShuffleScope(Set.of("primary|Test","primary|Archive"),false,
                Map.of(album,false,smart,true),Set.of(blue,silver),Set.of(g1,g2));
        var options=new ShuffleSession.Options(false,1|(1<<5),false);
        long[] sequence;
        try(var host=grid.grid(false)){
            var c=host.get().controller;
            var start=c.session.round;
            long number=c.session.number;
            var panel=rangePanel(c);
            var folders=picker(panel,"文件夹");
            android.widget.ListView rows=folders.findViewById(android.R.id.list);
            android.widget.EditText search=folders.findViewById(android.R.id.edit);
            toggleChoice(folders,"primary|Test");
            search.setText("Archive");
            await(()->rows.isEnabled()&&rows.getCount()==1);
            toggleChoice(folders,"primary|Archive");
            search.setText("");
            await(()->rows.isEnabled()&&rows.getCount()>2);
            text(folders.root,"仅看已选").performClick();
            await(()->rows.isEnabled()&&rows.getCount()==2);
            assertNotNull(text(folders.root,"已选 2 项"));
            ShufflePanelTest.draw(folders.findViewById(android.R.id.content),"folder-picker-multiple",360,750);
            assertTrue(folders.confirm.performClick());
            var depth=(android.widget.CheckBox)text(panel,"包含子目录");
            assertTrue(depth.isChecked());
            depth.performClick();
            assertFalse(depth.isChecked());
            choose(panel,"相册",album,smart);
            choose(panel,"标签",blue,silver);
            choose(panel,"标签组",g1,g2);
            text(panel,"未评级").performClick();
            text(panel,"5 星").performClick();
            assertEquals(4,labels(panel,"已选 2 项"));
            assertSame(start,c.session.round);
            assertEquals(number,c.session.number);
            ShufflePanelTest.draw(panel,"multi-scope",360,736);

            var tags=picker(panel,"标签");
            ShufflePanelTest.draw(tags.findViewById(android.R.id.content),"tag-picker-multiple",360,750);
            toggleChoice(tags,blue);
            assertTrue(tags.close.performClick());
            assertEquals(4,labels(panel,"已选 2 项"));
            assertTrue(text(panel,"应用并重排").performClick());
            steady(c);
            assertEquals(number+1,c.session.number);
            assertEquals(new ShuffleSettings(narrow,options),ShuffleSettings.of(c.session.round));
            sequence=c.session.round.order().ids().clone();
            assertArrayEquals(new long[]{ids[1],ids[2]},Arrays.stream(sequence).sorted().toArray());
        }
        ShuffleMemoryTest.drain();
        ShuffleHistory.invalidate();
        try(var host=grid.grid(false)){
            var c=host.get().controller;
            assertArrayEquals(sequence,c.session.round.order().ids());
            assertEquals(new ShuffleSettings(narrow,options),ShuffleSettings.of(c.session.round));
            var panel=rangePanel(c);
            assertEquals(4,labels(panel,"已选 2 项"));
            assertFalse(text(panel,"应用并重排").isEnabled());
            assertFalse(((android.widget.CheckBox)text(panel,"包含子目录")).isChecked());
            var clear=SettingsLayoutTest.actions(panel).stream()
                    .filter(v->"清除标签".equals(String.valueOf(v.getContentDescription())))
                    .findFirst().orElseThrow();
            clear.performClick();
            assertEquals(3,labels(panel,"已选 2 项"));
            assertTrue(text(panel,"未评级").isSelected());
            assertTrue(text(panel,"5 星").isSelected());
            text(panel,"取消").performClick();
            assertEquals(narrow,c.session.round.source().limits);
            panel=rangePanel(c);
            text(panel,"包含子目录").performClick();
            text(panel,"应用并重排").performClick();
            steady(c);
            assertTrue(c.session.round.source().limits.children());
            assertArrayEquals(new long[]{ids[1],ids[2],ids[3]},Arrays.stream(c.session.round.order().ids()).sorted().toArray());
        }
    }

    @Test public void longFolderAppearsOnlyAfterAnExplicitRequestInThePanel()throws Exception{
        long id=grid.make(1,false);
        String path="Pictures/夏日画集/海岸线";
        f.db.getWritableDatabase().execSQL("UPDATE media SET folder_key=?,relative_path=? WHERE id=?",
                new Object[]{path,path+"/",id});
        var q=new LibraryQuery();
        q.mode="folder";
        q.folder="primary|"+path;
        try(var host=grid.openScope(q)){
            var a=host.get();
            steady(a);
            var c=a.controller;
            assertEquals(1,c.session.round.size());
            var round=c.session.round;
            var panel=rangePanel(c);
            var origin=(android.widget.TextView)text(panel,"海岸线");
            assertNotNull(origin);
            assertTrue(origin.performLongClick());
            assertTrue(origin.getText().toString().endsWith(path));
            assertTrue(origin.performLongClick());
            assertEquals("海岸线",origin.getText().toString());
            assertFalse(text(panel,"应用并重排").isEnabled());
            text(panel,"取消").performClick();
            assertSame(round,c.session.round);
            plainTitle(a);
        }
    }

    @Test public void resolvingOneDeletedChoiceKeepsTheOtherTagsInThatCategory()throws Exception{
        long keep=f.db.createTag("晨雾"),gone=f.db.createTag("暮色");
        long dawn=grid.make(1,true),dusk=grid.make(2,true);
        grid.make(3,true);
        f.db.addTagToMedia(dawn,keep,"MANUAL",1);
        f.db.addTagToMedia(dusk,gone,"MANUAL",1);
        var scope=new ShuffleScope(Set.of(),true,Map.of(),Set.of(keep,gone),Set.of());
        var saved=new ShuffleSettings(scope,new ShuffleSession.Options(true,0,false));
        var q=new LibraryQuery();
        try(var host=grid.openScope(q)){
            var c=host.get().controller;
            steady(c);
            c.applyRange(saved);
            steady(c);
            assertArrayEquals(new long[]{dawn,dusk},Arrays.stream(c.session.round.order().ids()).sorted().toArray());
        }
        ShuffleMemoryTest.drain();
        f.db.getWritableDatabase().execSQL("DELETE FROM tags WHERE id="+gone);
        try(var host=grid.openScope(q)){
            var c=host.get().controller;
            await(()->c.state.invalidSettings&&!c.loading());
            assertNull(c.pager.page);
            long before=c.session.number;
            var panel=rangePanel(c);
            assertNotNull(text(panel,"晨雾"));
            assertEquals(1,labels(panel,"已选 1 项"));
            assertFalse(text(panel,"应用并重排").isEnabled());
            ShufflePanelTest.draw(panel,"partial-tag-repair",360,736);
            text(panel,"清除失效项").performClick();
            assertTrue(text(panel,"应用并重排").isEnabled());
            text(panel,"取消").performClick();
            assertNull(c.pager.page);
            assertEquals(saved,c.session.settings.load());
            assertEquals(before,c.session.number);
            panel=rangePanel(c);
            assertFalse(text(panel,"应用并重排").isEnabled());
            text(panel,"清除失效项").performClick();
            text(panel,"应用并重排").performClick();
            steady(c);
            assertEquals(before+1,c.session.number);
            assertEquals(Set.of(keep),c.session.round.source().limits.tags());
            assertArrayEquals(new long[]{dawn},c.session.round.order().ids());
            assertTrue(c.session.round.options().favorites());
        }
    }

    @Test public void repairingOneDeletedReferenceRetainsAllOtherRestrictionsUntilConfirmed()throws Exception{
        long tag=f.db.createTag("清晨");
        long album=f.db.createAlbum("春日",null,false,null);
        long a=grid.make(1,true),b=grid.make(2,true),lower=grid.make(3,true);
        long outside=grid.make(4,true),notFavorite=grid.make(5,false);
        for(long id:new long[]{a,b,lower,outside,notFavorite}){
            f.db.setRating(id,id==lower?4:5);
            if(id!=outside)f.db.addToAlbum(album,List.of(id));
        }
        f.db.addTagToMedia(a,tag,"MANUAL",1);
        var q=new LibraryQuery();
        var cfg=new ShuffleSettings(new ShuffleScope("primary|Test",album,false,tag,0),
                new ShuffleSession.Options(true,1<<5,true));
        try(var host=grid.openScope(q)){
            steady(host.get());
            var c=host.get().controller;
            c.applyRange(cfg);
            steady(c);
            assertArrayEquals(new long[]{a},c.session.round.order().ids());
        }
        ShuffleMemoryTest.drain();
        f.db.getWritableDatabase().execSQL("DELETE FROM tags WHERE id="+tag);
        try(var host=grid.openScope(q)){
            var c=host.get().controller;
            await(()->c.state.invalidSettings&&!c.loading());
            assertNull(c.pager.page);
            var panel=rangePanel(c);
            assertTrue(text(panel,"5 星").isSelected());
            assertTrue(text(panel,"每张独立").isSelected());
            assertTrue(text(panel,"只看收藏").isSelected());
            text(panel,"4 星").performClick();
            assertFalse(text(panel,"应用并重排").isEnabled());
            text(panel,"取消").performClick();
            assertNull(c.pager.page);
            assertEquals(cfg,c.session.settings.load());
            panel=rangePanel(c);
            text(panel,"清除失效项").performClick();
            assertNull(c.pager.page);
            text(panel,"应用并重排").performClick();
            steady(c);
            assertArrayEquals(new long[]{a,b},Arrays.stream(c.session.round.order().ids()).sorted().toArray());
            assertEquals(new ShuffleScope("primary|Test",album,false,0,0),c.session.round.source().limits);
            assertEquals(cfg.options(),c.session.round.options());
        }
    }

    @Test public void originalFolderAndRatingRemainEnforcedWhenResettingSearchOrSmartAlbum()throws Exception{
        long four=grid.make(1,false),five=grid.make(2,true),low=grid.make(3,false),other=grid.make(4,true);
        f.db.setRating(four,4);
        f.db.setRating(five,5);
        f.db.setRating(low,3);
        f.db.setRating(other,5);
        f.db.getWritableDatabase().execSQL(
                "UPDATE media SET folder_key='Other',relative_path='Other/' WHERE id="+other);
        var spec=new SearchSpec();
        spec.filters.put("folder:primary|Test","Test");
        spec.filters.put("minRating","4");
        var smart=new LibraryQuery();
        smart.mode="smart";
        smart.id=f.db.createAlbum("四星以上",null,true,spec.rule(f.db,true).toJson());
        for(var q:List.of(spec.query(),smart)){
            try(var host=grid.openScope(q)){
                var a=host.get();
                steady(a);
                var c=a.controller;
                var panel=rangePanel(c);
                text(panel,"5 星").performClick();
                text(panel,"应用并重排").performClick();
                steady(a);
                assertArrayEquals(new long[]{five},c.session.round.order().ids());
                panel=rangePanel(c);
                text(panel,"重置").performClick();
                text(panel,"应用并重排").performClick();
                steady(a);
                assertArrayEquals(new long[]{four,five},Arrays.stream(c.session.round.order().ids()).sorted().toArray());
                plainTitle(a);
            }
        }
    }

    @Test public void singleStackAndFavoritesAreEntryLocksEvenAfterReset()throws Exception{
        long first=grid.make(1,true),second=grid.make(2,true),third=grid.make(3,false);
        long stack=new StackRepository(f.db).group(List.of(first,second,third),null);
        f.db.setRating(first,5);
        grid.make(4,true);
        var q=new LibraryQuery();
        q.filter="favorites";
        try(var host=grid.openScope(q.stackPage(stack))){
            var a=host.get();
            steady(a);
            var c=a.controller;
            var panel=rangePanel(c);
            assertNotNull(text(panel,"单叠限定"));
            assertNotNull(text(panel,"收藏夹限定"));
            assertFalse(text(panel,"每张独立").isClickable());
            assertFalse(text(panel,"只看收藏").isClickable());
            text(panel,"5 星").performClick();
            text(panel,"应用并重排").performClick();
            steady(a);
            assertEquals(1,c.session.round.size());
            panel=rangePanel(c);
            text(panel,"重置").performClick();
            text(panel,"应用并重排").performClick();
            steady(a);
            assertEquals(new ShuffleSession.Options(true,0,true),c.session.round.options());
            assertArrayEquals(new long[]{first,second},Arrays.stream(c.session.round.order().ids()).sorted().toArray());
        }
    }

    @Test public void temporaryMembersCannotChangeParentEvenAtInlineLimit()throws Exception{
        var members=new ArrayList<Long>();
        for(int i=0;i<481;i++)members.add(f.media("large-"+i+".png").id);
        f.db.getWritableDatabase().execSQL("UPDATE media SET favorite=1 WHERE id<>"+members.get(480));
        new StackRepository(f.db).group(members,null);
        for(boolean favorites:List.of(true,false)){
            try(var host=grid.grid(favorites)){
                var a=host.get();
                var c=a.controller;
                var original=c.session.round;
                var card=c.pager.adapter.getItem(0);
                assertEquals(favorites?480:481,card.stackVisibleCount);
                c.toggleStack(card);
                steady(a);
                assertEquals(!favorites,c.child());
                plainTitle(a);
                if(c.child()){
                    assertFalse(a.findViewById(R.id.btnSearch).isShown());
                    assertTrue(a.findViewById(R.id.btnSelect).performClick());
                    var popup=ShadowPopupMenu.getLatestPopupMenu();
                    var menu=popup.getMenu();
                    for(int i=0;i<menu.size();i++)assertNotEquals("范围筛选",menu.getItem(i).getTitle());
                    popup.dismiss();
                    c.applyRange(new ShuffleSettings(ShuffleScope.NONE,new ShuffleSession.Options(false,1<<5,true)));
                    c.draw(original.options());
                    assertFalse(c.loading());
                }else{
                    var panel=rangePanel(c);
                    text(panel,"取消").performClick();
                }
                a.onBackPressed();
                steady(a);
                assertFalse(c.child());
                assertEquals(1,c.pager.totalItems());
                assertSame(original.order(),c.session.round.order());
            }
        }
    }
}
