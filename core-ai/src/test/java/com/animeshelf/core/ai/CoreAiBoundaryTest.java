package com.animeshelf.core.ai;

import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.imagesearch.SimilarImageMatcher;
import org.junit.Test;
import static org.junit.Assert.*;

/** Verifies :core-ai compiles and runs with only :core-storage and :core-media dependencies. */
public class CoreAiBoundaryTest {
    @Test
    public void assistEngineAndSimilarImageMatcherOperateWithoutAppModule() {
        assertEquals(AssistEngine.HARUKA, AssistEngine.byId(AssistEngine.HARUKA.id));
        assertNull(AssistEngine.byId("pixai-v1-71b78283-rgb1008-v1"));
        assertArrayEquals(new AssistEngine[]{AssistEngine.HARUKA}, AssistEngine.values());
        assertEquals(144, SimilarImageMatcher.HEADER);
    }
}
