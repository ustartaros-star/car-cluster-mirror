package com.driver.clustermirror.rs;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;

/**
 * 高性能 root 屏幕捕获助手（不进 Android 应用进程）：
 * 由 init.rc 以 root 身份开机启动，循环调用隐藏 API SurfaceControl.screenshot 抓中控主屏
 * 合成帧，经 MediaCodec 硬件编码为 H.264（video/avc）Annex-B 字节流，通过本地 TCP socket
 * 推送给 App。App 侧用 MediaCodec 硬解码直接上屏到仪表盘（对标 DiPlay 的整机镜像链路）。
 *
 * 帧格式（大端，H264 流）：
 *   int32 magic = 0x48425643 ("HVCC")
 *   int32 width
 *   int32 height
 *   int32 payloadLen（本次 Annex-B 访问单元字节数，含起始码）
 *   byte[payloadLen] Annex-B H.264 数据（SPS/PPS + IDR 帧 + P 帧）
 *
 * 日志一律走 stderr，stdout/socket 数据通道只承载二进制帧。
 *
 * 用法:
 *   socket 模式: app_process /system/bin com.driver.clustermirror.rs.CaptureServer socket [port] [w] [h] [fps]
 *   管道模式:    app_process /system/bin com.driver.clustermirror.rs.CaptureServer [w] [h] [fps]
 */
public final class CaptureServer {
    private static final int MAGIC = 0x48425643; // "HVCC"
    private static final int DEFAULT_W = 1920;
    private static final int DEFAULT_H = 720;
    private static final int DEFAULT_FPS = 30;
    private static final int DEFAULT_PORT = 24680;
    /** 连续空帧超过该次数直接退出。 */
    private static final int MAX_NULL_FRAMES = 90;
    /** 硬编码不可用时回退 RGBA 裸帧。 */
    private static final int MAGIC_RGBA = 0x434D4652; // "CMFR"

    private static final String MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int IFRAME_INTERVAL_S = 1;
    private static final int H264_BITRATE = 8_000_000; // 8 Mbps，1920x720@30 足够
    private static final int H264_FRAMERATE = 30;

    private CaptureServer() {
    }

    public static void main(String[] args) {
        if (args.length > 0 && "socket".equalsIgnoreCase(args[0])) {
            int port = args.length > 1 ? parseInt(args[1], DEFAULT_PORT) : DEFAULT_PORT;
            int w = args.length > 2 ? parseInt(args[2], 0) : 0;
            int h = args.length > 3 ? parseInt(args[3], 0) : 0;
            int fps = args.length > 4 ? parseInt(args[4], DEFAULT_FPS) : DEFAULT_FPS;
            if (fps <= 0 || fps > 60) fps = DEFAULT_FPS;
            if (w <= 0 || h <= 0) {
                int[] size = detectDisplaySize();
                w = size != null ? size[0] : DEFAULT_W;
                h = size != null ? size[1] : DEFAULT_H;
            }
            runSocket(port, w, h, fps);
            return;
        }

        int w = args.length > 0 ? parseInt(args[0], 0) : 0;
        int h = args.length > 1 ? parseInt(args[1], 0) : 0;
        int fps = args.length > 2 ? parseInt(args[2], DEFAULT_FPS) : DEFAULT_FPS;
        if (fps <= 0 || fps > 60) fps = DEFAULT_FPS;
        if (w <= 0 || h <= 0) {
            int[] size = detectDisplaySize();
            w = size != null ? size[0] : DEFAULT_W;
            h = size != null ? size[1] : DEFAULT_H;
        }
        log("CaptureServer start, target=" + w + "x" + h + " @" + fps + "fps");
        try {
            run(w, h, fps);
        } catch (Throwable t) {
            log("fatal: " + t);
            System.exit(2);
        }
    }

    /** socket 模式：监听端口，接受一个客户端连接后开始推帧；断开后继续 accept 下一个。 */
    private static void runSocket(int port, int w, int h, int fps) {
        log("CaptureServer socket mode, port=" + port + " target=" + w + "x" + h + " @" + fps + "fps");
        ShotCaptor captor = createCaptor();
        if (captor == null) {
            log("SurfaceControl.screenshot 反射失败（无可用签名）");
            System.exit(4);
        }

        ServerSocket server = null;
        try {
            server = new ServerSocket(port);
        } catch (Throwable t) {
            log("监听端口失败: " + t.getMessage());
            System.exit(5);
        }

        while (true) {
            Socket client = null;
            try {
                client = server.accept();
                log("客户端已连接: " + client.getInetAddress());
                client.setTcpNoDelay(true);
                streamFrames(captor, w, h, fps, client.getOutputStream());
            } catch (Throwable t) {
                log("会话异常: " + t.getMessage());
            } finally {
                if (client != null) {
                    try {
                        client.close();
                    } catch (Throwable ignore) {
                    }
                }
                log("客户端已断开，等待下一个连接");
            }
        }
    }

    /** 截屏接口抽象。 */
    private interface ShotCaptor {
        Bitmap capture(int w, int h);
    }

    /** 创建截屏器：优先 API 28 新签名，回退旧签名。 */
    private static ShotCaptor createCaptor() {
        Class<?> sc;
        try {
            sc = Class.forName("android.view.SurfaceControl");
        } catch (Throwable t) {
            log("SurfaceControl 类不存在: " + t.getMessage());
            return null;
        }
        try {
            final Method m = sc.getDeclaredMethod("screenshot",
                    Rect.class, int.class, int.class, int.class);
            m.setAccessible(true);
            log("使用 SurfaceControl.screenshot(Rect,int,int,int) [API 28 新签名]");
            return new ShotCaptor() {
                @Override
                public Bitmap capture(int w, int h) {
                    try {
                        return (Bitmap) m.invoke(null, new Rect(), w, h, 0);
                    } catch (Throwable t) {
                        return null;
                    }
                }
            };
        } catch (NoSuchMethodException ignore) {
        }
        try {
            final Method m = sc.getDeclaredMethod("screenshot", int.class, int.class);
            m.setAccessible(true);
            log("使用 SurfaceControl.screenshot(int,int) [旧签名]");
            return new ShotCaptor() {
                @Override
                public Bitmap capture(int w, int h) {
                    try {
                        return (Bitmap) m.invoke(null, w, h);
                    } catch (Throwable t) {
                        return null;
                    }
                }
            };
        } catch (NoSuchMethodException ignore) {
        }
        log("找不到可用的 screenshot 方法");
        return null;
    }

    /** 抓帧并编码推送。优先 H264 硬编码，失败回退 RGBA 裸帧。 */
    private static void streamFrames(ShotCaptor captor, int w, int h, int fps,
                                     java.io.OutputStream rawOut) throws Throwable {
        // 强制禁用 H264：MediaCodec 编码器在 app_process 裸进程（无 Looper/Binder 线程池）
        // 环境下 createEncoderByType 会卡死在 binder 调用，且卡死线程污染进程 binder 状态，
        // 连累后续 SurfaceControl.screenshot 也阻塞，导致一帧都出不来。
        // 先强制走 RGBA 裸帧拿到延迟基线，后续再评估替代编码方案（scrcpy/JPEG/降分辨率）。
        final boolean H264_DISABLED = true;
        H264Encoder encoder = H264_DISABLED ? null : H264Encoder.tryCreate(w, h, fps);
        if (encoder == null) {
            log("H264 硬编码器不可用，回退 RGBA 裸帧");
            streamRawFrames(captor, w, h, fps, rawOut);
            return;
        }
        log("H264 硬编码器就绪，开始推流");

        DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(rawOut, 1 << 20));

        long frameIntervalNs = 1_000_000_000L / fps;
        int nullFrames = 0;
        int seq = 0;
        long statStart = System.nanoTime();
        int statFrames = 0;

        while (true) {
            long t0 = System.nanoTime();
            Bitmap shot = captor.capture(w, h);
            if (shot == null) {
                nullFrames++;
                if (nullFrames >= MAX_NULL_FRAMES) {
                    log("screenshot 连续返回 null x" + nullFrames + "，退出");
                    return;
                }
                Thread.sleep(100);
                continue;
            }
            nullFrames = 0;

            // 编码这一帧，取出 Annex-B 字节（可能一帧输出多个 NAL，合并为一次访问单元）
            byte[] annexB = encoder.encodeFrame(shot, seq == 0);
            shot.recycle();

            if (annexB == null || annexB.length == 0) {
                continue;
            }

            try {
                out.writeInt(MAGIC);
                out.writeInt(w);
                out.writeInt(h);
                out.writeInt(annexB.length);
                out.write(annexB, 0, annexB.length);
                out.flush();
            } catch (Throwable io) {
                log("输出断开，退出会话 (" + io.getMessage() + ")");
                return;
            }

            seq++;
            statFrames++;
            long statCost = System.nanoTime() - statStart;
            if (statCost >= 5_000_000_000L) {
                log("实测帧率=" + String.format(java.util.Locale.US, "%.1f", statFrames * 1e9 / statCost)
                        + "fps (seq=" + seq + ", h264=" + annexB.length + "B/frame)");
                statStart = System.nanoTime();
                statFrames = 0;
            }

            long cost = System.nanoTime() - t0;
            long sleepMs = (frameIntervalNs - cost) / 1_000_000L;
            if (sleepMs > 1) Thread.sleep(sleepMs);
        }
    }

    /** 回退路径：RGBA 裸帧（原 CMFR 格式），保证任何情况下都能出画面。 */
    private static void streamRawFrames(ShotCaptor captor, int w, int h, int fps,
                                        java.io.OutputStream rawOut) throws Throwable {
        final int payloadLen = w * h * 4;
        ByteBuffer buf = ByteBuffer.allocate(payloadLen);
        DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(rawOut, 1 << 20));

        long frameIntervalNs = 1_000_000_000L / fps;
        int nullFrames = 0;
        boolean alphaChecked = false;
        boolean forceAlpha = false;

        while (true) {
            long t0 = System.nanoTime();
            Bitmap shot = captor.capture(w, h);
            if (shot == null) {
                nullFrames++;
                if (nullFrames >= MAX_NULL_FRAMES) {
                    log("screenshot 连续返回 null x" + nullFrames + "，退出");
                    return;
                }
                Thread.sleep(100);
                continue;
            }
            nullFrames = 0;

            Bitmap sw = shot;
            if (shot.getConfig() != Bitmap.Config.ARGB_8888) {
                Bitmap copy = shot.copy(Bitmap.Config.ARGB_8888, false);
                if (copy != null) sw = copy;
            }
            buf.clear();
            sw.copyPixelsToBuffer(buf);
            if (!alphaChecked) {
                alphaChecked = true;
                int alpha = (sw.getPixel(Math.min(w / 2, sw.getWidth() - 1),
                        Math.min(h / 2, sw.getHeight() - 1)) >>> 24);
                forceAlpha = (alpha == 0);
            }
            byte[] arr = buf.array();
            if (forceAlpha) {
                for (int i = 3; i < payloadLen; i += 4) arr[i] = (byte) 0xFF;
            }
            try {
                out.writeInt(MAGIC_RGBA);
                out.writeInt(sw.getWidth());
                out.writeInt(sw.getHeight());
                out.writeInt(sw.getWidth() * sw.getHeight() * 4);
                out.write(arr, 0, sw.getWidth() * sw.getHeight() * 4);
                out.flush();
            } catch (Throwable io) {
                log("输出断开，退出会话 (" + io.getMessage() + ")");
                return;
            }
            if (sw != shot) sw.recycle();
            shot.recycle();

            long cost = System.nanoTime() - t0;
            long sleepMs = (frameIntervalNs - cost) / 1_000_000L;
            if (sleepMs > 1) Thread.sleep(sleepMs);
        }
    }

    private static void run(int w, int h, int fps) throws Throwable {
        ShotCaptor captor = createCaptor();
        if (captor == null) {
            log("SurfaceControl.screenshot 反射失败（无可用签名）");
            System.exit(4);
        }
        streamFrames(captor, w, h, fps, new FileOutputStream(FileDescriptor.out));
    }

    /** 用 `wm size` 探测主屏物理分辨率。 */
    private static int[] detectDisplaySize() {
        try {
            Process p = new ProcessBuilder("wm", "size").redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            String last = null;
            while ((line = r.readLine()) != null) {
                if (line.contains("size")) last = line;
            }
            p.waitFor();
            if (last != null) {
                String s = last.substring(last.lastIndexOf(' ') + 1).trim();
                int x = s.indexOf('x');
                if (x > 0) {
                    return new int[]{
                            Integer.parseInt(s.substring(0, x)),
                            Integer.parseInt(s.substring(x + 1))};
                }
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static void log(String msg) {
        System.err.println("[CaptureServer] " + msg);
        System.err.flush();
    }

    // ==================================================================
    // H.264 硬件编码器（byteBuffer 输入模式，不依赖 Surface/EGL）
    // ==================================================================

    private static final class H264Encoder {
        private final MediaCodec codec;
        private final int width;
        private final int height;
        private final ByteBuffer[] inputBuffers;
        private final ByteBuffer[] outputBuffers;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private byte[] spsPps; // 缓存的 SPS/PPS（从 CSD 提取，作为流头）

        static H264Encoder tryCreate(int w, int h, int fps) {
            // MediaCodec 在 app_process 裸进程环境可能卡死（binder 等待无 Looper），
            // 必须在独立线程初始化 + 超时保护，失败立即回退 RGBA，不能拖死守护进程。
            final H264Encoder[] result = new H264Encoder[1];
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        MediaFormat format = MediaFormat.createVideoFormat(MIME_AVC, w, h);
                        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                        format.setInteger(MediaFormat.KEY_BIT_RATE, H264_BITRATE);
                        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, IFRAME_INTERVAL_S);

                        MediaCodec codec = MediaCodec.createEncoderByType(MIME_AVC);
                        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                        codec.start();
                        result[0] = new H264Encoder(codec, w, h);
                    } catch (Throwable t) {
                        log("H264 硬编码器初始化失败: " + t.getMessage());
                        result[0] = null;
                    }
                }
            }, "H264EncInit");
            t.setDaemon(true);
            t.start();
            try {
                t.join(3000); // 3 秒超时
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (t.isAlive()) {
                log("H264 硬编码器初始化超时（app_process 环境不支持），回退 RGBA");
                // 线程仍卡在 MediaCodec 调用里，无法安全中断，标记放弃，让其自然超时
                t.interrupt();
                return null;
            }
            if (result[0] == null) {
                log("H264 硬编码器不可用，回退 RGBA 裸帧");
            }
            return result[0];
        }

        private H264Encoder(MediaCodec codec, int w, int h) {
            this.codec = codec;
            this.width = w;
            this.height = h;
            // API 21+ getInputBuffers 仍可用但已废弃；此处兼容旧 ROM，运行时可能抛异常则回退。
            ByteBuffer[] in = null;
            ByteBuffer[] out = null;
            try {
                in = codec.getInputBuffers();
                out = codec.getOutputBuffers();
            } catch (Throwable ignore) {
            }
            this.inputBuffers = in;
            this.outputBuffers = out;
        }

        /**
         * 编码一帧 Bitmap（转为 YUV420 喂入），返回 Annex-B 访问单元（SPS/PPS 首次一并附带）。
         * 失败返回 null。
         */
        byte[] encodeFrame(Bitmap bmp, boolean forceKeyFrame) {
            try {
                // 1) 找输入缓冲
                int inIndex = codec.dequeueInputBuffer(10_000);
                if (inIndex < 0) return null;

                ByteBuffer input;
                if (inputBuffers != null) {
                    input = inputBuffers[inIndex];
                } else {
                    input = codec.getInputBuffer(inIndex);
                }
                if (input == null) return null;

                input.clear();
                byte[] yuv = bitmapToNv12(bmp);
                if (yuv == null) return null;
                input.put(yuv);

                long pts = System.nanoTime() / 1000;
                int flags = forceKeyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                codec.queueInputBuffer(inIndex, 0, yuv.length, pts, flags);

                // 2) 取输出
                java.io.ByteArrayOutputStream annexB = new java.io.ByteArrayOutputStream();
                long deadline = System.currentTimeMillis() + 100;
                while (System.currentTimeMillis() < deadline) {
                    int outIndex = codec.dequeueOutputBuffer(info, 10_000);
                    if (outIndex >= 0) {
                        ByteBuffer out;
                        if (outputBuffers != null) {
                            out = outputBuffers[outIndex];
                        } else {
                            out = codec.getOutputBuffer(outIndex);
                        }
                        if (out != null) {
                            byte[] chunk = new byte[info.size];
                            out.position(info.offset);
                            out.get(chunk, 0, info.size);
                            annexB.write(chunk, 0, chunk.length);
                        }
                        codec.releaseOutputBuffer(outIndex, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            // CSD：缓存 SPS/PPS，作为流头在下一个 I 帧前发送
                            spsPps = annexB.toByteArray();
                            annexB.reset();
                        }
                    } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat f = codec.getOutputFormat();
                        ByteBuffer csd0 = f.getByteBuffer("csd-0");
                        ByteBuffer csd1 = f.getByteBuffer("csd-1");
                        if (csd0 != null) {
                            byte[] sps = new byte[csd0.remaining()];
                            csd0.get(sps);
                            ByteArrayWith4 startSps = prependStartCode(sps);
                            ByteArrayWith4 startPps = csd1 != null ? prependStartCode(readBytes(csd1)) : null;
                            java.io.ByteArrayOutputStream csd = new java.io.ByteArrayOutputStream();
                            csd.write(startSps.data);
                            if (startPps != null) csd.write(startPps.data);
                            spsPps = csd.toByteArray();
                        }
                    } else if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break;
                    }
                }

                byte[] frame = annexB.toByteArray();
                if (frame.length == 0) return null;

                // 3) 若是 I 帧（或首帧），把缓存的 SPS/PPS 前置
                boolean hasIdr = containsIdr(frame);
                byte[] result;
                if (spsPps != null && spsPps.length > 0 && (forceKeyFrame || hasIdr)) {
                    result = concat(spsPps, frame);
                    // 只前置一次，后续 I 帧由 encoder 自带 SPS/PPS（若 output format 里带）
                } else {
                    result = frame;
                }
                return result;
            } catch (Throwable t) {
                log("H264 编码异常: " + t.getMessage());
                return null;
            }
        }

        void release() {
            try {
                codec.stop();
                codec.release();
            } catch (Throwable ignore) {
            }
        }

        private static byte[] readBytes(ByteBuffer bb) {
            byte[] b = new byte[bb.remaining()];
            bb.get(b);
            return b;
        }

        private static final class ByteArrayWith4 {
            final byte[] data;
            ByteArrayWith4(byte[] d) {
                this.data = d;
            }
        }

        private static ByteArrayWith4 prependStartCode(byte[] nal) {
            byte[] out = new byte[nal.length + 4];
            out[0] = 0; out[1] = 0; out[2] = 0; out[3] = 1;
            System.arraycopy(nal, 0, out, 4, nal.length);
            return new ByteArrayWith4(out);
        }

        private static byte[] concat(byte[] a, byte[] b) {
            byte[] out = new byte[a.length + b.length];
            System.arraycopy(a, 0, out, 0, a.length);
            System.arraycopy(b, 0, out, a.length, b.length);
            return out;
        }

        private static boolean containsIdr(byte[] annexB) {
            for (int i = 0; i + 4 < annexB.length; i++) {
                if (annexB[i] == 0 && annexB[i + 1] == 0) {
                    int nalType;
                    if (annexB[i + 2] == 1) nalType = annexB[i + 3] & 0x1F;
                    else if (annexB[i + 2] == 0 && annexB[i + 3] == 1) nalType = annexB[i + 4] & 0x1F;
                    else continue;
                    if (nalType == 5) return true;
                }
            }
            return false;
        }

        /** 将 ARGB_8888 Bitmap 转为 NV12（Y + 交错 UV）。 */
        private byte[] bitmapToNv12(Bitmap bmp) {
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] argb = new int[w * h];
            bmp.getPixels(argb, 0, w, 0, 0, w, h);

            int ySize = w * h;
            int uvSize = (w / 2) * (h / 2) * 2;
            byte[] nv12 = new byte[ySize + uvSize];

            int yIndex = 0;
            int uvIndex = ySize;
            for (int j = 0; j < h; j++) {
                for (int i = 0; i < w; i++) {
                    int c = argb[j * w + i];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    int y = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                    nv12[yIndex++] = (byte) clamp(y);
                    if ((j % 2 == 0) && (i % 2 == 0)) {
                        int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                        int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                        nv12[uvIndex++] = (byte) clamp(u);
                        nv12[uvIndex++] = (byte) clamp(v);
                    }
                }
            }
            return nv12;
        }

        private static int clamp(int v) {
            return v < 0 ? 0 : (v > 255 ? 255 : v);
        }
    }
}
