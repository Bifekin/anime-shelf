package com.animeshelf.app;

import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="zh-rCN-w320dp-h640dp-mdpi", fontScale=1.5f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ThumbnailBadgeOptionsTest {
    private FrameLayout tile;
    private Models.MediaItem item;

    @Before public void init(){
        tile=(FrameLayout)LayoutInflater.from(RuntimeEnvironment.getApplication()).inflate(R.layout.item_media,null);
        item=new Models.MediaItem();
        item.favorite=item.hasTags=item.modelRead=item.metadataPending=item.video=true;
        item.rating=5;
    }

    private void expect(int id,boolean visible){
        assertEquals(visible?View.VISIBLE:View.GONE,tile.findViewById(id).getVisibility());
    }

    @Test public void allMasksCanReuseOneTileWithoutDroppingSelectionOrOffline(){
        tile.findViewById(R.id.selectionOverlay).setVisibility(View.VISIBLE);
        for(int mask=0;mask<=MediaOverlay.ALL;mask++){
            item.offline=false;
            ThumbnailDecorations.bind(tile,item,100,true,true,mask);
            expect(R.id.badgeFav,(mask&MediaOverlay.FAVORITE)!=0);
            expect(R.id.badgeTags,(mask&MediaOverlay.TAGS)!=0);
            expect(R.id.badgeModelRead,(mask&MediaOverlay.MODEL)!=0);
            expect(R.id.badgeMetadataPending,(mask&MediaOverlay.METADATA)!=0);
            expect(R.id.badgeVideo,(mask&MediaOverlay.VIDEO)!=0);
            expect(R.id.badgeRating,(mask&MediaOverlay.RATING)!=0);
            expect(R.id.badgeOffline,false);
            item.offline=true;
            ThumbnailDecorations.bind(tile,item,100,true,true,mask);
            expect(R.id.badgeOffline,true);
            expect(R.id.badgeVideo,false);
            expect(R.id.selectionOverlay,true);
            expect(R.id.badgeStateRow,true);
        }
    }

    @Test public void recycledStatusRestoresArtworkAndAccessibility(){
        ImageView badge=tile.findViewById(R.id.badgeMetadataPending);
        ThumbnailDecorations.bind(tile,item,110,true,true,MediaOverlay.ALL);
        var pending=badge.getDrawable();
        item.metadataSaveState="CONFLICT";
        ThumbnailDecorations.bind(tile,item,110,true,true,MediaOverlay.METADATA);
        var conflict=badge.getDrawable();
        assertNotSame(pending,conflict);
        assertTrue(badge.getContentDescription().toString().contains("冲突"));
        item.metadataSaveState="FAILED";
        ThumbnailDecorations.bind(tile,item,110,true,true,MediaOverlay.METADATA);
        assertNotSame(conflict,badge.getDrawable());
        assertTrue(badge.getContentDescription().toString().contains("失败"));
        item.metadataSaveState="PENDING";
        ThumbnailDecorations.bind(tile,item,110,true,true,MediaOverlay.METADATA);
        assertSame(pending,badge.getDrawable());
        assertEquals("元数据待保存",badge.getContentDescription().toString());
    }

    @Test public void hidingTheCountKeepsStackControlAndOtherRoles(){
        FrameLayout hit=new FrameLayout(tile.getContext());
        TextView badge=ThumbnailDecorations.stackBadge(hit);
        hit.setClickable(true);
        hit.setLongClickable(true);
        ThumbnailDecorations.bindStackBadge(badge,72,"⧉ 123",false,false,0,false);
        assertEquals("⧉",badge.getText().toString());
        assertEquals(badge.getLayoutParams().height,badge.getLayoutParams().width);
        assertTrue(hit.isClickable());
        assertTrue(hit.isLongClickable());
        ThumbnailDecorations.bindStackBadge(badge,72,"−",false,true,0,false);
        assertEquals("−",badge.getText().toString());
        ThumbnailDecorations.bindStackBadge(badge,72,"★",true,false,0,false);
        assertEquals("★",badge.getText().toString());
        ThumbnailDecorations.bindStackBadge(badge,72,"⧉ 123",false,false,0,true);
        assertEquals("⧉ 123",badge.getText().toString());
        assertEquals(FrameLayout.LayoutParams.WRAP_CONTENT,badge.getLayoutParams().width);
    }

    @Test public void denseAndWideOriginalAspectTilesKeepCornerAndRatingLanesSeparate(){
        FrameLayout hit=new FrameLayout(tile.getContext());
        hit.setMinimumWidth(36);
        tile.addView(hit,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END));
        var badge=ThumbnailDecorations.stackBadge(hit);
        View row=tile.findViewById(R.id.badgeStateRow);
        View video=tile.findViewById(R.id.badgeVideo);
        View stars=tile.findViewById(R.id.badgeRating);
        for(int side:new int[]{44,52,64,88,100,132,360}){
            for(boolean offline:new boolean[]{true,false}){
                item.offline=offline;
                ThumbnailDecorations.bind(tile,item,side,true,true,MediaOverlay.ALL);
                ThumbnailDecorations.bindStackBadge(badge,side,"⧉ 50000",false,false,0,true);
                int height=Math.round(side*.65f);
                tile.measure(View.MeasureSpec.makeMeasureSpec(side,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
                tile.layout(0,0,side,height);
                assertTrue("status row at "+side,row.getRight()<=hit.getLeft()+badge.getLeft());
                assertTrue(stars.getTop()>=hit.getTop()+badge.getBottom());
                if(!offline){
                    assertTrue(video.getTop()>=row.getBottom());
                    assertTrue("video at "+side,video.getBottom()<=stars.getTop());
                }
            }
        }
    }
}
