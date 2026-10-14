package com.driver.clustermirror.rs;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * App 侧 H.264 硬件解码器：对标 DiPlay 的 VideoDecoder。
 *
 * 守护进程把截图编码成 H.264 Annex-B 流经 socket 推送，本类接收 NAL 单元喂给
 * MediaCodec 硬解码器，解码输出直接绑定到仪表盘 display 上的 TextureView Surface，
 * 硬解直上屏（无 YUV→RGB→Bitmap→Canvas 软绘），是整机镜像的低延迟正解。
 *
 * 单工作线程串行处理 configure / feed / drain，避免并发竞争。
 */
public final class H264Decoder {
    private static final String TAG = "ClusterMirror/H264Dec";
    private static final int INPUT_TIMEOUT_US = 10_000;
    private static final int MAX_QUEUE = 4;

    private final int width;
    private final int height;
    private volatile Surface outputSurface;
    private volatile MediaCodec codec;
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>(MAX_QUEUE);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Thread worker;
    private volatile boolean configured;
    private volatile boolean firstFrameLogged;

    public interface Listener {
        void onFirstFrame(int w, int h);
        void onError(String msg);
    }

    private final Listener listener;

    public H264Decoder(int width, int height, Surface surface, Listener listener) {
        this.width = width;
        this.height = height;
        this.outputSurface = surface;
        this.listener = listener;
        this.worker = new Thread(this::runLoop, "ClusterMirrorH264Dec");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    /** 设置/切换输出 Surface（仪表盘 TextureView 重建时调用）。 */
    public void setSurface(Surface surface) {
        this.outputSurface = surface;
        if (surface != null && codec != null) {
            try {
                codec.setOutputSurface(surface);
            } catch (Throwable t) {
                Log.w(TAG, "setOutputSurface failed, will reconfigure", t);
                releaseCodec();
                configured = false;
            }
        }
    }

    /** 提交一段 Annex-B H.264 访问单元（可能含多个 NAL）。 */
    public void submit(byte[] annexB) {
        if (!running.get()) return;
        // 队列满则丢最旧一帧（保持低延迟，优先最新）
        if (!queue.offer(annexB)) {
            queue.poll();
            queue.offer(annexB);
        }
    }

    public void stop() {
        running.set(false);
        worker.interrupt();
        releaseCodec();
    }

    private void runLoop() {
        while (running.get()) {
            byte[] au;
            try {
                au = queue.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                break;
            }
            try {
                if (au != null) feed(au);
                drain();
            } catch (Throwable t) {
                Log.e(TAG, "decode loop error: " + t.getMessage());
                releaseCodec();
                configured = false;
                notifyError("解码错误: " + t.getMessage());
            }
        }
    }

    private void feed(byte[] au) {
        Surface surf = outputSurface;
        if (surf == null) return;
        if (!configured || codec == null) {
            configure();
        }
        MediaCodec c = codec;
        if (c == null) return;

        int inIndex = c.dequeueInputBuffer(INPUT_TIMEOUT_US);
        if (inIndex < 0) return;
        ByteBuffer input = c.getInputBuffer(inIndex);
        if (input == null) return;
        input.clear();
        if (au.length > input.remaining()) {
            // 单帧过大（理论上不会），丢帧
            c.queueInputBuffer(inIndex, 0, 0, System.nanoTime() / 1000, 0);
            return;
        }
        input.put(au);
        c.queueInputBuffer(inIndex, 0, au.length, System.nanoTime() / 1000, 0);
    }

    private void drain() {
        MediaCodec c = codec;
        if (c == null) return;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int outIndex = c.dequeueOutputBuffer(info, 0);
            if (outIndex >= 0) {
                boolean render = outputSurface != null;
                c.releaseOutputBuffer(outIndex, render);
                if (render && !firstFrameLogged) {
                    firstFrameLogged = true;
                    if (listener != null) listener.onFirstFrame(width, height);
                }
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // 格式变化，无需处理（已绑定 Surface）
            } else {
                break; // INFO_TRY_AGAIN_LATER
            }
        }
    }

    private void configure() {
        try {
            MediaFormat format = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, width * height);
            MediaCodec c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            c.configure(format, outputSurface, null, 0);
            c.start();
            codec = c;
            configured = true;
            Log.i(TAG, "H264 decoder configured " + width + "x" + height
                    + " name=" + c.getName());
        } catch (Throwable t) {
            Log.e(TAG, "H264 decoder configure failed", t);
            codec = null;
            configured = false;
            notifyError("H264 解码器初始化失败: " + t.getMessage());
        }
    }

    private void releaseCodec() {
        MediaCodec c = codec;
        codec = null;
        configured = false;
        if (c != null) {
            try {
                c.stop();
            } catch (Throwable ignore) {
            }
            try {
                c.release();
            } catch (Throwable ignore) {
            }
        }
    }

    private void notifyError(String msg) {
        if (listener != null) listener.onError(msg);
    }
}
