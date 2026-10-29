package com.animeshelf.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class PageSwipeTest {
    @Test public void partialDragCancelsAndLongDragCommits(){assertEquals(0,PageSwipe.destination(-150,0,1000,true,true,600));assertEquals(1,PageSwipe.destination(-300,0,1000,true,true,600));assertEquals(-1,PageSwipe.destination(300,0,1000,true,true,600));}
    @Test public void quickFlingAndReversalFollowTheReleaseDirection(){assertEquals(1,PageSwipe.destination(-80,-900,1000,true,true,600));assertEquals(-1,PageSwipe.destination(-100,900,1000,true,true,600));}
    @Test public void edgesAndUnknownWidthsNeverAdvanceOutsideTheAlbum(){assertEquals(0,PageSwipe.destination(400,1800,1000,false,true,600));assertEquals(0,PageSwipe.destination(-400,-1800,1000,true,false,600));assertEquals(0,PageSwipe.destination(-400,-1800,0,true,true,600));}
}
