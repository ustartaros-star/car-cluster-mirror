package com.driver.clustermirror.rs;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * root 帧流引擎的 App 侧：拉起常驻 root 捕获助手（CaptureServer，经 app_process 运行），
 * 从 su 管道实时读取 CMFR 二进制帧流，解码成 Bitmap 交给镜像渲染路径。
 *
 * 与 RootScreenSource（每帧 spawn su+screencap，2~5fps，仅验证级）不同：
 * 本引擎只 spawn 一次进程，帧以 RGBA 裸数据直推，预期 25~40fps。
 *
 * su 交互方式与 RootScreenSource 一致：交互式启动 su，先写车机 root 密码再写命令。
 * 助手进程随本类 stop() 销毁；启动前会 best-effort 清理上次残留的助手进程。
 */
public final class RootStreamSource {
    private static final String TAG = "ClusterMirror/RootStream";
    private static final int MAGIC = 0x434D4652; // "CMFR"
    /** 帧位图环形缓冲：读线程写入与主线程绘制错开，避免竞争撕裂。 */
    private static final int RING_SIZE = 3;
    /** 首帧超时：超时未出帧视为引擎失败（由上层降级）。 */
    private static final long FIRST_FRAME_TIMEOUT_MS = 12000L;

    public interface Callback {
        /** 拿到首帧（引擎确认可用）。回调在读取线程。 */
        void onFirstFrame(int w, int h);

        /** 每帧回调。回调在读取线程，bitmap 为环形复用对象，禁止跨帧持有引用。 */
        void onFrame(Bitmap bmp, int seq);

        /** 致命错误（进程退出/流断裂/启动失败）。回调在读取线程。 */
        void onError(String msg);
    }

    private volatile boolean mRunning;
    private Process mProc;
    private Thread mReadThread;
    private Thread mErrThread;
    private Bitmap[] mRing;
    private int mRingIdx;
    private byte[] mPayload;
    private boolean mErrorNotified;

    /** 启动捕获（异步）。参数为目标输出分辨率与限帧帧率。 */
    public void start(final Context ctx, final int w, final int h, final int fps,
                      final Callback cb) {
        if (mRunning) return;
        mRunning = true;
        mErrorNotified = false;
        killLeftoversAsync();
        mReadThread = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop(ctx, w, h, fps, cb);
            }
        }, "ClusterMirrorRootStream");
        mReadThread.start();
    }

    /** 停止捕获并销毁助手进程。 */
    public void stop() {
        mRunning = false;
        Process p = mProc;
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignore) {
            }
            mProc = null;
        }
        if (mReadThread != null) {
            try {
                mReadThread.join(2000);
            } catch (Throwable ignore) {
            }
            mReadThread = null;
        }
        mRing = null;
        mPayload = null;
    }

    private void readLoop(Context ctx, int w, int h, int fps, Callback cb) {
        String su = RootScreenSource.findSu();
        String apkPath = ctx.getPackageCodePath();
        DiagnosticLog.append("root 帧流拉起助手: su=" + su + " classpath=" + apkPath
                + " 目标=" + w + "x" + h + " @" + fps + "fps");
        DataInputStream in = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(su);
            pb.redirectErrorStream(false);
            mProc = pb.start();

            // 交互式 su：先写密码，再把助手挂到本 APK 的 dex 上 exec 起来
            OutputStream os = mProc.getOutputStream();
            os.write((RootScreenSource.ROOT_PASSWORD + "\n").getBytes("UTF-8"));
            os.write(("export CLASSPATH=" + apkPath + "\n").getBytes("UTF-8"));
            os.write(("exec app_process /system/bin com.driver.clustermirror.rs.CaptureServer "
                    + w + " " + h + " " + fps + "\n").getBytes("UTF-8"));
            os.flush();

            // stderr 单独开线程收，作为助手日志进诊断（绝不能混进 stdout 帧流）
            startStderrPump();

            in = new DataInputStream(new BufferedInputStream(mProc.getInputStream(), 1 << 20));
            long startMs = android.os.SystemClock.uptimeMillis();
            int seq = 0;
            boolean firstFrame = false;

            while (mRunning) {
                int magic = readIntWithTimeout(in, startMs, firstFrame);
                if (magic != MAGIC) {
                    notifyError(cb, "帧流 magic 异常: 0x" + Integer.toHexString(magic)
                            + "（助手可能未启动，见上方 [capserver] 日志）");
                    return;
                }
                int fw = in.readInt();
                int fh = in.readInt();
                int len = in.readInt();
                if (fw <= 0 || fh <= 0 || len != fw * fh * 4 || len > 64 << 20) {
                    notifyError(cb, "帧头异常: " + fw + "x" + fh + " len=" + len);
                    return;
                }
                ensureBuffers(fw, fh, len);
                in.readFully(mPayload, 0, len);

                Bitmap bmp = mRing[mRingIdx];
                mRingIdx = (mRingIdx + 1) % RING_SIZE;
                bmp.copyPixelsFromBuffer(ByteBuffer.wrap(mPayload, 0, len));

                seq++;
                if (!firstFrame) {
                    firstFrame = true;
                    cb.onFirstFrame(fw, fh);
                }
                cb.onFrame(bmp, seq);
            }
        } catch (Throwable t) {
            if (mRunning) {
                Log.w(TAG, "readLoop failed: " + t.getMessage());
                notifyError(cb, "帧流读取异常: " + t.getMessage());
            }
        } finally {
            Process p = mProc;
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignore) {
                }
                mProc = null;
            }
        }
    }

    /** 读 magic；首帧前有超时限制（超时报错让上层降级），之后阻塞读。 */
    private int readIntWithTimeout(DataInputStream in, long startMs, boolean firstFrame)
            throws java.io.IOException {
        if (firstFrame) return in.readInt();
        // 首帧阶段：轮询等待，超时抛异常
        long deadline = startMs + FIRST_FRAME_TIMEOUT_MS;
        java.io.InputStream raw = in;
        while (mRunning) {
            if (raw.available() >= 4) return in.readInt();
            if (android.os.SystemClock.uptimeMillis() > deadline) {
                throw new java.io.IOException("等待首帧超时（"
                        + FIRST_FRAME_TIMEOUT_MS / 1000 + "s）");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ie) {
                throw new java.io.IOException("interrupted");
            }
        }
        throw new java.io.IOException("stopped");
    }

    private void ensureBuffers(int w, int h, int len) {
        if (mPayload == null || mPayload.length < len) {
            mPayload = new byte[len];
        }
        if (mRing == null || mRing[0].getWidth() != w || mRing[0].getHeight() != h) {
            mRing = new Bitmap[RING_SIZE];
            for (int i = 0; i < RING_SIZE; i++) {
                mRing[i] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            mRingIdx = 0;
        }
    }

    /** 助手 stderr 逐行转诊断日志（[capserver] 前缀）。 */
    private void startStderrPump() {
        mErrThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Process p = mProc;
                    if (p == null) return;
                    BufferedReader r = new BufferedReader(
                            new InputStreamReader(p.getErrorStream()));
                    String line;
                    int count = 0;
                    while ((line = r.readLine()) != null && count < 200) {
                        count++;
                        DiagnosticLog.append("[capserver] " + line);
                    }
                } catch (Throwable ignore) {
                }
            }
        }, "ClusterMirrorCapErr");
        mErrThread.start();
    }

    /** best-effort 清理上次残留的助手进程（pkill 不存在时静默忽略）。 */
    private void killLeftoversAsync() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Process p = new ProcessBuilder(RootScreenSource.findSu()).start();
                    OutputStream os = p.getOutputStream();
                    os.write((RootScreenSource.ROOT_PASSWORD + "\n").getBytes("UTF-8"));
                    os.write("pkill -f CaptureServer\n".getBytes("UTF-8"));
                    os.write("exit\n".getBytes("UTF-8"));
                    os.flush();
                    p.waitFor();
                } catch (Throwable ignore) {
                }
            }
        }, "ClusterMirrorCapKill").start();
    }

    private void notifyError(Callback cb, String msg) {
        if (mErrorNotified) return;
        mErrorNotified = true;
        cb.onError(msg);
    }
}
