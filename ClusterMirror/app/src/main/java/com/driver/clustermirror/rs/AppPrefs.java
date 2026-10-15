package com.driver.clustermirror.rs;

import android.content.Context;
import android.content.SharedPreferences;

/** 简单偏好存储。 */
public final class AppPrefs {
    private static final String FILE = "cluster_mirror_prefs";
    private static final String KEY_AUTOSTART = "autostart";
    private static final String KEY_CLUSTER_DISPLAY_ID = "cluster_display_id";
    private static final String KEY_ENGINE = "engine"; // auto / direct / media_projection

    private AppPrefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean isAutoStart(Context c) {
        return sp(c).getBoolean(KEY_AUTOSTART, false);
    }

    public static void setAutoStart(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_AUTOSTART, v).apply();
    }

    public static int getClusterDisplayId(Context c) {
        return sp(c).getInt(KEY_CLUSTER_DISPLAY_ID, -1);
    }

    public static void setClusterDisplayId(Context c, int id) {
        sp(c).edit().putInt(KEY_CLUSTER_DISPLAY_ID, id).apply();
    }

    /** engine 取值：auto / direct / media_projection */
    public static String getEngine(Context c) {
        // 说明：v1.32-t2 期间这里曾把 root_socket/root_stream/auto 强制归为 direct，
        // 以验证"安全虚拟显示"。自 v1.33（JPEG 版）起恢复为"尊重用户选择"，
        // 默认 auto 仍走守护进程（JPEG 由守护进程提供）。
        // 想复测 T2，在界面上手动选「直连镜像」即可。
        return sp(c).getString(KEY_ENGINE, "auto");
    }

    public static void setEngine(Context c, String engine) {
        sp(c).edit().putString(KEY_ENGINE, engine).apply();
    }

    // ------------------------------------------------------------------
    // 直绘 Surface 开关（验证 TextureView Surface 层能否上屏）
    // ------------------------------------------------------------------
    private static final String KEY_DIRECT_SURFACE = "use_direct_surface";

    /** 是否用 TextureView Surface 直绘（true）还是普通 View 软绘（false）。 */
    public static boolean useDirectSurface(Context c) {
        return sp(c).getBoolean(KEY_DIRECT_SURFACE, false);
    }

    public static void setUseDirectSurface(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_DIRECT_SURFACE, v).apply();
    }

    /** 是否已获得直连镜像所需权限(CAPTURE_VIDEO_OUTPUT，需 priv-app 安装)。 */
    public static boolean hasCapturePermission(Context c) {
        return hasPermission(c, "android.permission.CAPTURE_VIDEO_OUTPUT");
    }

    /** T2：是否已获得"安全虚拟显示"所需权限(CAPTURE_SECURE_VIDEO_OUTPUT，需 priv-app 安装 + 白名单)。 */
    public static boolean hasSecureCapturePermission(Context c) {
        return hasPermission(c, "android.permission.CAPTURE_SECURE_VIDEO_OUTPUT");
    }

    /**
     * 查签名/特权权限的真实授予状态。
     * 优先用 checkSelfPermission；对 signature|privileged 权限，部分定制 ROM 会误报 DENIED，
     * 此时回退用 PackageManager.getPackageInfo().requestedPermissionsFlags 查真实授予状态。
     */
    private static boolean hasPermission(Context c, String perm) {
        try {
            if (c.checkSelfPermission(perm)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return true;
            }
        } catch (Throwable ignore) {
        }
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(
                    c.getPackageName(), android.content.pm.PackageManager.GET_PERMISSIONS);
            if (pi != null && pi.requestedPermissions != null) {
                for (int i = 0; i < pi.requestedPermissions.length; i++) {
                    if (perm.equals(pi.requestedPermissions[i])) {
                        if ((pi.requestedPermissionsFlags[i]
                                & android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 仪表盘镜像画面裁剪（四边各裁多少像素，先裁后铺满渲染）
    // ------------------------------------------------------------------
    private static final String KEY_CROP_LEFT = "crop_left";
    private static final String KEY_CROP_TOP = "crop_top";
    private static final String KEY_CROP_RIGHT = "crop_right";
    private static final String KEY_CROP_BOTTOM = "crop_bottom";

    public static int getCropLeft(Context c) {
        return sp(c).getInt(KEY_CROP_LEFT, 0);
    }

    public static void setCropLeft(Context c, int v) {
        sp(c).edit().putInt(KEY_CROP_LEFT, v).apply();
    }

    public static int getCropTop(Context c) {
        return sp(c).getInt(KEY_CROP_TOP, 0);
    }

    public static void setCropTop(Context c, int v) {
        sp(c).edit().putInt(KEY_CROP_TOP, v).apply();
    }

    public static int getCropRight(Context c) {
        return sp(c).getInt(KEY_CROP_RIGHT, 0);
    }

    public static void setCropRight(Context c, int v) {
        sp(c).edit().putInt(KEY_CROP_RIGHT, v).apply();
    }

    public static int getCropBottom(Context c) {
        return sp(c).getInt(KEY_CROP_BOTTOM, 0);
    }

    public static void setCropBottom(Context c, int v) {
        sp(c).edit().putInt(KEY_CROP_BOTTOM, v).apply();
    }
}
