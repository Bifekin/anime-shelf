package com.animeshelf.app;

import com.animeshelf.app.Integrity.Issue;
import com.animeshelf.app.Integrity.State;
import com.animeshelf.app.IntegrityReviewQueue.Totals;
import com.animeshelf.app.IntegrityScan.Outcome;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class IntegrityReviewQueueTest {
    private final IntegrityReviewQueue queue=new IntegrityReviewQueue(List.of(
            new Issue(1,"已有冲突","","","",State.REVIEW),
            new Issue(2,"已有冲突","","","",State.REVIEW)),0,true);

    private void submit(Outcome outcome) {
        queue.submitting=true;
        queue.completed(outcome);
        assertFalse(queue.submitting);
    }

    @Test public void revokedOrStaleApprovalRemainsOpenUntilExplicitSkip() {
        submit(Outcome.expired());
        assertEquals(new Totals(0,0,0,2),queue.totals());
        assertEquals(0,queue.at);
        assertTrue(queue.notice.contains("失效"));
        submit(new Outcome(false,false,true,"文件已变化"));
        assertEquals(new Totals(0,0,0,2),queue.totals());
        queue.skip();
        assertEquals(new Totals(0,1,0,1),queue.totals());
        assertEquals(1,queue.at);
    }

    @Test public void partialAdoptionAndFailureAreDistinctAndRetryReplacesPriorResult() {
        submit(new Outcome(true,false,false,"仍待保存"));
        assertEquals(new Totals(0,0,0,2),queue.totals());
        assertEquals(0,queue.at);
        submit(Outcome.failed());
        assertEquals(new Totals(0,0,1,1),queue.totals());
        assertEquals(0,queue.at);
        submit(new Outcome(true,true,false,"复核一致"));
        assertEquals(new Totals(1,0,0,1),queue.totals());
        assertEquals(1,queue.at);
        submit(Outcome.failed());
        queue.skip();
        assertTrue(queue.finished());
        assertEquals(new Totals(1,0,1,0),queue.totals());
    }
}
