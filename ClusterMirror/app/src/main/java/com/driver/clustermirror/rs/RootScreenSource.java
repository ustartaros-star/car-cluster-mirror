package com.driver.clustermirror.rs;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Root 截屏引擎：通过 su 执行系统 screencap，把中控主屏实时帧（PNG 字节流）
 * 交给镜像渲染路径。用于替代被 ROM 屏蔽的 MediaProjection（应用级捕获为黑帧）。
 *
 * 说明：MediaProjection 在部分车机 ROM 上对非特权 uid 的屏幕捕获被屏蔽（返回黑帧），
 * 而系统 screencap（shell/root 身份）正常。因此改为以 root 身份调系统 screencap。
 *
 * 支持两种 su：
 *  1) 免密 su（部分 root 车机默认允许）—— 直接 su -c "screencap -p -"
 *  2) 带密码 su（本车机 adb root 密码 adb36987）—— 交互式向 su stdin 写密码
 *     再执行命令。
 *
 * 帧率说明：PNG 编解码开销大，约 2~5fps；仅用于验证"有内容的帧 → 仪表盘显示"
 * 最后一公里。验证通过后再升级到 fb0 直读（15~30fps）。
 */
public final class RootScreenSource {
    private static final String TAG = "ClusterMirror/RootCap";

    /** 车机 adb/root 密码（可在安装脚本中修改）。 */
    public static final String ROOT_PASSWORD = "adb36987";

    /** 兼容常见 su 路径。 */
    private static final String[] SU_PATHS = {
            "/system/xbin/su", "/system/bin/su", "/sbin/su", "/su/bin/su",
    };

    private RootScreenSource() {
    }

    /** 探测可用的 su 绝对路径；找不到返回 "su"（依赖 PATH）。 */
    public static String findSu() {
        for (String p : SU_PATHS) {
            if (new java.io.File(p).exists()) return p;
        }
        return "su";
    }

    /**
     * 截取一帧主屏，返回 Bitmap；失败返回 null。
     * 优先免密 su；若输出异常（被拒/需要密码），回退交互式带密码 su。
     */
    public static Bitmap captureFrame() {
        Bitmap bmp = captureWithSu(null);          // 免密尝试
        if (bmp != null) return bmp;
        bmp = captureWithSu(ROOT_PASSWORD);        // 带密码回退
        if (bmp != null) return bmp;
        return null;
    }

    /** 用 su 执行 "screencap -p -"，读 stdout 的 PNG 字节流解码。 */
    private static Bitmap captureWithSu(String password) {
        String su = findSu();
        try {
            ProcessBuilder pb;
            if (password == null) {
                pb = new ProcessBuilder(su, "-c", "screencap -p -");
            } else {
                // 交互式 su：先写密码再执行命令
                pb = new ProcessBuilder(su);
            }
            pb.redirectErrorStream(false);
            Process proc = pb.start();

            if (password != null) {
                OutputStream os = proc.getOutputStream();
                os.write((password + "\n").getBytes("UTF-8"));
                os.write("screencap -p -\n".getBytes("UTF-8"));
                os.flush();
            }

            // 读 stdout（PNG 字节）
            InputStream is = proc.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(1024 * 512);
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            int exit = proc.waitFor();
            byte[] png = baos.toByteArray();

            if (png.length == 0) {
                Log.w(TAG, "screencap empty output (su=" + su + ", pwd=" + (password != null) + ") exit=" + exit);
                return null;
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) {
                Log.w(TAG, "PNG decode failed (su=" + su + ", pwd=" + (password != null) + ") bytes=" + png.length);
                return null;
            }
            return bmp;
        } catch (Throwable t) {
            Log.w(TAG, "captureWithSu(" + (password != null) + ") failed: " + t.getMessage());
            return null;
        }
    }
}
