package com.animeshelf.app;
import android.app.Activity;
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
@RunWith(RobolectricTestRunner.class) @Config(sdk=34) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class ThumbnailStatesTest {
    Context c;AppDatabase db;long a,b;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);Models.MediaItem m=new Models.MediaItem();m.name="tagged.jpg";m.uri="content://states/1";a=db.upsertMedia(m);m=new Models.MediaItem();m.name="plain.jpg";m.uri="content://states/2";b=db.upsertMedia(m);}
    Models.MediaItem read(long id){return db.rawMedia("SELECT * FROM media WHERE id=?",new String[]{""+id}).get(0);}
    @Test public void tagsAndUnsavedChangesAreIndependentAndClearOnSave(){
        assertFalse(read(a).hasTags);assertFalse(read(a).metadataPending);long tag=db.createTag("角色");db.addTagToMedia(a,tag,"MANUAL",1);assertTrue(read(a).hasTags);assertTrue(read(a).metadataPending);db.getWritableDatabase().execSQL("UPDATE sidecar_jobs SET status='SAVED'");assertTrue(read(a).hasTags);assertFalse(read(a).metadataPending);db.setRating(b,4);assertFalse(read(b).hasTags);assertTrue(read(b).metadataPending);db.getWritableDatabase().delete("media_tags","media_id=?",new String[]{""+a});assertFalse(read(a).hasTags);assertTrue(read(a).metadataPending);
    }
    @Test public void recycledThumbnailNeverKeepsThePreviousStateBadges(){
        db.addTagToMedia(a,"角色","MANUAL",1);try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){MediaAdapter adapter=new MediaAdapter(host.get());adapter.setItems(Arrays.asList(read(a),read(b)));GridView grid=new GridView(host.get());View row=adapter.getView(0,null,grid);assertEquals(View.VISIBLE,row.findViewById(R.id.badgeTags).getVisibility());assertEquals(View.VISIBLE,row.findViewById(R.id.badgeMetadataPending).getVisibility());assertSame(row,adapter.getView(1,row,grid));assertEquals(View.GONE,row.findViewById(R.id.badgeTags).getVisibility());assertEquals(View.GONE,row.findViewById(R.id.badgeMetadataPending).getVisibility());}
    }
    @Test public void ratingUsesStarsAndFavoriteSharesTheTopLeftStatusRow(){
        db.setRating(a,4);db.setFavorite(a,true);try(ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup()){MediaAdapter adapter=new MediaAdapter(host.get());adapter.setItems(Collections.singletonList(read(a)));View row=adapter.getView(0,null,new GridView(host.get()));assertEquals("★★★★",((TextView)row.findViewById(R.id.badgeRating)).getText().toString());assertEquals(row.findViewById(R.id.badgeStateRow),row.findViewById(R.id.badgeFav).getParent());assertEquals(View.VISIBLE,row.findViewById(R.id.badgeFav).getVisibility());}
    }
}
