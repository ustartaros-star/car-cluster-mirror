package com.driver.clustermirror.rs;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机自启：系统启动完成后，若开启了“开机自动进入”，则拉起控制面板。
 * 说明：由于 Android 的安全限制，媒体投影授权必须由用户在界面上确认一次；
 * 本广播只负责开机后自动把控制面板带到前台，方便用户一键继续投屏。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        if (!AppPrefs.isAutoStart(context)) return;

        Intent it = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_AUTOSTART, true);
        try {
            context.startActivity(it);
        } catch (Throwable t) {
            // 部分系统限制后台启动 Activity，忽略，用户可手动打开
        }
    }
}
