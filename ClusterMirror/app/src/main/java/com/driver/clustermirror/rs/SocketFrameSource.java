package com.driver.clustermirror.rs;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

/**
 * root 捕获守护进程的 App 侧连接器：连本地 TCP socket 收帧流。
 *
 * 支持三种帧格式（守护进程按可用能力自动选择）：
 *   1) JPEG —— 默认。守护进程做缩放 + JPEG 压缩，体积比裸 RGBA 小 1~2 个数量级。
 *   2) HVCC —— H.264 Annex-B 流（备用）。喂给 H264Decoder 硬解直上屏。
 *   3) CMFR —— RGBA 裸帧（旧格式，兼容保留）。
 *
 * 帧头（大端）：int32 magic / int32 w / int32 h / int32 len / byte[len] 数据
 */
public final class SocketFrameSource {
    private static final String TAG = "ClusterMirror/SockFrame";
    private static final int MAGIC_H264 = 0x48425643;
    private static final int MAGIC_RGBA = 0x434D4652;
    private static final int MAGIC_JPEG = 0x4A504547;
    private static final int RING_SIZE = 3;
    private static final long CONNECT_TIMEOUT_MS = 4000;
    private static final long FIRST_FRAME_TIMEOUT_MS = 10000;

    public interface Callback {
        void onFirstFrame(int w, int h);

        void onFrame(Bitmap bmp, int seq);

        /** H264 流到达时回调，返回解码器应绑定的 Surface（null 表示无 Surface，暂缓）。 */
        Surface onH264Stream(int w, int h);

        void onError(String msg);
    }

    private volatile boolean mRunning;
    private Thread mThread;
    private Socket mSocket;
    private Bitmap[] mRing;
    private int mRingIdx;
    private byte[] mPayload;
    private boolean mErrorNotified;
    private boolean mJpegErrLogged;
    private H264Decoder mDecoder;
    private boolean mH264Mode;
    private int mH264W;
    private int mH264H;

    /** 更新 H264 解码器输出 Surface（仪表盘 TextureView 就绪后调用）。 */
    public void setSurface(Surface surface) {
        H264Decoder d = mDecoder;
        if (d != null) {
            d.setSurface(surface);
        }
    }

    public void start(final String host, final int port, final Callback cb) {
        if (mRunning) return;
        mRunning = true;
        mErrorNotified = false;
        mThread = new Thread(new Runnable() {
            @Override
            public void run() {
                readLoop(host, port, cb);
            }
        }, "ClusterMirrorSockFrame");
        mThread.start();
    }

    public void stop() {
        mRunning = false;
        if (mDecoder != null) {
            mDecoder.stop();
            mDecoder = null;
        }
        Socket s = mSocket;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignore) {
            }
            mSocket = null;
        }
        if (mThread != null) {
            try {
                mThread.join(2000);
            } catch (Throwable ignore) {
            }
            mThread = null;
        }
        mRing = null;
        mPayload = null;
        mJpegErrLogged = false;
    }

    private void readLoop(String host, int port, Callback cb) {
        DiagnosticLog.append("连接 root 捕获守护进程 " + host + ":" + port + " ...");
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), (int) CONNECT_TIMEOUT_MS);
            s.setTcpNoDelay(true);
            s.setReceiveBufferSize(1 << 20);
            mSocket = s;
            DiagnosticLog.append("已连接守护进程 " + host + ":" + port);

            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 20));
            long startMs = SystemClock.uptimeMillis();
            int seq = 0;
            boolean firstFrame = false;

            while (mRunning) {
                int magic = readIntWithTimeout(in, startMs, firstFrame);
                int fw = in.readInt();
                int fh = in.readInt();
                int len = in.readInt();
                if (fw <= 0 || fh <= 0 || len <= 0 || len > 64 << 20) {
                    notifyError(cb, "帧头异常: " + fw + "x" + fh + " len=" + len);
                    return;
                }

                if (magic == MAGIC_H264) {
                    // H264 流：喂解码器（需要独立的字节数组，解码器内部持有）
                    byte[] nal = new byte[len];
                    in.readFully(nal, 0, len);
                    handleH264Frame(cb, fw, fh, nal, seq, firstFrame);
                } else if (magic == MAGIC_JPEG) {
                    // JPEG 帧（默认）：复用同一个接收缓冲，避免每帧新分配
                    ensurePayload(len);
                    in.readFully(mPayload, 0, len);
                    handleJpegFrame(cb, mPayload, len, seq);
                } else if (magic == MAGIC_RGBA) {
                    // RGBA 裸帧（兼容旧版守护进程）
                    if (len != fw * fh * 4) {
                        notifyError(cb, "RGBA 帧长度异常: " + fw + "x" + fh + " len=" + len);
                        return;
                    }
                    ensurePayload(len);
                    in.readFully(mPayload, 0, len);
                    handleRgbaFrame(cb, fw, fh, mPayload, len, seq);
                } else {
                    notifyError(cb, "帧流 magic 异常: 0x" + Integer.toHexString(magic));
                    return;
                }

                if (!firstFrame) {
                    firstFrame = true;
                    cb.onFirstFrame(fw, fh);
                }
                seq++;
            }
        } catch (Throwable t) {
            if (mRunning) {
                Log.w(TAG, "readLoop failed: " + t.getMessage());
                notifyError(cb, "守护进程连接失败: " + t.getMessage());
            }
        } finally {
            if (mDecoder != null) {
                mDecoder.stop();
                mDecoder = null;
            }
            if (mSocket != null) {
                try {
                    mSocket.close();
                } catch (Throwable ignore) {
                }
                mSocket = null;
            }
        }
    }

    private void handleH264Frame(Callback cb, int w, int h, byte[] nal, int seq, boolean first) {
        if (!mH264Mode || mDecoder == null) {
            Surface surf = cb.onH264Stream(w, h);
            if (surf == null) return;
            mDecoder = new H264Decoder(w, h, surf, new H264Decoder.Listener() {
                @Override
                public void onFirstFrame(int w, int h) {
                    DiagnosticLog.append("H264 硬解首帧上屏 " + w + "x" + h);
                }

                @Override
                public void onError(String msg) {
                    notifyError(cb, msg);
                }
            });
            mH264Mode = true;
            mH264W = w;
            mH264H = h;
            DiagnosticLog.append("进入 H264 硬解模式 " + w + "x" + h);
        }
        mDecoder.submit(nal);
    }

    /** RGBA 裸帧（兼容旧版守护进程）。 */
    private void handleRgbaFrame(Callback cb, int w, int h, byte[] payload, int len, int seq) {
        ensureRgbaRing(w, h);
        Bitmap bmp = mRing[mRingIdx];
        mRingIdx = (mRingIdx + 1) % RING_SIZE;
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(payload, 0, len));
        cb.onFrame(bmp, seq);
    }

    /**
     * JPEG 帧（默认格式）：解码后交给上层绘制。
     * 用 BitmapFactory.Options.inBitmap 复用环形缓冲里的 Bitmap，避免每帧新分配
     * 一块全尺寸（1920x720 = 5.27 MiB）位图 —— 这是原先 GC 抖动的来源之一。
     */
    private void handleJpegFrame(Callback cb, byte[] buf, int len, int seq) {
        Bitmap bmp = decodeJpegReuse(buf, len);
        if (bmp == null) {
            if (!mJpegErrLogged) {
                mJpegErrLogged = true;
                notifyError(cb, "JPEG 解码失败（帧可能不完整或质量参数异常）");
            }
            return;
        }
        cb.onFrame(bmp, seq);
    }

    /** 复用解码：优先 inBitmap；失败则退化为普通解码。 */
    private Bitmap decodeJpegReuse(byte[] buf, int len) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inMutable = true;
        opts.inBitmap = (mRing != null ? mRing[mRingIdx] : null);
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeByteArray(buf, 0, len, opts);
        } catch (Throwable ignore) {
        }
        if (bmp == null) {
            try {
                bmp = BitmapFactory.decodeByteArray(buf, 0, len);
            } catch (Throwable ignore) {
            }
        }
        if (bmp == null) return null;

        if (mRing == null || mRing[0] == null
                || mRing[0].getWidth() != bmp.getWidth()
                || mRing[0].getHeight() != bmp.getHeight()) {
            // 尺寸变化（守护进程改了缩放比例）：重建环形缓冲
            ensureJpegRing(bmp.getWidth(), bmp.getHeight());
        } else {
            mRingIdx = (mRingIdx + 1) % RING_SIZE;
        }
        return bmp;
    }

    /** 确保接收缓冲足够大（复用已有数组，不重复分配）。 */
    private void ensurePayload(int len) {
        if (mPayload == null || mPayload.length < len) {
            mPayload = new byte[len];
        }
    }

    private void ensureJpegRing(int w, int h) {
        // 不 recycle 旧位图：它可能正被绘制线程读取，交给 GC 更安全（尺寸变化极少发生）
        mRing = new Bitmap[RING_SIZE];
        for (int i = 0; i < RING_SIZE; i++) {
            mRing[i] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
        mRingIdx = 0;
    }

    private void ensureRgbaRing(int w, int h) {
        if (mRing == null || mRing[0] == null
                || mRing[0].getWidth() != w || mRing[0].getHeight() != h) {
            mRing = new Bitmap[RING_SIZE];
            for (int i = 0; i < RING_SIZE; i++) {
                mRing[i] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            mRingIdx = 0;
        }
    }

    private int readIntWithTimeout(DataInputStream in, long startMs, boolean firstFrame)
            throws java.io.IOException {
        if (firstFrame) return in.readInt();
        java.io.InputStream raw = in;
        long deadline = startMs + FIRST_FRAME_TIMEOUT_MS;
        while (mRunning) {
            if (raw.available() >= 4) return in.readInt();
            if (SystemClock.uptimeMillis() > deadline) {
                throw new java.io.IOException("等待首帧超时（" + FIRST_FRAME_TIMEOUT_MS / 1000 + "s）");
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException ie) {
                throw new java.io.IOException("interrupted");
            }
        }
        throw new java.io.IOException("stopped");
    }

    private void notifyError(Callback cb, String msg) {
        if (mErrorNotified) return;
        mErrorNotified = true;
        cb.onError(msg);
    }
}
