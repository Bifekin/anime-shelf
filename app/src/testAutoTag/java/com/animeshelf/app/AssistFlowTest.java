package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridView;
import android.widget.ListView;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34})
public class AssistFlowTest {
    private Context context;
    private AppDatabase db;
    private AssistStore store;
    private List<AssistRank.Feature> features;
    @Before public void reset()throws Exception{
        new ActivitySmokeTest().setup();
        context=RuntimeEnvironment.getApplication();db=AppDatabase.get(context);store=new AssistStore(db);
        AssistEngine.HARUKA.select(context);
        features=AssistRank.load(context);store.start("run","scope");
    }
    private Models.MediaItem picture(String name,String path,String... scores){
        Models.MediaItem m=new Models.MediaItem();m.name=name+".png";m.uri="content://test/"+m.name;
        m.relativePath=path;m.width=100;m.height=100;m.size=1024;m.dateModified=10;
        m=db.getMedia(db.upsertMedia(m));assertTrue(store.cache(m,name,AssistStore.pack(values(scores)),"run"));return m;
    }
    private byte[] values(String... scores){
        byte[] values=new byte[features.size()];
        for(String input:scores){
            String[] a=input.split("=");
            AssistRank.Feature f=features.stream().filter(x->x.key.equals(a[0])).findFirst().orElseThrow();
            values[f.id]=(byte)Integer.parseInt(a[1]);
        }
        return values;
    }
    private AssistRank.Result forImages(Models.MediaItem... m){return AssistRank.recommend(store,features,Arrays.asList(m),()->false);}
    private List<String> labels(List<AssistRank.Row> rows){List<String> names=new ArrayList<>();for(AssistRank.Row row:rows)names.add(row.title);return names;}
    private Set<Long> tags(Models.MediaItem m){return store.tagsFor(m.id,false);}
    @Test public void defaultIsBaseAndLargeAddsCandidatesWithoutOverwritingBase()throws Exception{
        context.getSharedPreferences("assist",0).edit().clear().commit();assertEquals(AssistEngine.HARUKA,AssistEngine.selected(context));
        Models.MediaItem image=picture("detail","Pictures/","blue_sky=240");
        AssistStore large=new AssistStore(db,AssistEngine.HARUKA_LARGE);
        assertNull(large.cachedScore(image.id));large.start("large",large.engine.request("selection:detail"));
        assertTrue(large.cache(image,"detail",AssistStore.pack(values("kimono=235","kantoku=82")),"large"));
        AssistRank.Result result=AssistRank.recommend(large,AssistRank.load(context,large.engine),List.of(image),()->false);
        assertEquals(List.of("和服"),labels(result.novel));assertEquals(List.of("kantoku"),labels(result.artists));
        assertEquals(List.of("蓝天"),labels(forImages(image).novel));assertTrue(tags(image).isEmpty());
        String spec=large.engine.request("selection:detail");assertEquals(AssistEngine.HARUKA_LARGE,AssistEngine.ofRequest(spec));
        assertEquals("selection:detail",AssistEngine.payload(spec));
    }
    @Test public void harukaAddsIndependentRatingAndArtistCandidatesWithoutChangingFormalTags()throws Exception{
        Models.MediaItem image=picture("haruka","Pictures/");
        AssistStore haruka=new AssistStore(db,AssistEngine.HARUKA);
        features=AssistRank.load(context,haruka.engine);
        String request=haruka.engine.request("selection:test");
        assertEquals(haruka.engine,AssistEngine.ofRequest(request));assertEquals("selection:test",AssistEngine.payload(request));
        haruka.start("haruka",request);
        assertTrue(haruka.cache(image,"digest",AssistStore.pack(values("blue_sky=230","hatsune_miku=241","kantoku=82",
                "rating_e=195","rating_q=190","rating_g=10","rating_s=8")),"haruka"));
        AssistRank.Result result=AssistRank.recommend(haruka,features,List.of(image),()->false);
        assertEquals(List.of("蓝天"),labels(result.novel));assertEquals(List.of("初音未来"),labels(result.characters));
        assertEquals(List.of("kantoku"),labels(result.artists));assertEquals(List.of("R16","R18"),labels(result.ratings));
        assertTrue(tags(image).isEmpty());assertEquals(0,db.getMedia(image.id).rating);
        haruka.engine.select(context);assertEquals(AssistEngine.HARUKA,AssistEngine.selected(context));
    }
    @Test public void disjointBatchesFindUnseenTagsAndNeverUseRatingOrCharacterAsTag()throws Exception{
        long sky=db.createTag("蓝天");
        Models.MediaItem a=picture("a","Pictures/Day/","blue_sky=244","twintails=230");
        Models.MediaItem b=picture("b","Pictures/Night/","night=232","short_hair=230","kimono=242","rating_e=228");
        assertEquals(List.of("蓝天"),labels(forImages(a).known));assertEquals(List.of("双马尾"),labels(forImages(a).novel));
        assertEquals(1,store.apply(List.of(new AssistStore.Confirmation(sky,null,"蓝天",List.of(a)))));
        AssistRank.Result two=forImages(b);
        assertTrue(two.known.isEmpty());assertEquals(List.of("短发","和服","夜景"),labels(two.novel));
        assertEquals(List.of("R18"),labels(two.ratings));assertEquals(Set.of(b.id),two.ratings.get(0).scores.keySet());assertTrue(tags(b).isEmpty());
    }
    @Test public void confirmOnlySelectedAndUndoLeavesOriginalOrReaddedRelations()throws Exception{
        Models.MediaItem a=picture("a","Pictures/","twintails=242"),b=picture("b","Pictures/","twintails=242");
        Models.MediaItem c=picture("c","Pictures/","twintails=242"),d=picture("d","Pictures/","twintails=242");
        long tag=db.createTag("双马尾"),other=db.createTag("手工标签");
        db.addTagToMedia(a.id,tag,"MANUAL",1);db.addTagToMedia(b.id,other,"MANUAL",1);
        assertEquals(2,store.apply(List.of(new AssistStore.Confirmation(tag,null,"双马尾",List.of(a,b,d)))));
        assertEquals(Set.of(tag,other),tags(b));assertTrue(tags(c).isEmpty());
        try(Cursor q=store.db().rawQuery("SELECT status FROM sidecar_jobs WHERE media_id=?",new String[]{""+b.id})){
            assertTrue(q.moveToFirst());assertEquals("PENDING",q.getString(0));
        }
        db.removeTagFromMedia(d.id,tag);db.addTagToMedia(d.id,tag,"MANUAL",1);
        assertEquals(1,store.undo());assertEquals(Set.of(tag),tags(a));assertEquals(Set.of(other),tags(b));
        assertTrue(tags(c).isEmpty());assertEquals(Set.of(tag),tags(d));
    }
    @Test public void unknownDoesNotBecomeNegativeAndExclusionCanBeReversed()throws Exception{
        Models.MediaItem a=picture("a","Pictures/","kimono=245");
        assertEquals(List.of("和服"),labels(forImages(a).novel));
        assertEquals(List.of("和服"),labels(forImages(a).novel));
        store.reject("kimono",0,List.of(a),false);assertTrue(forImages(a).novel.isEmpty());
        long custom=db.createTag("传统服饰");store.map("kimono",custom);assertTrue(forImages(a).known.isEmpty());
        store.reject("kimono",0,List.of(a),true);assertEquals(List.of("传统服饰"),labels(forImages(a).known));
        store.reject(null,custom,List.of(a),false);assertTrue(forImages(a).known.isEmpty());
        assertEquals(0,store.apply(List.of(new AssistStore.Confirmation(custom,null,"传统服饰",List.of(a)))));
        store.reject(null,custom,List.of(a),true);assertEquals(List.of("传统服饰"),labels(forImages(a).known));
    }
    @Test public void globalIgnoresSurviveReopenAndApplyAcrossModelsWithoutClearingScores()throws Exception{
        Models.MediaItem a=picture("a","Pictures/","kimono=248","hatsune_miku=250","blue_sky=245");
        Models.MediaItem b=picture("b","Pictures/","kimono=247","hatsune_miku=248","blue_sky=240");
        long sky=db.createTag("蓝天");db.addTagToMedia(a.id,sky,"MANUAL",1);
        AssistStore.Ignore kimono=new AssistStore.Ignore(0,"kimono","和服"),miku=new AssistStore.Ignore(0,"character:hatsune_miku","初音未来"),
                skyRule=new AssistStore.Ignore(sky,null,"蓝天");
        store.ignore(kimono,true);store.ignore(miku,true);store.ignore(skyRule,true);
        long custom=db.createTag("传统服饰");store.map("kimono",custom);
        assertTrue(db.renameTag(sky,"晴空"));db.close();
        AssistRank.Result wd=forImages(a,b);assertEquals(2,wd.indexed);
        assertTrue(wd.novel.isEmpty());assertTrue(wd.known.isEmpty());assertTrue(wd.characters.isEmpty());
        assertEquals(Set.of(sky),tags(a));assertTrue(store.featureRejections(a.id).isEmpty());
        assertTrue(store.ignores().stream().anyMatch(r->r.tag()==sky&&r.label().equals("晴空")));
        assertEquals(Set.of(a.id,b.id),AssistRank.backfill(store,features,new LibraryQuery(),custom,List.of(),Set.of(),()->false).scores().keySet());

        AssistStore pixai=new AssistStore(db,AssistEngine.PIXAI);List<AssistRank.Feature> wdFeatures=features;
        features=AssistRank.load(context,AssistEngine.PIXAI);pixai.start("pixai",AssistEngine.PIXAI.request("selection:test"));
        assertTrue(pixai.cache(b,"b",AssistStore.pack(values("kimono=248","hatsune_miku=249","kantoku=240","wlop=210")),"pixai"));
        AssistStore.Ignore kantoku=new AssistStore.Ignore(0,"artist:kantoku","kantoku");pixai.ignore(kantoku,true);
        AssistRank.Result pix=AssistRank.recommend(pixai,features,List.of(b),()->false);
        assertEquals(1,pix.indexed);assertTrue(pix.known.isEmpty());assertTrue(pix.characters.isEmpty());assertTrue(pix.artists.isEmpty());
        pixai.ignore(kantoku,false);assertEquals(List.of("kantoku"),labels(AssistRank.recommend(pixai,features,List.of(b),()->false).artists));
        store.ignore(kimono,false);store.ignore(miku,false);store.ignore(skyRule,false);features=wdFeatures;
        assertEquals(Set.of("传统服饰","晴空"),new HashSet<>(labels(forImages(a,b).known)));
        assertEquals(List.of("初音未来"),labels(forImages(a,b).characters));
        assertTrue(store.missing(new LibraryQuery(),0,Long.MAX_VALUE).isEmpty());
    }
    @Test public void previewOpensOnlyMatchedPhotosWithoutSelectingOrTagging()throws Exception{
        Models.MediaItem a=picture("match","Pictures/","twintails=248"),b=picture("other","Pictures/","kimono=248");
        Intent intent=new Intent(context,AssistActivity.class).putExtra("selection",SelectionStore.save(context,List.of(a.id,b.id)));
        try(var controller=org.robolectric.Robolectric.buildActivity(AssistActivity.class,intent).setup()){
            ActivitySmokeTest.drain();AssistActivity screen=controller.get();
            ListView rows=child(screen.findViewById(android.R.id.content),ListView.class);clickRow(rows,"发现新特征");clickRow(rows,"双马尾");
            AlertDialog actions=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            clickRow(actions.getListView(),"预览");
            AlertDialog dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            GridView matches=child(dialog.getWindow().getDecorView(),GridView.class);
            assertEquals(1,matches.getAdapter().getCount());assertEquals(a.id,matches.getAdapter().getItemId(0));
            assertEquals(View.GONE,dialog.getButton(AlertDialog.BUTTON_POSITIVE).getVisibility());
            matches.performItemClick(null,0,a.id);
            Intent viewer=org.robolectric.Shadows.shadowOf(screen).getNextStartedActivity();
            assertEquals(ViewerActivity.class.getName(),viewer.getComponent().getClassName());assertTrue(viewer.getBooleanExtra("readOnlyReview",false));
            assertEquals(List.of(a.id),SelectionStore.read(context,viewer.getStringExtra("selection")));
            assertTrue(tags(a).isEmpty());assertTrue(tags(b).isEmpty());
            assertTrue(store.ignores().isEmpty());assertTrue(store.featureRejections(a.id).isEmpty());
        }
    }
    private static <T extends View> T child(View root,Class<T> type){
        if(type.isInstance(root))return type.cast(root);
        if(root instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){T found=child(group.getChildAt(i),type);if(found!=null)return found;}
        return null;
    }
    private static void clickRow(ListView list,String prefix){
        for(int i=0;i<list.getAdapter().getCount();i++)if(list.getAdapter().getItem(i).toString().contains(prefix)){
            assertTrue(list.performItemClick(null,i,list.getAdapter().getItemId(i)));return;
        }
        fail("No row for "+prefix);
    }
    @Test public void oldIndexSupportsNewMappingAndPauseOnlyLeavesMissingOrChanged()throws Exception{
        Models.MediaItem a=picture("a","Pictures/A/","kimono=245"),b=picture("b","Pictures/B/","kimono=233");
        long custom=db.createTag("新建传统服饰");store.map("kimono",custom);
        LibraryQuery all=new LibraryQuery(),folder=new LibraryQuery();folder.mode="folder";folder.folder="primary|Pictures/A";
        assertEquals(Set.of(a.id,b.id),AssistRank.backfill(store,features,all,custom,List.of(),Set.of(),()->false).scores().keySet());
        assertEquals(Set.of(a.id),AssistRank.backfill(store,features,folder,custom,List.of(),Set.of(),()->false).scores().keySet());
        long byExample=db.createTag("只按示例");
        assertEquals(Set.of(b.id),AssistRank.backfill(store,features,all,byExample,List.of(a.id),Set.of(),()->false).scores().keySet());
        long album=db.createAlbum("示例相册",null,false,null);
        store.db().execSQL("INSERT INTO album_items(album_id,media_id) VALUES(?,?)",new Object[]{album,b.id});
        LibraryQuery albums=new LibraryQuery();albums.mode="album";albums.id=album;
        assertEquals(Set.of(b.id),AssistRank.backfill(store,features,albums,custom,List.of(),Set.of(),()->false).scores().keySet());
        store.pause();assertFalse(store.cache(a,"late",AssistStore.pack(values("kimono=1")),"run"));
        store.finish("run","PAUSED","paused");store.start("resume","scope");
        assertTrue(store.missing(all,0,Long.MAX_VALUE).isEmpty());
        store.db().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{a.id});
        assertNull(store.score(a.id));assertNotNull(store.score(b.id));assertEquals(a.id,store.missing(all,0,Long.MAX_VALUE).get(0).id);
        assertTrue(store.cache(db.getMedia(a.id),"edited",AssistStore.pack(values("night=245")),"resume"));
        assertEquals(Set.of(b.id),AssistRank.backfill(store,features,all,custom,List.of(),Set.of(),()->false).scores().keySet());
    }
    @Test public void jkUsesOnlyConfirmedExamplesAndExplicitNegatives()throws Exception{
        long jk=db.createTag("JK");
        Models.MediaItem p1=picture("p1","Pictures/","serafuku=250","pleated_skirt=250","sailor_collar=200");
        Models.MediaItem p2=picture("p2","Pictures/","serafuku=240","pleated_skirt=230","bow=188");
        Models.MediaItem positive=picture("positive","Pictures/","serafuku=250","pleated_skirt=245","sailor_collar=180","bow=170");
        Models.MediaItem negative=picture("negative","Pictures/","school_uniform=255","serafuku=243","blazer=230","necktie=228");
        Models.MediaItem rejected=picture("rejected","Pictures/","serafuku=250","pleated_skirt=245","sailor_collar=180","bow=170");
        assertTrue(forImages(positive,negative).known.isEmpty());
        db.addTagToMedia(p1.id,jk,"MANUAL",1);db.addTagToMedia(p2.id,jk,"MANUAL",1);
        AssistRank.Row rec=forImages(positive,negative).known.stream().filter(r->r.tag==jk).findFirst().orElseThrow();
        assertEquals(Set.of(positive.id),rec.scores.keySet());
        store.reject(null,jk,List.of(rejected),false);assertTrue(forImages(positive).known.isEmpty());
        store.reject(null,jk,List.of(rejected),true);assertEquals(List.of("JK"),labels(forImages(positive).known));
    }
    @Test public void roleCandidatesStaySeparateAndCanBeConfirmedForOnlyOneImage()throws Exception{
        long role=db.createTag("初音未来");
        Models.MediaItem a=picture("first","Pictures/","hatsune_miku=244","hakurei_reimu=231","character_name=254","artist_name=253");
        Models.MediaItem b=picture("second","Pictures/","hatsune_miku=243","hakurei_reimu=80");
        AssistRank.Result result=forImages(a,b);
        assertTrue(result.known.isEmpty());assertTrue(result.novel.isEmpty());
        assertEquals(List.of("博丽灵梦","初音未来"),labels(result.characters));
        assertEquals(Set.of(a.id),result.characters.get(0).scores.keySet());
        assertEquals(Set.of(a.id,b.id),result.characters.get(1).scores.keySet());
        assertEquals(2,store.apply(List.of(new AssistStore.Confirmation(role,"character:hatsune_miku","初音未来",List.of(b)),
                new AssistStore.Confirmation(0,"character:hakurei_reimu","博丽灵梦",List.of(a)))));
        long newRole=store.mappings().get("character:hakurei_reimu");
        assertTrue(AssistRank.characterTags(store).contains(newRole));
        assertEquals(Set.of(newRole),tags(a));assertEquals(Set.of(role),tags(b));
        assertEquals(2,store.undo());assertTrue(tags(a).isEmpty());assertTrue(tags(b).isEmpty());
        store.reject("character:hakurei_reimu",0,List.of(a),false);
        assertEquals(List.of("初音未来"),labels(forImages(a,b).characters));
        store.reject("character:hakurei_reimu",0,List.of(a),true);
        assertEquals(List.of("博丽灵梦","初音未来"),labels(forImages(a,b).characters));
        assertEquals(Set.of(a.id,b.id),AssistRank.backfill(store,features,new LibraryQuery(),role,List.of(),Set.of(),()->false).scores().keySet());
    }
    @Test public void artistCandidatesRequireAConfidentLeadAndRespectReview()throws Exception{
        Models.MediaItem a=picture("a","Pictures/","artist_name=255"),b=picture("b","Pictures/"),
                weak=picture("weak","Pictures/"),tie=picture("tie","Pictures/"),manual=picture("manual","Pictures/");
        assertTrue(forImages(a).artists.isEmpty());
        long sky=db.createTag("蓝天"),original=db.createTag("原画师"),author=db.createTag("画师：kantoku");
        TagGroups groups=new TagGroups(db);groups.add(groups.create("画师"),original);
        db.addTagToMedia(a.id,sky,"MANUAL",1);db.addTagToMedia(manual.id,original,"MANUAL",1);
        AssistStore pixai=new AssistStore(db,AssistEngine.PIXAI);features=AssistRank.load(context,AssistEngine.PIXAI);
        pixai.start("artist",AssistEngine.PIXAI.request("selection:test"));
        assertTrue(pixai.cache(a,"a",AssistStore.pack(values("kantoku=220","wlop=177","hakurei_reimu=240","blue_sky=254")),"artist"));
        assertTrue(pixai.cache(b,"b",AssistStore.pack(values("kantoku=150","wlop=90")),"artist"));
        assertTrue(pixai.cache(weak,"weak",AssistStore.pack(values("kantoku=37")),"artist"));
        assertTrue(pixai.cache(tie,"tie",AssistStore.pack(values("kantoku=200","wlop=190")),"artist"));
        assertTrue(pixai.cache(manual,"manual",AssistStore.pack(values("kantoku=220")),"artist"));
        List<Models.MediaItem> batch=List.of(a,b,weak,tie,manual);
        AssistRank.Result result=AssistRank.recommend(pixai,features,batch,()->false);
        assertEquals(List.of("博丽灵梦"),labels(result.characters));assertTrue(result.novel.isEmpty());
        assertEquals(1,result.artists.size());AssistRank.Row candidate=result.artists.get(0);
        assertEquals(author,candidate.tag);assertEquals("artist:kantoku",candidate.feature.key());assertEquals(Set.of(a.id,b.id),candidate.scores.keySet());
        pixai.reject(candidate.feature.key(),0,List.of(b),false);
        assertEquals(Set.of(a.id),AssistRank.recommend(pixai,features,batch,()->false).artists.get(0).scores.keySet());
        assertEquals(Set.of(a.id),AssistRank.backfill(pixai,features,new LibraryQuery(),author,List.of(),Set.of(),()->false).scores().keySet());
        pixai.reject(candidate.feature.key(),0,List.of(b),true);
        assertEquals(Set.of(a.id,b.id),AssistRank.backfill(pixai,features,new LibraryQuery(),author,List.of(),Set.of(),()->false).scores().keySet());
        assertEquals(1,pixai.apply(List.of(new AssistStore.Confirmation(author,candidate.feature.key(),candidate.title,List.of(a,manual)))));
        assertEquals(Set.of(sky,author),tags(a));assertTrue(tags(b).isEmpty());assertEquals(Set.of(original),tags(manual));
        assertEquals(1,pixai.undo());assertEquals(Set.of(sky),tags(a));assertEquals(Set.of(original),tags(manual));
        AutoTagStore index=new AutoTagStore(db);
        assertEquals(1,index.apply(author,List.of(b,manual),true));
        assertEquals(Set.of(original),tags(manual));assertEquals(Set.of(author),tags(b));
        assertEquals(1,index.undo(author,index.lastBatch(author)));assertTrue(tags(b).isEmpty());
        assertTrue(pixai.cache(b,"b",AssistStore.pack(values("wlop=190")),"artist"));
        AssistRank.Row novel=AssistRank.recommend(pixai,features,List.of(b),()->false).artists.get(0);
        assertEquals(0,novel.tag);assertEquals(1,pixai.apply(List.of(new AssistStore.Confirmation(0,novel.feature.key(),"WLOP",List.of(b)))));
        long wlop=pixai.mappings().get("artist:wlop");
        assertTrue(AssistRank.artistTags(pixai,TagDraft.load(db,List.of())).contains(wlop));assertEquals(Set.of(wlop),tags(b));
    }
    @Test public void modelSwitchKeepsBothCachesAndConfirmedRating()throws Exception{
        Models.MediaItem a=picture("image","Pictures/","hatsune_miku=244","rating_e=240");
        assertEquals(1,store.apply(List.of(new AssistStore.Confirmation(0,"rating:R18","R18",List.of(a)))));
        long rating=AssistRank.ratingTag(TagDraft.load(db,List.of()),"R18");
        AssistStore pixai=new AssistStore(db,AssistEngine.PIXAI);
        List<AssistRank.Feature> original=features;
        features=AssistRank.load(context,AssistEngine.PIXAI);
        assertNull(pixai.score(a.id));assertEquals(Set.of(rating),tags(a));
        String request=AssistEngine.PIXAI.request("selection:test");
        assertEquals("selection:test",AssistEngine.payload(request));assertEquals(AssistEngine.PIXAI,AssistEngine.ofRequest(request));
        pixai.start("pixai",request);
        assertTrue(pixai.cache(a,"image",AssistStore.pack(values("hakurei_reimu=240","rating:q=250")),"pixai"));
        AssistRank.Result switched=AssistRank.recommend(pixai,features,List.of(a),()->false);
        assertEquals(List.of("博丽灵梦"),labels(switched.characters));assertEquals(List.of("R16"),labels(switched.ratings));
        features=original;assertEquals(List.of("初音未来"),labels(forImages(a).characters));
        assertNotNull(store.digest("image"));assertNotNull(pixai.digest("image"));
        assertEquals(Set.of(rating),tags(a));
    }
    @Test public void ratingGroupsApplyOnlyCheckedImagesAndUndoPreservesExistingTags()throws Exception{
        Models.MediaItem a=picture("first","Pictures/","rating_e=244","rating_q=240"),b=picture("second","Pictures/","rating_e=233"),
                c=picture("third","Pictures/","rating_q=225"),known=picture("fourth","Pictures/","rating_e=240"),
                unknown=picture("fifth","Pictures/","rating_g=254","rating_q=100");
        long r16=db.createTag("r-16"),manual=db.createTag("收藏标签");
        db.addTagToMedia(known.id,r16,"MANUAL",1);db.addTagToMedia(a.id,manual,"MANUAL",1);
        AssistRank.Result found=forImages(a,b,c,known,unknown);
        assertEquals(List.of("R16","R18"),labels(found.ratings));assertTrue(found.novel.isEmpty());assertTrue(found.known.isEmpty());
        assertEquals(Set.of(a.id,c.id),found.ratings.get(0).scores.keySet());assertEquals(Set.of(a.id,b.id,known.id),found.ratings.get(1).scores.keySet());
        store.reject("rating:R18",0,List.of(a),false);
        AssistRank.Result rejected=forImages(a,b);assertEquals(Set.of(a.id),rejected.ratings.get(0).scores.keySet());assertEquals(Set.of(b.id),rejected.ratings.get(1).scores.keySet());
        store.reject("rating:R18",0,List.of(a),true);
        AssistStore.Ignore rule=new AssistStore.Ignore(0,"rating:R18","R18");store.ignore(rule,true);assertEquals(List.of("R16"),labels(forImages(a,b,c).ratings));store.ignore(rule,false);
        assertEquals(4,store.apply(List.of(new AssistStore.Confirmation(0,"rating:R18","R18",List.of(a,known)),
                new AssistStore.Confirmation(r16,"rating:R16","R16",List.of(c,a)))));
        long r18=AssistRank.ratingTag(TagDraft.load(db,List.of()),"R18");
        assertEquals(Set.of(manual,r16,r18),tags(a));assertTrue(tags(b).isEmpty());assertEquals(Set.of(r16),tags(c));
        assertEquals(Set.of(r16,r18),tags(known));assertTrue(tags(unknown).isEmpty());
        TagGroups groups=new TagGroups(db);assertEquals(Set.of(r16,r18),new HashSet<>(groups.shortcuts(groups.create("分级"))));
        try(Cursor q=store.db().rawQuery("SELECT status FROM sidecar_jobs WHERE media_id=?",new String[]{""+c.id})){
            assertTrue(q.moveToFirst());assertEquals("PENDING",q.getString(0));
        }
        assertEquals(4,store.undo());assertEquals(Set.of(manual),tags(a));assertTrue(tags(c).isEmpty());assertEquals(Set.of(r16),tags(known));
    }
    @Test public void ratingCandidateCanBeConfirmedAsABatchFromTheRecommendationScreen()throws Exception{
        Models.MediaItem a=picture("a","Pictures/","rating_e=248"),b=picture("b","Pictures/","rating_e=244"),
                c=picture("c","Pictures/","rating_q=240");
        Intent intent=new Intent(context,AssistActivity.class).putExtra("selection",SelectionStore.save(context,List.of(a.id,b.id,c.id)));
        try(var controller=org.robolectric.Robolectric.buildActivity(AssistActivity.class,intent).setup()){
            ActivitySmokeTest.drain();AssistActivity screen=controller.get();View root=screen.findViewById(android.R.id.content);
            ListView rows=child(root,ListView.class);clickRow(rows,"分级候选");clickRow(rows,"R18 · 推荐 2/3 张");
            AlertDialog actions=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();clickRow(actions.getListView(),"核对并加入本批");
            ActivitySmokeTest.drain();AlertDialog grid=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            GridView matches=child(grid.getWindow().getDecorView(),GridView.class);assertEquals(2,matches.getAdapter().getCount());
            matches.performItemClick(null,1,b.id);grid.getButton(AlertDialog.BUTTON_POSITIVE).performClick();ActivitySmokeTest.drain();
            assertTrue(tags(a).isEmpty());assertTrue(tags(b).isEmpty());
            ActivitySmokeTest.text(root,"应用已确认标签 · 1 项").performClick();
            AlertDialog apply=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("应用 1 项标签？",org.robolectric.Shadows.shadowOf(apply).getTitle());
            apply.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            ActivitySmokeTest.drain();long r18=AssistRank.ratingTag(TagDraft.load(db,List.of()),"R18");
            assertTrue("Batch confirmation creates a formal R18 tag",r18>0);assertEquals(Set.of(r18),tags(a));assertTrue(tags(b).isEmpty());assertTrue(tags(c).isEmpty());
        }
    }
    @Test public void upgradeMigratesOnlyCurrentConfirmedRatingsWithoutReplacingManualTags(){
        Models.MediaItem a=picture("one","Pictures/","rating_e=244"),b=picture("changed","Pictures/","rating_e=230"),
                c=picture("manual","Pictures/","rating_e=230"),d=picture("old","Pictures/","rating_q=234");
        long manual=db.createTag("R16");db.addTagToMedia(c.id,manual,"MANUAL",1);
        store.db().execSQL("CREATE TABLE assist_media_rating(media_id INTEGER PRIMARY KEY,uri TEXT,bytes INTEGER,modified INTEGER,width INTEGER,height INTEGER,rating TEXT)");
        store.db().execSQL("INSERT INTO assist_media_rating SELECT media_id,uri,bytes,modified,width,height,'R18' FROM assist_haruka_scores WHERE media_id IN(?,?,?)",new Object[]{a.id,b.id,c.id});
        store.db().execSQL("UPDATE media SET date_modified=date_modified+1 WHERE id=?",new Object[]{b.id});
        store.db().execSQL("CREATE TABLE assist_scores AS SELECT * FROM assist_haruka_scores");
        store.db().execSQL("CREATE TABLE assist_rating(media_id INTEGER PRIMARY KEY,rating TEXT)");
        store.db().execSQL("INSERT INTO assist_rating VALUES(?,'R16')",new Object[]{d.id});
        db.close();
        long r18=AssistRank.ratingTag(TagDraft.load(db,List.of()),"R18");
        assertTrue(r18>0);assertEquals(Set.of(r18),tags(a));assertTrue(tags(b).isEmpty());assertEquals(Set.of(manual,r18),tags(c));assertEquals(Set.of(manual),tags(d));
        db.close();assertEquals(Set.of(r18),tags(a));assertNotNull(store.score(a.id));
    }
}
