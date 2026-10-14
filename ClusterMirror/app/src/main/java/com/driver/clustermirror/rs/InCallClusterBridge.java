package com.driver.clustermirror.rs;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

/**
 * 长安飞鱼OS 仪表盘投影激活桥（InCallClusterBridge，Java 移植版）。
 *
 * 来源：从 UNI-V 官方飞屏盒子逆向，原实现见 DiPlay 工程
 * `common/.../InCallClusterBridge.kt`。作用：在不启动车机自带高德的情况下，
 * 通过 incall 交互服务完成"开启仪表盘投影"握手，使仪表盘辅助屏(display 1)
 * 被注册/激活，之后第三方应用才能把画面投上去。
 *
 * 结构（对齐参考盒子）：
 *   openProjection() = E0(广播序列) + Z(CarProperty) + J0(binder 绑定) -> G0(注册+保持)。
 *
 * 全部调用 best-effort：失败只记日志、绝不抛出，不影响主投屏流程。
 * 部分步骤（CarProperty、binder 事务）可能需要系统签名才被车机接受；
 * 广播部分（10019/10116/10117）普通应用即可发送。
 */
public final class InCallClusterBridge {
    private static final String TAG = "ClusterMirror/InCallBridge";

    // ---- 服务目标（来自参考盒子）----
    private static final String PKG_INCALL = "com.incall.interactive";
    private static final String SERVICE_ACTION = "com.incall.double.INTERACTIVE_SERVICE";
    private static final String SERVICE_CLASS = "com.incall.interactive.service.DoubleInteractiveService";
    private static final String BINDER_TOKEN = "com.incall.serversdk.interactive.IDouInteractiveManager";
    private static final String CALLBACK_TOKEN = "com.incall.serversdk.interactive.callback.INavigateCallback";

    // ---- 广播 extras（解密获得）----
    private static final String ACTION_AUTONAVI = "AUTONAVI_STANDARD_BROADCAST_SEND";
    private static final String EXTRA_KEY_TYPE = "KEY_TYPE";
    private static final String EXTRA_STATE = "EXTRA_STATE";
    private static final String EXTRA_CROSS_MAP = "EXTRA_CROSS_MAP";
    private static final String EXTRA_OPERATE = "EXTSCREEN_OPERATE_TYPE";
    private static final String EXTRA_STATUS = "EXTSCREEN_STATUS_INFO";
    private static final String EXTRA_WINDOW = "EXTSCREEN_WINDOW_INFO";
    private static final String EXTRA_MODE = "EXTSCREEN_MODE_INFO";

    // ---- 接收 10116/10117 扩展屏广播的包 ----
    private static final String[] EXTERNAL_SCREEN_PKGS = {
            "com.incall.interactive",
            "com.iflytek.autofly.launcher",
            "com.iflytek.autofly.applet",
            "com.incall.naviadapter",
    };

    // ---- CarProperty id（解密：setIntProperty(557855845, 0, 3) 等）----
    private static final int CAR_PROP_SOURCE = 557855845;
    private static final int CAR_PROP_MODE = 557855847;

    // ---- 参考盒子的时序 ----
    private static final long[] OPEN_RETRY_DELAYS = {80, 180, 420, 900, 1600, 2400, 3600, 5200, 7600};
    private static final long[] HOLD_RETRY_DELAYS = {80, 180, 420};
    private static final int[] SOURCE_SWITCH_DELAYS = {250, 1200, 2200, 3500};
    private static final int[] STATE_LADDER =
            {49, 3, 50, 311, 2001, 15, 116, 319, 3025, 46, -1, 200, 417};

    private static Context sContext;
    private static boolean sBound;
    private static IBinder sBinder;
    private static boolean sCallbackRegistered;
    private static boolean sOpenState;
    private static int sGeneration;
    private static final Handler sHandler = new Handler(Looper.getMainLooper());
    private static final Object sToken = new Object();

    private InCallClusterBridge() {
    }

    /** incall 交互服务是否存在于本车机。 */
    public static boolean isAvailable(Context context) {
        try {
            context.getPackageManager().getApplicationInfo(PKG_INCALL, 0);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "incall.interactive not installed: " + e.getMessage());
            return false;
        }
    }

    /** 开启仪表盘投影（完整 E0+Z+J0/G0 序列）。立即返回，握手在后台继续。 */
    public static void openProjection(Context context) {
        sContext = context.getApplicationContext();
        sHandler.removeCallbacksAndMessages(sToken);
        sGeneration++;
        sOpenState = true;
        runOpenBroadcastSide();
        ensureBound();
        if (sBinder != null) runOpenLocked();
    }

    /** 停止当前握手（停止投屏时调用，best-effort）。 */
    public static void cancel() {
        sHandler.removeCallbacksAndMessages(sToken);
        sGeneration++;
        sOpenState = false;
        if (sBound && sContext != null) {
            try {
                sContext.unbindService(sConnection);
            } catch (IllegalArgumentException ignore) {
            }
        }
        sBound = false;
        sBinder = null;
        sCallbackRegistered = false;
    }

    // ------------------------------------------------------------------
    // 绑定 incall 服务
    // ------------------------------------------------------------------

    private static void ensureBound() {
        if (sBound && sBinder != null) return;
        if (sBound && sBinder == null) {
            try {
                if (sContext != null) sContext.unbindService(sConnection);
            } catch (IllegalArgumentException ignore) {
            }
            sBound = false;
        }
        if (sBound) return;
        if (sContext == null) return;
        Intent intent = new Intent(SERVICE_ACTION)
                .setComponent(new ComponentName(PKG_INCALL, SERVICE_CLASS));
        try {
            sBound = sContext.bindService(intent, sConnection, Context.BIND_AUTO_CREATE);
            Log.i(TAG, "bindService -> " + sBound);
        } catch (RuntimeException e) {
            sBound = false;
            Log.w(TAG, "bindService failed", e);
        }
    }

    private static final ServiceConnection sConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            Log.i(TAG, "service connected: " + name);
            sBinder = service;
            sBound = true;
            if (sOpenState) runOpenLocked();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            Log.w(TAG, "service disconnected: " + name);
            sBinder = null;
            sBound = false;
            sCallbackRegistered = false;
        }
    };

    // ---- 真实 INavigateCallback stub（与参考盒子一致）----
    private static final IBinder sNavigateCallback = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws android.os.RemoteException {
            switch (code) {
                case 1598968902: { // INTERFACE_TRANSACTION
                    if (reply != null) reply.writeString(CALLBACK_TOKEN);
                    return true;
                }
                case 1:
                case 2: {
                    data.enforceInterface(CALLBACK_TOKEN);
                    int value = data.readInt();
                    Log.i(TAG, "INavigateCallback code=" + code + " value=" + value);
                    if (reply != null) reply.writeNoException();
                    return true;
                }
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    // ------------------------------------------------------------------
    // E0 广播半边：F0 + A0 状态阶梯 + p0 源切换 + Z + J0
    // ------------------------------------------------------------------

    private static void runOpenBroadcastSide() {
        final int gen = sGeneration;
        logSeq(gen, "E0: F0 + A0 state ladder + p0 + Z + J0");
        clearScreenOpen();
        long t = 0L;
        for (int s : STATE_LADDER) {
            final long at = t;
            final int state = s;
            sHandler.postAtTime(new Runnable() {
                @Override
                public void run() {
                    if (gen != sGeneration) return;
                    broadcastSource(state);
                    if (state == -1) broadcastStatusOpen();
                }
            }, sToken, SystemClock.uptimeMillis() + at);
            t += 90L;
        }
        broadcastSource(9);
        for (int i = 0; i < SOURCE_SWITCH_DELAYS.length; i++) {
            final int idx = i;
            final long d = SOURCE_SWITCH_DELAYS[i];
            sHandler.postAtTime(new Runnable() {
                @Override
                public void run() {
                    if (gen != sGeneration) return;
                    broadcastSource(idx == 0 ? 12 : 40);
                }
            }, sToken, SystemClock.uptimeMillis() + d);
        }
        setCarProperties();
        // 注意：开投影序列不含延迟 D0(0)；D0(0) 是关闭侧信号，加了会导致投影几秒后消失。
    }

    // ------------------------------------------------------------------
    // G0 binder 半边：注册回调 + F0 + 9 + 保持
    // ------------------------------------------------------------------

    private static void runOpenLocked() {
        final IBinder b = sBinder;
        if (b == null) return;
        final int gen = sGeneration;
        logSeq(gen, "G0: register + F0 + 9 + n0(F0) + C0(1) + C0(3) + Z + tx2 + hold");
        registerCallback(b);
        clearScreenOpen();
        broadcastSource(9);
        repeatAt(OPEN_RETRY_DELAYS, new Runnable() {
            @Override
            public void run() {
                if (gen != sGeneration) return;
                if (!alive()) return;
                clearScreenOpen();
            }
        });
        setMode(1);
        setMode(3);
        setCarProperties();
        sHandler.postAtTime(new Runnable() {
            @Override
            public void run() {
                if (gen != sGeneration) return;
                if (!alive()) return;
                boolean ok = txWrite(b, 2, new int[]{1});
                logSeq(gen, "tx2[1] -> " + ok);
            }
        }, sToken, SystemClock.uptimeMillis() + 90L);
        repeatAt(HOLD_RETRY_DELAYS, new Runnable() {
            @Override
            public void run() {
                if (gen != sGeneration) return;
                if (!alive()) return;
                clearScreenOpen();
                setMode(3);
                setCarProperties();
            }
        });
    }

    // ------------------------------------------------------------------
    // 构件
    // ------------------------------------------------------------------

    private static boolean alive() {
        IBinder b = sBinder;
        if (b == null || !b.isBinderAlive()) {
            sBinder = null;
            ensureBound();
            return sBinder != null;
        }
        return true;
    }

    private static void logSeq(int gen, String msg) {
        Log.i(TAG, "[seq " + gen + "] " + msg);
    }

    private static void registerCallback(IBinder b) {
        boolean ok = txBinder(b, 29, sNavigateCallback);
        sCallbackRegistered = ok;
        logSeq(sGeneration, "registerCallback tx29(INavigateCallback) -> " + ok);
    }

    private static void setMode(int mode) {
        IBinder b = sBinder;
        if (b == null) return;
        txWrite(b, 21, new int[]{1, 0});
        txWrite(b, 8, new int[]{mode, 0});
        txWrite(b, 1, new int[]{0});
        logSeq(sGeneration, "setMode(" + mode + ") done");
    }

    /** F0：开投影用扩展屏清屏 —— 10116 op=0 mode=2 + 10117 status=0 mode=2 发到全部 4 个包。 */
    private static void clearScreenOpen() {
        broadcastOperateAll(0, 2);
        broadcastStatusAll(0, 2);
    }

    private static void broadcastSource(int state) {
        Context ctx = sContext;
        if (ctx == null) return;
        Intent intent = new Intent(ACTION_AUTONAVI);
        intent.setPackage(PKG_INCALL);
        intent.putExtra(EXTRA_KEY_TYPE, 10019);
        intent.putExtra(EXTRA_STATE, state);
        intent.putExtra(EXTRA_CROSS_MAP, -1);
        intent.addFlags(0x1000000);
        try {
            ctx.sendBroadcast(intent);
            logSeq(sGeneration, "broadcast 10019 state=" + state);
        } catch (Throwable t) {
            Log.w(TAG, "broadcast 10019 state=" + state + " failed", t);
        }
    }

    private static void broadcastOperateAll(int op, int mode) {
        for (String pkg : EXTERNAL_SCREEN_PKGS) broadcastOperateTo(pkg, op, mode);
    }

    private static void broadcastOperateTo(String pkg, int op, int mode) {
        Context ctx = sContext;
        if (ctx == null) return;
        Intent intent = new Intent(ACTION_AUTONAVI);
        intent.setPackage(pkg);
        intent.putExtra(EXTRA_KEY_TYPE, 10116);
        intent.putExtra(EXTRA_OPERATE, op);
        intent.putExtra(EXTRA_WINDOW, 1001);
        intent.putExtra(EXTRA_MODE, mode);
        intent.addFlags(0x1000000);
        try {
            ctx.sendBroadcast(intent);
            logSeq(sGeneration, "broadcast 10116 op=" + op + " mode=" + mode + " -> " + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "broadcast 10116 -> " + pkg + " failed", t);
        }
    }

    private static void broadcastStatusAll(int status, int mode) {
        for (String pkg : EXTERNAL_SCREEN_PKGS) broadcastStatusTo(pkg, status, mode);
    }

    private static void broadcastStatusOpen() {
        broadcastStatusAll(0, 2);
    }

    private static void broadcastStatusTo(String pkg, int status, int mode) {
        Context ctx = sContext;
        if (ctx == null) return;
        Intent intent = new Intent(ACTION_AUTONAVI);
        intent.setPackage(pkg);
        intent.putExtra(EXTRA_KEY_TYPE, 10117);
        intent.putExtra(EXTRA_STATUS, status);
        intent.putExtra(EXTRA_WINDOW, 1001);
        intent.putExtra(EXTRA_MODE, mode);
        intent.addFlags(0x1000000);
        try {
            ctx.sendBroadcast(intent);
            logSeq(sGeneration, "broadcast 10117 status=" + status + " mode=" + mode + " -> " + pkg);
        } catch (Throwable t) {
            Log.w(TAG, "broadcast 10117 -> " + pkg + " failed", t);
        }
    }

    /** Car.createCar(ctx).getCarManager("instrument_panel").setIntProperty(...) —— 反射，非系统应用不硬失败。 */
    private static void setCarProperties() {
        Context ctx = sContext;
        if (ctx == null) return;
        try {
            Class<?> carClass = Class.forName("android.car.Car");
            Object car = carClass.getMethod("createCar", Context.class).invoke(null, ctx);
            if (car == null) return;
            Object manager = carClass.getMethod("getCarManager", String.class).invoke(car, "instrument_panel");
            if (manager == null) return;
            manager.getClass().getMethod("setIntProperty",
                    int.class, int.class, int.class)
                    .invoke(manager, CAR_PROP_SOURCE, 0, 3);
            manager.getClass().getMethod("setIntProperty",
                    int.class, int.class, int.class)
                    .invoke(manager, CAR_PROP_MODE, 0, 1);
            logSeq(sGeneration, "CarProperty setIntProperty(557855845,3)/(557855847,1) ok");
        } catch (Exception e) {
            Log.w(TAG, "CarProperty set failed (non-system app likely)", e);
        }
    }

    // ------------------------------------------------------------------
    // 原生 Binder 事务（IDouInteractiveManager）
    // ------------------------------------------------------------------

    private static boolean txWrite(IBinder b, int code, int[] ints) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BINDER_TOKEN);
            for (int v : ints) data.writeInt(v);
            boolean ok = b.transact(code, data, reply, 0);
            try {
                reply.readException();
            } catch (Exception ignore) {
            }
            return ok;
        } catch (Exception e) {
            Log.w(TAG, "tx" + code + " failed", e);
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static boolean txBinder(IBinder b, int code, IBinder callback) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BINDER_TOKEN);
            data.writeStrongBinder(callback);
            boolean ok = b.transact(code, data, reply, 0);
            try {
                reply.readException();
            } catch (Exception ignore) {
            }
            return ok;
        } catch (Exception e) {
            Log.w(TAG, "tx" + code + " binder failed", e);
            return false;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static void repeatAt(long[] delays, Runnable action) {
        for (long d : delays) {
            sHandler.postAtTime(action, sToken, SystemClock.uptimeMillis() + d);
        }
    }
}
