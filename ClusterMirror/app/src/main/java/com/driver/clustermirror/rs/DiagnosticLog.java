package com.driver.clustermirror.rs;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedList;
import java.util.Locale;

/**
 * 内存环形日志缓冲：记录投屏关键事件（找屏/激活/引擎/异常/画面调整），
 * 供“导出日志”生成诊断报告。车机没有 logcat 便于现场查看，故保留在 App 内。
 */
public final class DiagnosticLog {
    private static final String TAG = "ClusterMirror/Log";
    private static final int MAX_LINES = 600;
    private static final LinkedList<String> sLines = new LinkedList<>();
    private static final Object sLock = new Object();

    private DiagnosticLog() {
    }

    /** 追加一行带时间戳的日志。 */
    public static void append(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date())
                + "  " + msg;
        synchronized (sLock) {
            sLines.addLast(line);
            while (sLines.size() > MAX_LINES) sLines.removeFirst();
        }
        Log.i(TAG, msg);
    }

    /** 导出全部日志文本。 */
    public static String dump() {
        StringBuilder sb = new StringBuilder();
        synchronized (sLock) {
            for (String l : sLines) sb.append(l).append('\n');
        }
        return sb.toString();
    }
}
