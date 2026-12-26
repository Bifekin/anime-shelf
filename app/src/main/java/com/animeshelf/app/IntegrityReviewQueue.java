package com.animeshelf.app;

import com.animeshelf.app.Integrity.Issue;

import java.lang.ref.WeakReference;
import java.util.List;

/** Main-thread, session-local progress. No names, paths, rendered fields or write approvals. */
final class IntegrityReviewQueue {
    private static final byte OPEN=0, SOLVED=1, SKIPPED=2, FAILED=3;
    final List<Issue> items;
    final boolean selected;
    private final byte[] status;
    private WeakReference<IntegrityReviewUi> visible;
    int at;
    boolean submitting,refreshList;
    int firstRow,top;
    long anchor;
    String notice="";

    IntegrityReviewQueue(List<Issue> targets,int at,boolean selected) {
        this.items=targets;
        this.at=at;
        this.selected=selected;
        status=new byte[targets.size()];
    }

    static Issue target(Issue issue) {
        return new Issue(issue.id(),issue.code(),"","","",issue.state(),issue.flags());
    }

    void attach(IntegrityReviewUi ui) { visible=new WeakReference<>(ui); }

    boolean finished() { return at==items.size(); }
    boolean solved(int index) { return status[index]==SOLVED; }

    void rechecked(boolean clean) {
        refreshList=true;
        if (clean) status[at]=SOLVED;
        notice="";
    }

    int seek(int step) {
        int index=at+step;
        while (index>=0 && index<status.length && solved(index)) index+=step;
        return index;
    }

    void skip() {
        if (status[at]==OPEN) status[at]=SKIPPED;
        at=seek(1);
        notice="";
    }

    void completed(IntegrityScan.Outcome result) {
        if (!submitting) return;
        submitting=false;
        refreshList=true;
        if (result.resolved()) {
            status[at]=SOLVED;
            at=seek(1);
            notice="";
        } else {
            status[at]=result.stale() || result.changed() ? OPEN : FAILED;
            notice=result.stale() ? "上次确认已失效，请核对最新内容后再操作。" : result.message();
        }
        var ui=visible==null ? null : visible.get();
        if (ui!=null) ui.afterSubmit();
    }

    record Totals(int solved,int skipped,int failed,int open) {}

    Totals totals() {
        int[] counts=new int[4];
        for (byte value:status) counts[value]++;
        return new Totals(counts[SOLVED],counts[SKIPPED],counts[FAILED],counts[OPEN]);
    }
}
