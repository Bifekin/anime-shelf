package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.TextView;

import com.animeshelf.app.grid.MediaRecyclerAdapter;
import com.animeshelf.app.grid.MediaRecyclerView;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenRepository;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThemeBrowseTest {
    private Context app;

    @Before public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        app=RuntimeEnvironment.getApplication();
        app.getSharedPreferences("display",0).edit().clear().commit();
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
        Bitmap source=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.RED);
        File file=new File(app.getCacheDir(),"browse-wall.png");
        try(FileOutputStream out=new FileOutputStream(file)){
            assertTrue(source.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        source.recycle();
        var spec=ThemeSpec.defaults();
        spec.background=ThemeImages.importImage(app,Uri.fromFile(file));
        spec.enabled=true;
        spec.mask=0;
        spec.blur=0;
        spec.opacity=37;
        spec.save(app);
    }

    @After public void cleanup() throws Exception {
        if(HiddenPrefs.showHiddenInApp())HiddenRepository.toggleInAppVisibility();
        drain();
        ThemeSpec.defaults().save(app);
        ThemeImages.trim();
    }

    private static void drain() throws Exception {
        for(int i=0;i<2;i++){
            ThemeSurface.worker.submit(()->{}).get(20,TimeUnit.SECONDS);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private static ViewGroup page(Activity activity) throws Exception {
        GalleryInteractionTest.layout(activity.getWindow().getDecorView(),360,800);
        drain();
        ViewGroup content=activity.findViewById(android.R.id.content);
        return (ViewGroup)content.getChildAt(0);
    }

    // Test the root layer itself. The grid, IME and photos can legitimately cover this pixel.
    private static int center(View view){
        Drawable d=view.getBackground();
        if(d==null)return Color.TRANSPARENT;
        Bitmap target=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        d.setBounds(0,0,target.getWidth(),target.getHeight());
        d.draw(new Canvas(target));
        int color=target.getPixel(target.getWidth()/2,target.getHeight()/2);
        target.recycle();
        return color;
    }

    private static boolean redWallpaper(View view){
        // The private master can be stored as JPEG.
        int pixel=center(view);
        return Color.red(pixel)>245 && Color.green(pixel)<10 && Color.blue(pixel)<10;
    }

    private void allowAll() throws Exception {
        var spec=ThemeSpec.load(app);
        spec.allPages=true;
        spec.save(app);
    }

    @Test public void masonrySmartAlbumUsesWallpaperButHiddenGalleryRetainsPlainLayout() throws Exception {
        new MediaPresentation("masonry",3,true,true,2,false).save(app);
        for (boolean hidden : new boolean[]{false,true}) {
            var query=new LibraryQuery();
            if(hidden)query.filter="hidden";
            else query.mode="smart";
            var intent=new Intent(app,GalleryActivity.class).putExtra("query",query.json());
            try (var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
                assertEquals(!hidden,redWallpaper(page(host.get())));
                MediaRecyclerView grid=host.get().findViewById(R.id.grid);
                assertEquals(!hidden,grid.isMasonry());
                assertEquals("masonry",MediaPresentation.read(app).layout());
            }
        }
    }

    @Test public void smartAlbumViewingAndRuleEditingHaveDifferentDefaults() throws Exception {
        LibraryQuery query=new LibraryQuery();
        query.mode="smart";
        Intent intent=new Intent(app,GalleryActivity.class).putExtra("query",query.json());
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            assertTrue(redWallpaper(page(host.get())));
        }
        ThemeImages.trim();
        long decodes=ThemeImages.decodeCount;
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            assertFalse(redWallpaper(page(host.get())));
            assertNull(host.get().pageArt);
            assertEquals(decodes,ThemeImages.decodeCount);
        }
    }

    @Test public void galleryUsesTheActualOperationAndKeepsSearchResultsBrowsable() throws Exception {
        for(String mode:new String[]{"modelRecommendations","similarImages","duplicates","filter","globalSearch","stack"}){
            LibraryQuery query=new LibraryQuery();
            query.mode=mode;
            boolean search=mode.equals("globalSearch");
            if(mode.equals("filter")||search)query.filter="pending";
            Intent intent=new Intent(app,GalleryActivity.class).putExtra("query",query.json())
                    .putExtra("searchManage",search);
            try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
                assertEquals(mode,search||mode.equals("stack"),redWallpaper(page(host.get())));
            }
        }
    }

    @Test public void keyboardInsetsPreserveTheSearchWallpaperAndStatusStrip() throws Exception {
        try(var host=Robolectric.buildActivity(GlobalSearchActivity.class).setup()){
            ViewGroup page=page(host.get());
            Drawable background=page.getBackground();
            assertTrue(background instanceof Ui.SystemBarBackground);
            assertTrue(redWallpaper(page));
            for(int keyboard:new int[]{270,0,330,0}){
                page.dispatchApplyWindowInsets(new WindowInsets.Builder()
                        .setInsets(WindowInsets.Type.statusBars(),Insets.of(0,28,0,0))
                        .setInsets(WindowInsets.Type.ime(),Insets.of(0,0,0,keyboard)).build());
                drain();
                assertSame(background,page.getBackground());
                assertTrue(((Ui.SystemBarBackground)background).height>0);
                assertTrue(redWallpaper(page));
            }
        }
    }

    @Test public void sharedHeaderReflectsItsWindowAndDedicatedHiddenQueryNeverDecorates() throws Exception {
        MediaGroupHeader header;
        try(var host=Robolectric.buildActivity(GalleryActivity.class).setup()){
            ViewGroup page=page(host.get());
            assertTrue(redWallpaper(page));
            MediaRecyclerView grid=host.get().findViewById(R.id.grid);
            header=((MediaRecyclerAdapter.HeaderHolder)grid.recyclerAdapter()
                    .onCreateViewHolder(grid,MediaRecyclerAdapter.TYPE_HEADER)).header;
            assertNotSame(host.get(),header.getContext());
            page.addView(header,new ViewGroup.LayoutParams(-1,34));
            GalleryInteractionTest.layout(header,360,34);
            drain();
            assertEquals(Math.round(255*.37f),Color.alpha(center(header)));
            page.removeView(header);
        }
        ThemeSpec changed=ThemeSpec.load(app);
        changed.accent="rose";
        changed.save(app);
        LibraryQuery hidden=new LibraryQuery();
        hidden.filter="hidden";
        Intent intent=new Intent(app,GalleryActivity.class).putExtra("query",hidden.json());
        assertFalse(HiddenPrefs.showHiddenInApp());
        try(var host=Robolectric.buildActivity(GalleryActivity.class,intent).setup()){
            ViewGroup page=page(host.get());
            page.addView(header,new ViewGroup.LayoutParams(-1,34));
            GalleryInteractionTest.layout(header,360,34);
            drain();
            assertTrue(host.get().themeArtRestricted());
            assertFalse(redWallpaper(page));
            assertEquals(GalleryPalette.toolbar(host.get()),center(header));
        }
    }

    @Test public void smartEditorOnlyTintsThePanelAndRestoresItForHiddenMode() throws Exception {
        allowAll();
        try(var host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity editor=host.get();
            ViewGroup page=page(editor);
            assertTrue(redWallpaper(page));
            assertEquals(Math.round(255*.37f),Color.alpha(center(editor.body)));
            assertEquals(1f,editor.name.getAlpha(),0f);
            HiddenRepository.toggleInAppVisibility();
            assertFalse(redWallpaper(page));
            assertEquals(255,Color.alpha(center(editor.body)));
        }
    }

    @Test public void tagEditorRetainsSelectionColorsWhenReusingAWallpaperRow() throws Exception {
        TagDraftTest fixture=new TagDraftTest();
        fixture.setup();
        allowAll();
        try(var host=Robolectric.buildActivity(TagEditorActivity.class,fixture.intent()).setup()){
            TagDraftTest.drain();
            TagEditorActivity editor=host.get();
            assertTrue(redWallpaper(page(editor)));
            assertEquals(Math.round(255*.37f),Color.alpha(center(editor.list)));
            TextView chip=(TextView)editor.list.findViewWithTag(fixture.unrelated);
            assertNotNull(chip);
            assertFalse(chip.isSelected());
            chip.performClick();
            page(editor);
            TextView active=(TextView)editor.list.findViewWithTag(fixture.unrelated);
            assertNotNull(active);
            assertTrue(active.isSelected());
            assertEquals(GalleryPalette.of(editor).fill,center(active));
            assertEquals(GalleryPalette.of(editor).onFill,active.getCurrentTextColor());
        }finally{
            fixture.close();
        }
    }
}
