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
        assertEquals(AssistEngine.PIXAI, AssistEngine.byId(AssistEngine.PIXAI.id));
        assertTrue(AssistEngine.HARUKA.haruka());
        assertFalse(AssistEngine.PIXAI.haruka());
        assertEquals(144, SimilarImageMatcher.HEADER);
    }
}
