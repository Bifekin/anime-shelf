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
    @Test public void recycledStackBadgeRefreshesItsStrokeAndMemberColor(){
        var badge=ThumbnailDecorations.stackBadge(new FrameLayout(c));
        var bg=(android.graphics.drawable.GradientDrawable)badge.getBackground();
        int[] colors={0xdb2544a0,0xe00e7490,0xdb2544a0,0xcc141b2d,0xcc141b2d};
        int[] strokes={0xc7bad4ff,0xd1a5f3fc,0xc7bad4ff,0xccff1122,0xcc44ff55};
        for(int i=0;i<colors.length;i++){
            int member=i==3?0xffff1122:i==4?0xff44ff55:0;
            ThumbnailDecorations.bindStackBadge(badge,Ui.dp(c,132),"4",i==2,i==1,member);
            assertSame(bg,badge.getBackground());
            assertEquals(colors[i],bg.getColor().getDefaultColor());
            Object state=bg.getConstantState();
            int width=org.robolectric.util.ReflectionHelpers.getField(state,"mStrokeWidth");
            android.content.res.ColorStateList stroke=org.robolectric.util.ReflectionHelpers.getField(state,"mStrokeColors");
            assertEquals(Ui.dp(c,1),width);
            assertEquals(strokes[i],stroke.getDefaultColor());
            assertEquals(i==2?0xffffe08c:i>2?member:0xffffffff,badge.getCurrentTextColor());
        }
    }

    @Test public void aTileBoundBeforeDeliveryReceivesTheDecodedThumbnail()throws Exception{
        ThumbnailLoader loader=ThumbnailLoader.get(c);
        Models.MediaItem item=read(a);
        int size=160;
        String key=ThumbnailLoader.key(item.uri,size,ThumbnailLoader.mediaVersion(item),false);
        java.io.File cached=new java.io.File(loader.disk,ThumbnailLoader.cacheName(item.uri,key));
        android.graphics.Bitmap sample=android.graphics.Bitmap.createBitmap(4,4,android.graphics.Bitmap.Config.ARGB_8888);
        try(java.io.OutputStream bytes=new java.io.FileOutputStream(cached)){
            assertTrue(sample.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bytes));
        }
        ImageView initial=new ImageView(c),late=new ImageView(c);
        initial.setTag(key);
        ThumbnailLoader.Request request=loader.new Request(key,item.uri,size);
        request.views.add(new java.lang.ref.WeakReference<>(initial));
        loader.requests.put(key,request);
        request.run();
        assertNotNull(loader.peek(item,size));
        loader.clearMemory();
        loader.load(item,late,size);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue(initial.getDrawable() instanceof android.graphics.drawable.BitmapDrawable);
        assertTrue(late.getDrawable() instanceof android.graphics.drawable.BitmapDrawable);
    }

    @Test public void invalidatingAnEditedVideoDropsOnlyItsCachedFirstFrames()throws Exception{
        ThumbnailLoader loader=ThumbnailLoader.get(c);
        loader.clearMemory();
        Models.MediaItem edited=new Models.MediaItem();
        edited.uri="content://states/video@draft";edited.video=true;edited.dateModified=456;edited.size=1000;
        Models.MediaItem other=new Models.MediaItem();
        other.uri="content://states/unrelated";other.video=true;
        android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(4,4,android.graphics.Bitmap.Config.ARGB_8888);
        loader.memory.put(ThumbnailLoader.key(edited.uri,160,edited.dateModified+":"+edited.size,true),bitmap);
        loader.memory.put(ThumbnailLoader.key(other.uri,160,other.dateModified+":"+other.size,true),bitmap);
        String cover=ThumbnailLoader.key(edited.uri,320,"",true);
        loader.memory.put(cover,bitmap);
        assertSame(bitmap,loader.peek(edited,160));

        ThumbnailLoader.invalidate(c,Collections.singleton(edited.uri));
        assertNull(loader.peek(edited,160));
        assertNull(loader.memory.get(cover));
        assertSame(bitmap,loader.peek(other,160));
    }
    @Test public void listCountUsesTheExistingFormalTagProjectionInBothPagingPaths(){
        db.addTagToMedia(a,"角色","MANUAL",1);
        db.addTagToMedia(a,"发色","MANUAL",1);
        assertEquals(2,read(a).tagCount);
        assertEquals(0,read(b).tagCount);
        assertEquals(2,db.windowMedia("media m"," WHERE m.id=?",new String[]{""+a}).get(0).tagCount);
        db.getWritableDatabase().delete("media_tags","media_id=?",new String[]{""+a});
        assertEquals(0,read(a).tagCount);
    }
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
