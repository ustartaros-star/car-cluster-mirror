package com.driver.clustermirror.rs;

import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;

/**
 * 守护进程开关：通过 su 执行 init 的 setprop ctl.stop/ctl.start 控制 root 守护进程。
 *
 * 守护进程（CaptureServer socket 模式）由 init.rc 以 root 身份开机启动，服务名 clustermirror。
 * 停止：setprop ctl.stop clustermirror；启动：setprop ctl.start clustermirror。
 * 这两条需要 root/system 权限，故经 su 执行。本车机 su 为交互式（需先写密码）。
 */
public final class DaemonController {
    private static final String TAG = "ClusterMirror/Daemon";
    private static final String SERVICE_NAME = "clustermirror";
    private static final String ROOT_PASSWORD = RootScreenSource.ROOT_PASSWORD;

    public interface Callback {
        void onResult(boolean ok, String msg);
    }

    private DaemonController() {
    }

    /** 停止守护进程。 */
    public static void stop(final Callback cb) {
        exec("setprop ctl.stop " + SERVICE_NAME, cb);
    }

    /** 启动守护进程。 */
    public static void start(final Callback cb) {
        exec("setprop ctl.start " + SERVICE_NAME, cb);
    }

    private static void exec(final String cmd, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String su = RootScreenSource.findSu();
                Process proc = null;
                try {
                    ProcessBuilder pb = new ProcessBuilder(su);
                    pb.redirectErrorStream(true);
                    proc = pb.start();

                    // 交互式 su：先写密码，再写命令
                    OutputStream os = proc.getOutputStream();
                    os.write((ROOT_PASSWORD + "\n").getBytes("UTF-8"));
                    os.write((cmd + "\n").getBytes("UTF-8"));
                    os.write("exit\n".getBytes("UTF-8"));
                    os.flush();
                    os.close();

                    // 读输出（含错误）
                    InputStream is = proc.getInputStream();
                    StringBuilder sb = new StringBuilder();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        sb.append(new String(buf, 0, n, "UTF-8"));
                    }
                    int exit = proc.waitFor();
                    String out = sb.toString().trim();
                    boolean ok = exit == 0;
                    Log.i(TAG, "exec [" + cmd + "] exit=" + exit + " out=" + out);
                    if (cb != null) cb.onResult(ok, out);
                } catch (Throwable t) {
                    Log.e(TAG, "exec failed: " + t.getMessage());
                    if (cb != null) cb.onResult(false, t.getMessage());
                } finally {
                    if (proc != null) {
                        try {
                            proc.destroy();
                        } catch (Throwable ignore) {
                        }
                    }
                }
            }
        }, "DaemonCtrl").start();
    }
}
