package com.animeshelf.app;

import android.app.AlertDialog;
import android.view.Gravity;
import android.widget.LinearLayout;

/** Only the preview variant can open the tool. No database, bitmap or SDK work on entry. */
final class OcrEntry {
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
