package com.driver.clustermirror.rs;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 虚拟显示取证探针（v1.36）。
 *
 * ── 为什么要有它 ────────────────────────────────────────────────
 * 2026-10-15 实车结果：两个"不依赖守护进程"的引擎拿到的都是**纯黑帧**
 * （直连镜像 AUTO_MIRROR 与媒体投影 MediaProjection 均为
 *   `平均亮度=0 黑色占比=100%`，且首帧像素 alpha=0）。
 *
 * 但"纯黑"至少有三种截然不同的成因，只看亮度分不出来：
 *   A) 缓冲区被**零填充**、SurfaceFlinger 根本没往里合成内容
 *      → 特征：几乎全部像素 ARGB=0x00000000，alpha 全 0
 *   B) 合成过、但内容被 secure 策略**抹黑**
 *      → 特征：alpha 为 0xFF（或非 0），RGB=0
 *   C) 镜像源选错了屏（把本身就没画面的那块屏镜像过来）
 *
 * 本探针用**同一台车、同一时刻**跑多组 flag，每组都把收到的帧
 *   1) 按像素统计 alpha/亮度（区分 A 与 B）
 *   2) 原样存成 PNG（可以亲眼看到到底是不是黑的）
 *   3) 记录创建的 display 信息与异常（区分 C）
 * 一次点击就能拿到全部对照。
 *
 * 变体：
 *   1. AUTO_MIRROR                 —— 现状复现（直连镜像走的就是它）
 *   2. PUBLIC | AUTO_MIRROR        —— 对照 screenrecord 的用法
 *   3. SECURE | AUTO_MIRROR        —— 关键！无 CAPTURE_SECURE_VIDEO_OUTPUT 应被拒
 *   4. PUBLIC | SECURE | AUTO_MIRROR —— 同上但带 PUBLIC
 *   5. OWN_CONTENT_ONLY            —— 对照组：不镜像任何东西
 *
 * 说明：探针**不碰** Presentation、不改引擎设置、跑完自动释放，
 * 只往 /sdcard/Android/data/<pkg>/files/diagnostic-reports/ 写 PNG 和报告。
 */
public final class VirtualDisplayProbe {

    private static final String TAG = "ClusterMirror/Probe";
    private static final String OUT_DIR_NAME = "diagnostic-reports";
    private static final String REPORT_NAME = "vprobe_report.txt";

    private static final int FLAG_PUBLIC = 0x1;
    private static final int FLAG_SECURE = 0x2;
    private static final int FLAG_OWN_CONTENT_ONLY = 0x4;
    private static final int FLAG_AUTO_MIRROR = 0x8;

    /** 每个变体最多等多久出首帧。 */
    private static final long WAIT_FIRST_FRAME_MS = 4000L;
    /** 出首帧后再等一会儿，确保合成稳定，再取统计帧。 */
    private static final long SETTLE_MS = 900L;

    private static volatile boolean sRunning;
    private static volatile String sLastReport = "";

    private VirtualDisplayProbe() {
    }

    public static boolean isRunning() {
        return sRunning;
    }

    public static String getLastReport() {
        return sLastReport;
    }

    /** 变体定义。 */
    private static final class Variant {
        final String name;
        final int flags;

        Variant(String name, int flags) {
            this.name = name;
            this.flags = flags;
        }
    }

    private static final Variant[] VARIANTS = new Variant[]{
            new Variant("AUTO_MIRROR", FLAG_AUTO_MIRROR),
            new Variant("PUBLIC+AUTO_MIRROR", FLAG_PUBLIC | FLAG_AUTO_MIRROR),
            new Variant("SECURE+AUTO_MIRROR", FLAG_SECURE | FLAG_AUTO_MIRROR),
            new Variant("PUBLIC+SECURE+AUTO_MIRROR", FLAG_PUBLIC | FLAG_SECURE | FLAG_AUTO_MIRROR),
            new Variant("OWN_CONTENT_ONLY(对照)", FLAG_OWN_CONTENT_ONLY),
    };

    public interface Callback {
        void onFinished(String report);
    }

    /** 启动探针（异步）。重复调用会被忽略。 */
    public static void start(final Context ctx, final Callback cb) {
        if (sRunning) {
            if (cb != null) cb.onFinished(sLastReport);
            return;
        }
        sRunning = true;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String report;
                try {
                    report = runProbe(app);
                } catch (Throwable t) {
                    Log.e(TAG, "probe crashed", t);
                    report = "探针异常终止: " + t + "\n";
                } finally {
                    sRunning = false;
                }
                sLastReport = report;
                DiagnosticLog.append("[VDP] 虚拟显示取证完成，报告:\n" + report);
                if (cb != null) cb.onFinished(report);
            }
        }, "ClusterMirrorVProbe").start();
    }

    // ------------------------------------------------------------------
    //  主流程
    // ------------------------------------------------------------------

    private static String runProbe(Context ctx) {
        StringBuilder sb = new StringBuilder();
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        sb.append("ClusterMirror 虚拟显示取证报告\n");
        sb.append("时间: ").append(stamp).append('\n');
        sb.append("包名: ").append(ctx.getPackageName()).append('\n');
        sb.append("版本: ").append(versionName(ctx)).append('\n');
        sb.append("CAPTURE_VIDEO_OUTPUT: ").append(AppPrefs.hasCapturePermission(ctx)).append('\n');
        sb.append("CAPTURE_SECURE_VIDEO_OUTPUT: ").append(AppPrefs.hasSecureCapturePermission(ctx)).append('\n');

        // ---- 屏幕拓扑（用于判断"镜像源"到底是谁）----
        sb.append("\n===== 屏幕拓扑 =====\n");
        sb.append(describeDisplays(ctx)).append('\n');

        // ---- 镜像源尺寸 ----
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        int w = 1920, h = 720;
        try {
            Display def = dm.getDisplay(Display.DEFAULT_DISPLAY);
            android.graphics.Point p = new android.graphics.Point();
            def.getRealSize(p);
            if (p.x > 0 && p.y > 0) {
                w = p.x;
                h = p.y;
            }
            sb.append("镜像源(默认屏) = #").append(def.getDisplayId())
                    .append(" name=").append(safeName(def))
                    .append(' ').append(w).append('x').append(h).append('\n');
        } catch (Throwable t) {
            sb.append("读取默认屏失败: ").append(t).append('\n');
        }

        File outDir = new File(ctx.getExternalFilesDir(null), OUT_DIR_NAME);
        if (!outDir.isDirectory()) outDir.mkdirs();

        sb.append("\n===== 变体结果 =====\n");
        List<String> lines = new ArrayList<>();

        for (int i = 0; i < VARIANTS.length; i++) {
            Variant v = VARIANTS[i];
            DiagnosticLog.append("[VDP] 开始变体 " + (i + 1) + "/" + VARIANTS.length
                    + " " + v.name + " flags=0x" + Integer.toHexString(v.flags));
            String line = runVariant(ctx, dm, v, i + 1, w, h, outDir);
            lines.add(line);
            sb.append(line).append('\n');
            Log.i(TAG, line);
        }

        sb.append("\n===== 结论提示 =====\n");
        sb.append("· alpha0=100% 且 ARGB 全 0  → 缓冲区被零填充，虚拟显示根本没有合成内容（成因A）\n");
        sb.append("· alpha=255(或非0) 但 RGB=0  → 合成过、内容被 secure 策略抹黑（成因B）\n");
        sb.append("· 全部变体表现一致          → 与 flag 组合无关，是系统级限制\n");
        sb.append("· SECURE 变体抛 SecurityException → 缺少 CAPTURE_SECURE_VIDEO_OUTPUT（需平台签名）\n");

        // 落盘
        writeFile(new File(outDir, REPORT_NAME), sb.toString());
        writeFile(new File(new File(ctx.getFilesDir(), OUT_DIR_NAME), REPORT_NAME), sb.toString());
        return sb.toString();
    }

    private static String runVariant(Context ctx, DisplayManager dm, Variant v,
                                     int idx, int w, int h, File outDir) {
        ImageReader reader = null;
        VirtualDisplay vd = null;
        HandlerThread ht = null;
        String head = String.format(Locale.US, "[%d] %-24s", idx, v.name);

        try {
            ht = new HandlerThread("VProbe" + idx);
            ht.start();
            final Handler handler = new Handler(ht.getLooper());
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
            final CountDownLatch latch = new CountDownLatch(1);
            final long[] firstAt = new long[]{0};
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader r) {
                    if (firstAt[0] == 0) firstAt[0] = SystemClock.uptimeMillis();
                    latch.countDown();
                }
            }, handler);

            long t0 = SystemClock.uptimeMillis();
            vd = createVirtualDisplayCompat(dm, "CMProbe" + idx, w, h, 213,
                    reader.getSurface(), v.flags, handler);
            if (vd == null) {
                return head + "  创建返回 null（该 flag 组合不可用）";
            }

            boolean got = latch.await(WAIT_FIRST_FRAME_MS, TimeUnit.MILLISECONDS);
            if (!got) {
                return head + "  4 秒内无任何帧回调 → 该 flag 组合无输出"
                        + "（display=" + describeVd(vd) + "）";
            }
            long firstLatency = SystemClock.uptimeMillis() - t0;
            Thread.sleep(SETTLE_MS);

            Image img = null;
            try {
                img = reader.acquireLatestImage();
            } catch (Throwable ignore) {
            }
            if (img == null) {
                return head + "  有回调但 acquireLatestImage 为 null";
            }
            try {
                Image.Plane plane = img.getPlanes()[0];
                ByteBuffer buf = plane.getBuffer();
                int pixelStride = plane.getPixelStride();
                int rowStride = plane.getRowStride();
                int iw = img.getWidth();
                int ih = img.getHeight();
                if (iw <= 0 || ih <= 0) {
                    return head + "  帧尺寸非法 " + iw + "x" + ih;
                }

                int[] px = new int[iw * ih];
                if (rowStride == iw * pixelStride) {
                    buf.rewind();
                    buf.asIntBuffer().get(px);
                } else {
                    int[] row = new int[iw];
                    buf.rewind();
                    for (int y = 0; y < ih; y++) {
                        buf.position(y * rowStride);
                        for (int x = 0; x < iw; x++) {
                            int p = buf.getInt();
                            row[x] = p;
                        }
                        System.arraycopy(row, 0, px, y * iw, iw);
                    }
                }

                Stats st = stats(px);
                String png = "vprobe_" + idx + "_" + sanitize(v.name) + ".png";
                savePng(px, iw, ih, new File(outDir, png));

                return String.format(Locale.US,
                        "%s  首帧%4dms  尺寸=%dx%d rowStride=%d/pxStride=%d%n"
                                + "      alpha0=%.1f%% alphaFF=%.1f%% 首像素=0x%08X%n"
                                + "      平均亮度=%d 最大亮度=%d 黑占比=%.1f%%%n"
                                + "      判定=%s%n"
                                + "      PNG=%s",
                        head, firstLatency, iw, ih, rowStride, pixelStride,
                        st.alpha0Pct, st.alpha255Pct, st.firstPixel,
                        st.avgLum, st.maxLum, st.blackPct,
                        st.verdict, png);
            } finally {
                try {
                    img.close();
                } catch (Throwable ignore) {
                }
            }
        } catch (Throwable t) {
            Throwable c = t;
            if (t instanceof java.lang.reflect.InvocationTargetException
                    && ((java.lang.reflect.InvocationTargetException) t).getCause() != null) {
                c = ((java.lang.reflect.InvocationTargetException) t).getCause();
            }
            return head + "  异常: " + c.getClass().getSimpleName() + ": " + c.getMessage();
        } finally {
            if (vd != null) {
                try {
                    vd.release();
                } catch (Throwable ignore) {
                }
            }
            if (reader != null) {
                try {
                    reader.setOnImageAvailableListener(null, null);
                    reader.close();
                } catch (Throwable ignore) {
                }
            }
            if (ht != null) {
                try {
                    ht.quitSafely();
                } catch (Throwable ignore) {
                }
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignore) {
            }
        }
    }

    // ------------------------------------------------------------------
    //  统计
    // ------------------------------------------------------------------

    private static final class Stats {
        float alpha0Pct;
        float alpha255Pct;
        int firstPixel;
        int avgLum;
        int maxLum;
        float blackPct;
        String verdict;
    }

    private static Stats stats(int[] px) {
        Stats s = new Stats();
        long lumSum = 0;
        int black = 0;
        int a0 = 0;
        int aff = 0;
        int max = 0;
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int a = (p >>> 24) & 0xFF;
            if (a == 0) a0++;
            if (a == 0xFF) aff++;
            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            int lum = (r * 299 + g * 587 + b * 114) / 1000;
            lumSum += lum;
            if (lum > max) max = lum;
            if (lum < 16) black++;
        }
        int n = px.length;
        s.alpha0Pct = a0 * 100f / n;
        s.alpha255Pct = aff * 100f / n;
        s.firstPixel = px[0];
        s.avgLum = (int) (lumSum / n);
        s.maxLum = max;
        s.blackPct = black * 100f / n;

        if (a0 == n && max == 0) {
            s.verdict = "整块缓冲全 0（零填充，从未合成 → 成因A）";
        } else if (s.alpha0Pct > 99f && max > 0) {
            s.verdict = "alpha 全 0 但有 RGB 内容（说明 alpha 通道未写，RGB 可用）";
        } else if (s.alpha0Pct < 1f && max < 8) {
            s.verdict = "alpha 不透明但 RGB 全黑（合成过、内容被抹黑 → 成因B）";
        } else if (max >= 8) {
            s.verdict = "有内容（非黑，截屏正常）";
        } else {
            s.verdict = "极暗（可能有内容但很黑）";
        }
        return s;
    }

    private static void savePng(int[] px, int w, int h, File f) {
        try {
            // 存"眼睛能看"的版本：alpha 强制不透明（alpha 的真实分布已在上面的统计里给出），
            // 否则 alpha=0 的 PNG 在查看器里是透明的，看不出到底有没有 RGB 内容。
            int[] out = new int[px.length];
            for (int i = 0; i < px.length; i++) out[i] = px[i] | 0xFF000000;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(out, 0, w, 0, 0, w, h);
            FileOutputStream fos = new FileOutputStream(f, false);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            fos.close();
            bmp.recycle();
        } catch (Throwable t) {
            Log.w(TAG, "savePng failed: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------
    //  工具
    // ------------------------------------------------------------------

    private static VirtualDisplay createVirtualDisplayCompat(DisplayManager dm, String name,
                                                              int w, int h, int dpi,
                                                              android.view.Surface surface,
                                                              int flags, Handler handler)
            throws Exception {
        java.lang.reflect.Method m = null;
        try {
            m = DisplayManager.class.getMethod("createVirtualDisplay",
                    String.class, int.class, int.class, int.class,
                    android.view.Surface.class, int.class, VirtualDisplay.Callback.class, Handler.class);
        } catch (NoSuchMethodException ignore) {
        }
        if (m != null) {
            return (VirtualDisplay) m.invoke(dm, name, w, h, dpi, surface, flags, null, handler);
        }
        m = DisplayManager.class.getMethod("createVirtualDisplay",
                String.class, int.class, int.class, int.class,
                int.class, android.view.Surface.class, VirtualDisplay.Callback.class, Handler.class);
        return (VirtualDisplay) m.invoke(dm, name, w, h, dpi, flags, surface, null, handler);
    }

    private static String describeVd(VirtualDisplay vd) {
        try {
            return "#" + vd.getDisplay().getDisplayId();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String describeDisplays(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
            for (Display d : dm.getDisplays()) {
                if (d == null) continue;
                android.graphics.Point p = new android.graphics.Point();
                try {
                    d.getRealSize(p);
                } catch (Throwable ignore) {
                }
                sb.append("  #").append(d.getDisplayId())
                        .append(d.getDisplayId() == Display.DEFAULT_DISPLAY ? " (默认)" : "")
                        .append("  ").append(p.x).append('x').append(p.y)
                        .append("  name=").append(safeName(d))
                        .append("  state=").append(d.getState())
                        .append("  rot=").append(d.getRotation())
                        .append('\n');
            }
        } catch (Throwable t) {
            sb.append("  枚举屏幕失败: ").append(t).append('\n');
        }
        return sb.toString();
    }

    private static String safeName(Display d) {
        try {
            return d.getName() == null ? "(无名称)" : d.getName();
        } catch (Throwable t) {
            return "(无法读取)";
        }
    }

    private static String versionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String sanitize(String s) {
        return s.replaceAll("[^A-Za-z0-9_\\-]", "_");
    }

    private static void writeFile(File f, String text) {
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(text.getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Throwable t) {
            Log.w(TAG, "writeFile failed " + f + ": " + t.getMessage());
        }
    }
}
