package com.driver.clustermirror.rs;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedList;
import java.util.Locale;

/**
 * 内存环形日志缓冲：记录投屏关键事件（找屏/激活/引擎/异常/画面调整），
 * 供“导出日志”生成诊断报告。
 *
 * 落盘策略（v1.35 起分两级，解决“实车看不到日志”）：
 *   1) 普通行 —— 由 MirrorService 的周期任务刷盘（现为 5 秒一次）；
 *   2) 关键行 —— 命中 {@link #isKeyLine(String)} 立即触发刷盘钩子，
 *      不必等周期。这样「点开始投屏 → 取日志」这种短流程也能拿到内容。
 *
 * 同时每行都写 Log.i(TAG, msg)，方便用 `adb logcat -d -s ClusterMirror/Log:V`
 * 直接抓实时日志（adb 模式下的首选取证方式）。
 */
public final class DiagnosticLog {
    private static final String TAG = "ClusterMirror/Log";
    private static final int MAX_LINES = 600;
    private static final LinkedList<String> sLines = new LinkedList<>();
    private static final Object sLock = new Object();

    /** 立即刷盘钩子：由 MirrorService 注入（内部会 post 到主线程执行，不能阻塞调用方）。 */
    private static volatile Runnable sFlushHook;

    private DiagnosticLog() {
    }

    /** 注入立即刷盘钩子。传 null 可解除。 */
    public static void setFlushHook(Runnable hook) {
        sFlushHook = hook;
    }

    /**
     * 是否为“关键行”——命中即立刻刷盘。
     * 只做廉价的关键词匹配，避免每行都写文件。
     *
     * 标记一律用 ASCII（[CHK] / [FPS] / [ENG] / [T2] / [ERR]）：
     * Android 日志是 UTF-8，而 Windows 批处理控制台默认 GBK，
     * 用中文词做 findstr 匹配永远匹配不到 —— 这是上一轮“关键行区是空的”
     * 除刷盘周期之外的第二个原因。
     */
    private static boolean isKeyLine(String msg) {
        if (msg == null) return false;
        return msg.startsWith("[T2")
                || msg.startsWith("[CHK")
                || msg.startsWith("[FPS")
                || msg.startsWith("[ENG")
                || msg.startsWith("[ERR")
                || msg.startsWith("[VDP")
                || msg.startsWith("[诊断]")
                || msg.contains("首帧")
                || msg.contains("失败")
                || msg.contains("异常")
                || msg.contains("拒绝")
                || msg.contains("无帧")
                || msg.contains("客户端已连接");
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
        // 关键行立刻刷盘（钩子内部自行 post，不在此处做 I/O）
        if (isKeyLine(msg)) {
            Runnable h = sFlushHook;
            if (h != null) {
                try {
                    h.run();
                } catch (Throwable ignore) {
                }
            }
        }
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
