package com.animeshelf.app;

import android.app.AlertDialog;
import android.view.Gravity;
import android.widget.LinearLayout;

/** Only the preview variant can open the tool. No database, bitmap or SDK work on entry. */
final class OcrEntry {
    static boolean available() { return true; }
    static String privateQuery(LibraryQuery q) { return OcrMatches.privateQuery(q); }
    static void foreground(android.content.Context context, boolean foreground) {
        OcrBatch.foreground(foreground);
        if (foreground) OcrLookup.schedule(context);
    }
    static void tasks(android.app.Activity owner) {
        owner.startActivity(new android.content.Intent(owner,OcrTaskActivity.class));
    }
    static void selection(android.app.Activity owner, java.util.List<Long> ids, LibraryQuery query) {
        var cards=StackUi.targets(ids);
        TaskUi.load(owner,"正在核对所选图片…",()->{
            AppDatabase db=AppDatabase.get(owner);
            if (FeatureSearch.fixed(query))
                FeatureSearch.prune(db,query.rule,new android.os.CancellationSignal());
            var targets=cards==null&&!FeatureSearch.fixed(query)?ids:
                    new StackRepository(db).expand(ids,cards==null?java.util.List.of():cards.stacks,query);
            if(targets.isEmpty()||targets.size()!=(cards==null?ids.size():cards.expandedSize))
                throw new IllegalStateException("所选图片或堆叠已变化，请重新选择");
            return SelectionStore.save(owner,targets);
        },key->owner.startActivity(new android.content.Intent(owner,OcrTaskActivity.class).putExtra("selection",key)));
    }
    static void attach(ViewerActivity viewer, long id, LinearLayout pane, AlertDialog details) {
        var item = viewer.currentImage(id);
        if (!OcrAccess.eligible(item)) return;

        SearchStyle ui = new SearchStyle(viewer);
        LinearLayout row = ui.row();
        var title = ui.text("图片文字", 14, ui.ink, true);
        var actions = new SearchWrap(viewer, Gravity.END, 6);
        ui.tool(ui.action(actions, "识别整图", () -> open(viewer, item, details, false)), null, false);
        ui.tool(ui.action(actions, "框选识别", () -> open(viewer, item, details, true)), null, false);
        if (ui.large || ui.narrow) {
            row.setOrientation(LinearLayout.VERTICAL);
            row.addView(title);
            actions.setGravity(Gravity.START);
            actions.setPadding(0, ui.dp(6), 0, 0);
        } else {
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        }
        row.setPadding(0, 0, 0, ui.dp(10));
        row.addView(actions, new LinearLayout.LayoutParams(-2, -2));
        pane.addView(row, 0);
        OcrSaved.attach(viewer, item, pane, details);
    }

    private static void open(ViewerActivity viewer, Models.MediaItem item, AlertDialog details, boolean area) {
        if (!details.isShowing()) return;
        var current = viewer.currentImage(item.id);
        details.dismiss();
        if (!OcrAccess.sameVersion(current, item)) {
            Ui.toast(viewer, "图片已变化，请重新打开详情");
            return;
        }
        new OcrDialog(viewer, current).open(area);
    }
}
