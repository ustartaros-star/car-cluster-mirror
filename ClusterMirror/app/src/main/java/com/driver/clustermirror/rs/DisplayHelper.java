package com.driver.clustermirror.rs;

import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.util.Log;
import android.view.Display;

/**
 * 屏幕与前台应用探测工具。
 * 屏幕查找逻辑与参考应用(AMap Companion)一致：
 *   1. 优先使用用户保存的目标屏幕 id；
 *   2. 否则取 PRESENTATION 类别的非主屏；
 *   3. 否则取任意非主屏。
 */
public final class DisplayHelper {
    private static final String TAG = "ClusterMirror/Display";

    private DisplayHelper() {
    }

    /** 找到仪表盘辅助屏(即非主屏的 secondary display)。找不到返回 null。 */
    public static Display findClusterDisplay(Context context) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return null;

        int savedId = AppPrefs.getClusterDisplayId(context);
        if (savedId >= 0) {
            Display[] all = dm.getDisplays();
            for (Display d : all) {
                if (d != null && d.getDisplayId() == savedId) return d;
            }
            Log.w(TAG, "preferred cluster display missing: " + savedId);
            return null;
        }

        // 1) PRESENTATION 类别的非主屏
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        }
        // 2) 任意非主屏
        for (Display d : dm.getDisplays()) {
            if (d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        }
        return null;
    }

    /** 列出所有屏幕，用于诊断 UI。 */
    public static String listDisplays(Context context) {
        DisplayManager dm = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return "DisplayManager 不可用";
        StringBuilder sb = new StringBuilder();
        Display[] displays = dm.getDisplays();
        if (displays.length == 0) {
            return "未检测到任何屏幕";
        }
        for (Display d : displays) {
            if (d == null) continue;
            Point p = new Point();
            try {
                d.getRealSize(p);
            } catch (Exception e) {
                p.set(0, 0);
            }
            sb.append("屏幕 #").append(d.getDisplayId())
                    .append("  分辨率 ").append(p.x).append('x').append(p.y)
                    .append("  名称 ").append(safeName(d))
                    .append('\n');
        }
        // 明确标注哪一个是仪表盘候选
        Display cluster = findClusterDisplay(context);
        if (cluster == null) {
            sb.append("\n⚠ 未找到辅助屏(仪表盘候选)。");
        } else {
            sb.append("\n→ 仪表盘候选: 屏幕 #").append(cluster.getDisplayId());
        }
        return sb.toString();
    }

    private static String safeName(Display d) {
        try {
            return d.getName() == null ? "(无名称)" : d.getName();
        } catch (Exception e) {
            return "(无法读取)";
        }
    }
}
