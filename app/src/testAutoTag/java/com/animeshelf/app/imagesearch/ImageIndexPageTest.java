package com.animeshelf.app.imagesearch;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ImageIndexPageTest {
    @Test public void workerFaultCannotSkipUnfinishedIdsOrRepeatEmptyPages()throws Exception{
        Future<?> ok=CompletableFuture.completedFuture(null);
        var broken=new CompletableFuture<Void>();
        broken.completeExceptionally(new IllegalStateException("producer"));
        for(int n:new int[]{0,1,47}){
            var failure=assertThrows(IOException.class,()->ImageSearchService.completedPage(
                    80,128,48,n,List.of(ok,broken),()->false));
            assertNotNull(failure.getCause());
        }
        assertThrows(IOException.class,()->ImageSearchService.completedPage(80,128,48,0,List.of(ok),()->false));
        assertThrows(IOException.class,()->ImageSearchService.completedPage(80,80,1,1,List.of(ok),()->false));
        assertThrows(InterruptedException.class,()->ImageSearchService.completedPage(80,128,48,46,List.of(ok),()->true));
        assertEquals(128,ImageSearchService.completedPage(80,128,2,2,List.of(ok),()->false));
    }
}
