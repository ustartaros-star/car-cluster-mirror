package com.driver.clustermirror.rs;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import android.view.Surface;

import java.nio.ByteBuffer;

/**
 * 前台服务：把车机主屏(前台任意应用)整屏镜像到仪表盘辅助屏。
 *
 * 两种投屏引擎，画面均输出到 ImageReader，再经普通 View(MirrorFrameView) 的 onDraw 绘制：
 *
 * 1) 直连镜像(direct)：DisplayManager.createVirtualDisplay(…, VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ImageReader.surface)。
 *    需 CAPTURE_VIDEO_OUTPUT 权限(signature|privileged，priv-app 安装)。
 * 2) 媒体投影(media_projection)：MediaProjection 授权后 createVirtualDisplay(…, ImageReader.surface)。普通安装可用。
 *
 * 画面承载用“普通 View”而非 TextureView——关键实测结论：
 *   UNI-V 仪表盘 HDMI 转发管线对普通 View 的窗口显示列表(如诊断占位 TextView)是放行的，
 *   而对 TextureView/SurfaceView 的独立 Surface 层不可靠（v1.14 已把帧渲染进 TextureView，
 *   但物理仪表盘仍只显示占位文字）。因此改由 MirrorFrameView.onDraw 用 Canvas 绘制主屏帧，
 *   走与占位文字完全相同的窗口路径，保证上屏。
 */
public class MirrorService extends Service {
    private static final String TAG = "ClusterMirror/Service";
    private static final String CHANNEL_ID = "cluster_mirror";
    private static final int NOTIF_ID = 1001;

    public static final String ACTION_START = "com.driver.clustermirror.START_MIRROR";
    public static final String ACTION_STOP = "com.driver.clustermirror.STOP_MIRROR";
    public static final String EXTRA_RESULT_CODE = "projection_result_code";
    public static final String EXTRA_PROJECTION_DATA = "projection_data";
    public static final String EXTRA_ENGINE = "engine"; // direct / media_projection
    public static final String ACTION_STATUS = "com.driver.clustermirror.STATUS_CHANGED";
    public static final String EXTRA_RUNNING = "mirror_running";
    public static final String EXTRA_ENGINE_ACTIVE = "engine_active";

    private static volatile boolean sRunning = false;
    private static volatile String sTargetSummary = "";
    private static volatile String sActiveEngine = "none";
    private static volatile MirrorService sInstance;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private MediaProjectionManager mProjectionManager;
    private MediaProjection mProjection;
    private VirtualDisplay mVirtualDisplay;
    private ImageReader mImageReader;
    /** 渲染线程：CPU 拷贝帧不占用主线程，避免拖慢车机中控 UI。 */
    private HandlerThread mRenderThread;
    private Handler mRenderHandler;
    /** 双缓冲：mBackBitmap 由渲染线程写入，mFrontBitmap 由主线程绘制，避免竞争撕裂。 */
    private Bitmap mBackBitmap;
    private volatile Bitmap mFrontBitmap;
    private long mLastFrameRenderMs;
    private boolean mImageCallbackLogged;
    private boolean mFrameRenderedLogged;
    private boolean mFrameErrorLogged;
    private boolean mAlphaForcedLogged;
    /** T2 测试：当前直连镜像是否使用"安全虚拟显示"(VIRTUAL_DISPLAY_FLAG_SECURE)。 */
    private volatile boolean mDirectSecureMode;
    /** T2 测试：安全模式的无帧回退是否已挂（防重复挂）。 */
    private boolean mDirectFallbackArmed;
    /** 复用像素缓冲，避免每帧分配（138 万 int）造成 GC 压力。 */
    private int[] mPixelBuf;
    private static final long FRAME_INTERVAL_MS = 33L; // ~30fps，控制渲染负载，防卡死
    /** 帧内容黑屏检测：周期采样像素统计亮度/黑色占比，区分"画面源黑"与"上屏链路黑"。 */
    private int mFrameSeq;
    private static final int FRAME_CONTENT_CHECK_INTERVAL = 30; // 每 30 帧检测一次

    // ---- Root 截屏引擎（替代被 ROM 屏蔽的 MediaProjection）----
    private HandlerThread mRootThread;
    private Handler mRootHandler;
    private volatile boolean mRootCapturing;
    /** root 截屏循环间隔：PNG 编解码慢，约 2~5fps。 */
    private static final long ROOT_CAPTURE_INTERVAL_MS = 200L;
    private boolean mRootFirstFrameLogged;

    // ---- Root 帧流引擎（app_process + SurfaceControl.screenshot，高性能）----
    private RootStreamSource mRootStream;
    private volatile boolean mRootStreamGotFrame;
    private boolean mRootStreamFallbackDone;
    /** 帧流目标帧率（助手进程限帧）。 */
    private static final int ROOT_STREAM_FPS = 30;

    // ---- Root 守护进程帧流引擎（init.rc 开机启动，App 连本地 socket，免 su）----
    private SocketFrameSource mSocketSource;
    private volatile boolean mSocketGotFrame;
    private boolean mSocketFallbackDone;
    /** 守护进程监听端口（与 CaptureServer socket 模式、init.rc 脚本保持一致）。 */
    private static final int DAEMON_PORT = 24680;

    /** 自动写日志：每 30s 把内存日志刷到 /data/data 下的固定 live 文件(覆盖，有上限)。 */
    private static final long AUTO_LOG_INTERVAL_MS = 30000L;
    private final Runnable mAutoLogRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                DiagnosticExportStore.saveAuto(MirrorService.this, DiagnosticLog.dump());
            } catch (Throwable ignore) {
            }
            mHandler.postDelayed(this, AUTO_LOG_INTERVAL_MS);
        }
    };

    private int mProjectionResultCode;
    private Intent mProjectionData;
    private String mRequestedEngine = "auto";

    private Display mClusterDisplay;
    private Context mClusterContext;
    private ClusterMirrorPresentation mPresentation;
    private MirrorFrameView mFrameView;
    /** 仪表盘 TextureView 的 Surface（H264 硬解输出目标），尚未就绪时为 null。 */
    private volatile Surface mClusterSurface;
    /** 画面调整矩阵（fit 居中 + 用户缩放/平移），在每帧绘制时应用。 */
    private final Matrix mMirrorMatrix = new Matrix();

    /** 裁剪缓存：复用裁剪目标位图，避免每帧 Bitmap.createBitmap 带来的 GC 抖动。 */
    private Bitmap mCropCache;

    /** 仪表投影激活轮询参数（仅兜底 display 缺失的少见情况；UNI-V 上 display 通常已注册）。 */
    private static final int MAX_ACTIVATE_RETRIES = 8;
    private static final long ACTIVATE_RETRY_DELAY_MS = 1000L;
    private final Object mActivationToken = new Object();

    /** 镜像输出分辨率与 dpi：按仪表盘实际分辨率，长边封顶，防止车机合成器过载卡死。 */
    private static final int MAX_MIRROR_LONG_EDGE = 1920;
    private int mMirrorW;
    private int mMirrorH;
    private int mMirrorDpi;
    private String mDirectBlockReason = "";

    public static boolean isRunning() {
        return sRunning;
    }

    public static String getTargetSummary() {
        return sTargetSummary;
    }

    public static String getActiveEngine() {
        return sActiveEngine;
    }

    // ------------------------------------------------------------------
    // T2 测试：结果自报
    // 本车投屏只能在 U 盘模式下进行，而 U 盘模式下【没有 adb】，
    // 所以结果必须能从车机上直接拿走。同时走三条通道：
    //   1) App 界面（状态广播 → 引擎状态行 + 诊断区）
    //   2) 仪表盘占位文字（Presentation）—— 失败时投屏没画面，用户就能看到结论
    //   3) 落盘到外部目录（文件管理器可读，无需 root/adb）：
    //        /sdcard/Android/data/com.driver.clustermirror.rs/files/diagnostic-reports/t2_result.txt
    // ------------------------------------------------------------------
    private static volatile String sT2Result = "";

    /** 供 UI 读取的 T2 阶段性结论（空串表示还没结论）。 */
    public static String getT2Result() {
        return sT2Result;
    }

    /** T2：上报阶段性结论。 */
    private void reportT2(String result) {
        sT2Result = result;
        updateStatus(result);                       // → 仪表盘占位文字 + 诊断日志
        DiagnosticLog.append("[T2-结论] " + result);  // → 便于 collect 脚本抓取
        Intent it = new Intent(ACTION_STATUS);      // → 通知 App 界面刷新
        it.putExtra(EXTRA_RUNNING, sRunning);
        it.putExtra(EXTRA_ENGINE_ACTIVE, sActiveEngine);
        try { sendBroadcast(it); } catch (Throwable ignore) {}
        try {
            java.io.File dir = new java.io.File(getExternalFilesDir(null), "diagnostic-reports");
            if (!dir.exists()) dir.mkdirs();
            java.io.FileOutputStream fos =
                    new java.io.FileOutputStream(new java.io.File(dir, "t2_result.txt"), false);
            String body = "ClusterMirror T2 测试结果\n"
                    + "=======================\n" + result + "\n\n"
                    + "===== 完整诊断日志 =====\n" + DiagnosticLog.dump();
            fos.write(body.getBytes("UTF-8"));
            fos.flush();
            fos.close();
        } catch (Throwable ignore) {
        }
    }

    /** 供 UI 启动。engine: direct / media_projection */
    public static void start(Context context, String engine, int resultCode, Intent data) {
        Intent it = new Intent(context, MirrorService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_ENGINE, engine)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_PROJECTION_DATA, data);
        context.startForegroundService(it);
    }

    /** 供 UI 停止。 */
    public static void stop(Context context) {
        Intent it = new Intent(context, MirrorService.class).setAction(ACTION_STOP);
        context.startService(it);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        sInstance = this;
        mProjectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        DiagnosticLog.append("MirrorService 创建");
        // 启动自动写日志（不用等点“导出日志”按钮）
        mHandler.postDelayed(mAutoLogRunnable, AUTO_LOG_INTERVAL_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 服务重启(无参数)时无法恢复媒体投影，直接结束，避免空指针
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction())) {
            stopMirroring();
            stopSelf();
            return START_NOT_STICKY;
        }

        // 已在投屏中：忽略重复的开始请求，避免重复叠加画面 / 虚拟显示。
        // 但仍需调用一次 startForeground，否则重复的 startForegroundService
        // 会触发 "did not call startForeground" 崩溃(ANR)。
        if (sRunning) {
            Log.w(TAG, "already running, keep foreground, ignore duplicate start");
            startInForeground();
            return START_NOT_STICKY;
        }

        mRequestedEngine = intent.getStringExtra(EXTRA_ENGINE);
        if (mRequestedEngine == null) mRequestedEngine = "auto";
        mProjectionResultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        mProjectionData = intent.getParcelableExtra(EXTRA_PROJECTION_DATA);

        startInForeground();
        startMirroring();
        // 媒体投影需授权，被系统杀掉后不应无授权自动重启
        return START_NOT_STICKY;
    }

    private void startInForeground() {
        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notif = nb
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.foreground_svc_channel),
                    NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(c);
        }
    }

    // ------------------------------------------------------------------
    // 镜像核心
    // ------------------------------------------------------------------

    private void startMirroring() {
        DiagnosticLog.append("开始投屏 engine=" + mRequestedEngine
                + " 授权码=" + mProjectionResultCode
                + " 授权数据=" + (mProjectionData != null ? "有" : "无"));
        setRunning(true, null);

        // 关键：无条件先发激活序列（DiPlay 实车验证）。UNI-V 上仪表盘 display 在激活前
        // 就已注册，找到 display 并不代表车机已切到投影源——若不主动通知 incall 切换，
        // 物理仪表盘会保持黑屏而 App 却显示“投屏成功”。
        // openProjection 为异步 best-effort，不阻塞下面的建窗流程。
        boolean bridgeOk = InCallClusterBridge.isAvailable(this);
        DiagnosticLog.append("InCallClusterBridge 可用=" + bridgeOk);
        if (bridgeOk) {
            DiagnosticLog.append("发送 incall 投影激活序列");
            InCallClusterBridge.openProjection(this);
        } else {
            DiagnosticLog.append("! incall 交互服务不可用，投影激活未发送");
        }

        mClusterDisplay = DisplayHelper.findClusterDisplay(this);
        if (mClusterDisplay != null) {
            DiagnosticLog.append("找到仪表盘 display #" + mClusterDisplay.getDisplayId());
            setupClusterWindow();
            return;
        }
        // display 缺失(少见)：激活序列已在途，轮询等待其注册
        DiagnosticLog.append("未找到仪表盘屏，等待激活后重试");
        setRunning(true, "正在等待仪表盘投影...");
        retryFindCluster(0);
    }

    /** 激活后轮询等待仪表盘 display 注册（display 注册是异步的）。 */
    private void retryFindCluster(int attempt) {
        mClusterDisplay = DisplayHelper.findClusterDisplay(this);
        if (mClusterDisplay != null) {
            DiagnosticLog.append("激活后找到仪表盘 display #" + mClusterDisplay.getDisplayId());
            setRunning(true, "仪表盘投影已激活");
            setupClusterWindow();
            return;
        }
        if (attempt >= MAX_ACTIVATE_RETRIES) {
            Log.w(TAG, "cluster display still missing after activation");
            DiagnosticLog.append("激活后仍找不到仪表盘屏");
            setRunning(false, getString(R.string.no_display) + "（已尝试激活仪表投影）");
            stopSelf();
            return;
        }
        mHandler.postAtTime(new Runnable() {
            @Override
            public void run() {
                retryFindCluster(attempt + 1);
            }
        }, mActivationToken, SystemClock.uptimeMillis() + ACTIVATE_RETRY_DELAY_MS);
    }

    /**
     * 在仪表盘屏上显示 Presentation 窗口(应用窗口层，HDMI 管线可转发)，内含
     * 全屏 MirrorFrameView（普通 View，onDraw 画主屏帧）。
     */
    private void setupClusterWindow() {
        AppPrefs.setClusterDisplayId(this, mClusterDisplay.getDisplayId());

        android.graphics.Point clusterSize = new android.graphics.Point();
        mClusterDisplay.getRealSize(clusterSize);
        sTargetSummary = "屏幕 #" + mClusterDisplay.getDisplayId() + " (" + clusterSize.x + "x" + clusterSize.y + ")";

        // createDisplayContext 仅用于取副屏 dpi；失败则兜底 160（Presentation 自身仍可显示）。
        mClusterContext = null;
        try {
            mClusterContext = createDisplayContext(mClusterDisplay);
        } catch (Throwable t) {
            Log.e(TAG, "createDisplayContext failed", t);
            DiagnosticLog.append("无法访问仪表盘屏幕上下文(仅影响 dpi): " + t.getMessage());
        }
        computeMirrorMetrics(clusterSize);
        DiagnosticLog.append("建立仪表盘 Presentation，mirror=" + mMirrorW + "x" + mMirrorH);

        try {
            mPresentation = new ClusterMirrorPresentation(this, mClusterDisplay);
            mPresentation.setSurfaceReadyListener(new ClusterMirrorPresentation.SurfaceReadyListener() {
                @Override
                public void onSurfaceReady(Surface surface) {
                    DiagnosticLog.append("仪表盘 TextureView Surface 就绪，可硬解上屏");
                    mClusterSurface = surface;
                    if (mSocketSource != null) {
                        mSocketSource.setSurface(surface);
                    }
                    // 若开启直绘开关，把 Surface 交给 MirrorFrameView 用于直绘验证
                    if (AppPrefs.useDirectSurface(MirrorService.this) && mFrameView != null) {
                        mFrameView.setDirectSurface(surface);
                        DiagnosticLog.append("已开启 Surface 直绘模式（验证 TextureView 上屏）");
                    }
                }

                @Override
                public void onSurfaceDestroyed() {
                    mClusterSurface = null;
                }
            });
            mPresentation.show();
            mPresentation.updateStatus("Presentation 已显示，等待引擎...");
            DiagnosticLog.append("仪表盘 Presentation 显示成功 (display #" + mClusterDisplay.getDisplayId() + ")");
        } catch (Throwable t) {
            Log.e(TAG, "cluster presentation show failed", t);
            DiagnosticLog.append("仪表盘 Presentation 显示失败: " + t.getMessage());
            setRunning(false, "仪表盘画面显示失败: " + t.getMessage());
            stopSelf();
            return;
        }

        mFrameView = mPresentation.getFrameView();
        if (mFrameView == null) {
            setRunning(false, "仪表盘画面初始化失败");
            stopSelf();
            return;
        }

        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            dm.registerDisplayListener(mDisplayListener, mHandler);
        }
        // 等布局完成后应用画面调整矩阵，再启动引擎收帧
        mFrameView.post(this::applyClusterTransform);
        startEngine();
    }

    // ------------------------------------------------------------------
    // 引擎选择与启停
    // ------------------------------------------------------------------

    /** 计算镜像输出分辨率：用仪表盘实际分辨率，长边封顶，降低合成负载。 */
    private void computeMirrorMetrics(android.graphics.Point clusterSize) {
        int w = clusterSize.x;
        int h = clusterSize.y;
        int longEdge = Math.max(w, h);
        if (longEdge > MAX_MIRROR_LONG_EDGE) {
            float scale = (float) MAX_MIRROR_LONG_EDGE / longEdge;
            w = Math.max(1, Math.round(w * scale));
            h = Math.max(1, Math.round(h * scale));
        }
        mMirrorW = w;
        mMirrorH = h;
        int dpi = 160;
        try {
            if (mClusterContext != null) {
                int cdpi = mClusterContext.getResources().getDisplayMetrics().densityDpi;
                if (cdpi > 0) dpi = cdpi;
            }
        } catch (Throwable ignore) {
        }
        mMirrorDpi = dpi;
        Log.d(TAG, "mirror output " + mMirrorW + "x" + mMirrorH + " dpi=" + mMirrorDpi);
    }

    private void startEngine() {
        DiagnosticLog.append("选择引擎，请求=" + mRequestedEngine);

        // ---- T2 测试版（2026-10-14）：direct（直连镜像）优先，auto 不再默认走 root 守护进程 ----
        // 目的：验证"无守护进程"方案能否成立。direct 尝试顺序：
        //   安全虚拟显示(FLAG_SECURE) → 5 秒无帧自动回退 → 普通 AUTO_MIRROR。
        boolean wantDirect = "direct".equals(mRequestedEngine)
                || ("auto".equals(mRequestedEngine) && AppPrefs.hasCapturePermission(this));
        if (wantDirect) {
            if (tryStartDirect()) return;
            DiagnosticLog.append("直连镜像不可用，降级 root 守护进程");
            Log.w(TAG, "direct engine failed, falling back to root daemon");
        }

        // 降级：root 守护进程帧流（init.rc 开机启动，App 连本地 socket，免 su 免密码）。
        // 这是绕开 FLAG_SECURE 的可靠路线（SurfaceControl.screenshot 走 SurfaceFlinger 内部）。
        boolean wantSocket = "root_socket".equals(mRequestedEngine)
                || "auto".equals(mRequestedEngine)
                || "root_stream".equals(mRequestedEngine);
        if (wantSocket) {
            if (tryStartSocket()) return;
            DiagnosticLog.append("root 守护进程不可用，尝试降级 root 帧流");
            if (tryStartRootStream()) return;
            DiagnosticLog.append("root 帧流不可用，尝试降级 screencap 循环");
            if (tryStartRootCapture()) return;
        }
        // root 截屏引擎（验证级，2~5fps）：不依赖 MediaProjection（被本车机 ROM 屏蔽为黑帧）。
        boolean wantRoot = "root_capture".equals(mRequestedEngine);
        if (wantRoot) {
            if (tryStartRootCapture()) return;
            // root 引擎失败：记录原因，尝试降级到媒体投影（若持有授权）
            DiagnosticLog.append("root 截屏引擎不可用，尝试降级媒体投影");
        }
        // T2 测试版：wantDirect 已在函数开头尝试过（见上方），此处仅用于决定兜底提示分支。
        if (wantDirect) {
            // 直连失败：若持有授权则降级为媒体投影
            Log.w(TAG, "direct engine failed, falling back if projection available");
        }
        if (mProjectionData != null && mProjectionResultCode != 0) {
            tryStartMediaProjection();
        } else if (!wantDirect) {
            setRunning(false, getString(R.string.status_need_projection_approval));
            stopSelf();
        } else {
            setRunning(false, getString(R.string.status_direct_denied) + mDirectBlockReason);
            stopSelf();
        }
    }

    /** 创建/复用 ImageReader（虚拟显示输出端），两种引擎共用。帧回调走渲染线程，不占主线程。 */
    private void ensureImageReader() {
        if (mImageReader != null) return;
        if (mRenderThread == null) {
            mRenderThread = new HandlerThread("ClusterMirrorRender");
            mRenderThread.start();
            mRenderHandler = new Handler(mRenderThread.getLooper());
        }
        mImageReader = ImageReader.newInstance(mMirrorW, mMirrorH, PixelFormat.RGBA_8888, 2);
        mImageReader.setOnImageAvailableListener(mImageListener, mRenderHandler);
    }

    /** 引擎 R：root 截屏（screencap 循环）。不依赖 MediaProjection/priv-app，普通安装即可。 */
    private boolean tryStartRootCapture() {
        try {
            if (mRootCapturing) return true;
            mRootCapturing = true;
            mRootFirstFrameLogged = false;
            mRootThread = new HandlerThread("ClusterMirrorRoot");
            mRootThread.start();
            mRootHandler = new Handler(mRootThread.getLooper());
            setEngineActive("root_capture");
            setRunning(true, sTargetSummary);
            DiagnosticLog.append("root 截屏引擎启动 -> " + sTargetSummary + " (su=" + RootScreenSource.findSu() + ")");
            updateStatus("root 截屏启动，" + mMirrorW + "x" + mMirrorH + "，等待画面...");
            mRootHandler.post(mRootCaptureRunnable);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "root capture start failed", t);
            DiagnosticLog.append("root 截屏引擎启动失败: " + t.getMessage());
            mRootCapturing = false;
            setEngineActive("none");
            updateStatus("root 截屏引擎失败: " + t.getMessage());
            return false;
        }
    }

    /** root 截屏循环：截图 → 解码 → 交给 MirrorFrameView 绘制。 */
    private final Runnable mRootCaptureRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mRootCapturing) return;
            long start = SystemClock.uptimeMillis();
            try {
                Bitmap bmp = RootScreenSource.captureFrame();
                if (bmp != null) {
                    // 画面已拿到：交给主线程按当前调整矩阵绘制（渲染路径与 v1.17 一致）
                    final int fw = bmp.getWidth();
                    final int fh = bmp.getHeight();
                    mHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mFrameView != null) mFrameView.setFrame(bmp, mMirrorMatrix);
                            if (!mFrameRenderedLogged) {
                                mFrameRenderedLogged = true;
                                DiagnosticLog.append("root 首帧已提交 MirrorFrameView 绘制 (" + fw + "x" + fh + ")");
                                updateStatus("root 绘制中，" + fw + "x" + fh);
                            }
                        }
                    });
                    if (!mRootFirstFrameLogged) {
                        mRootFirstFrameLogged = true;
                        DiagnosticLog.append("root 截屏拿到真实画面帧 (PNG " + bmp.getWidth() + "x" + bmp.getHeight() + ")");
                    }
                } else {
                    if (!mFrameErrorLogged) {
                        mFrameErrorLogged = true;
                        DiagnosticLog.append("! root 截屏返回 null（可能 su 需密码或路径不对）");
                        updateStatus("root 截屏失败：未取到画面");
                    }
                }
            } catch (Throwable t) {
                if (!mFrameErrorLogged) {
                    mFrameErrorLogged = true;
                    DiagnosticLog.append("! root 截屏异常: " + t.getMessage());
                }
            }
            long cost = SystemClock.uptimeMillis() - start;
            long delay = Math.max(50, ROOT_CAPTURE_INTERVAL_MS - cost);
            mRootHandler.postDelayed(this, delay);
        }
    };

    /** 引擎 RSS：root 守护进程帧流（init.rc 开机启动，App 连本地 socket，免 su 免密码）。 */
    private boolean tryStartSocket() {
        try {
            if (mSocketSource != null) return true;
            mSocketGotFrame = false;
            mSocketFallbackDone = false;
            mSocketSource = new SocketFrameSource();
            setEngineActive("root_socket");
            setRunning(true, sTargetSummary);
            DiagnosticLog.append("root 守护进程帧流引擎启动(socket) -> " + sTargetSummary);
            updateStatus("连接 root 捕获守护进程...");
            mSocketSource.start("127.0.0.1", DAEMON_PORT, mSocketCallback);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "socket engine start failed", t);
            DiagnosticLog.append("root 守护进程引擎启动失败: " + t.getMessage());
            stopSocketSource();
            setEngineActive("none");
            updateStatus("root 守护进程引擎失败: " + t.getMessage());
            return false;
        }
    }

    /** root 守护进程帧流回调。 */
    private final SocketFrameSource.Callback mSocketCallback = new SocketFrameSource.Callback() {
        @Override
        public void onFirstFrame(int w, int h) {
            mSocketGotFrame = true;
            DiagnosticLog.append("root 守护进程拿到真实画面帧 (" + w + "x" + h + ")");
        }

        @Override
        public Surface onH264Stream(int w, int h) {
            // 返回仪表盘 TextureView 的 Surface；未就绪时返回 null，等 Surface 就绪后由
            // setSurface 路径补上（SocketFrameSource.setSurface → H264Decoder.setSurface）。
            Surface s = mClusterSurface;
            if (s == null) {
                DiagnosticLog.append("H264 流到达但仪表盘 Surface 未就绪，等待...");
            }
            return s;
        }

        @Override
        public void onFrame(final Bitmap bmp, int seq) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    // 帧尺寸自适应：守护进程可能以不同分辨率推流（如降分辨率测延迟），
                    // 帧尺寸变化时更新 mMirrorW/H 并重算 fit 矩阵，避免画面缩在角落。
                    if (bmp.getWidth() != mMirrorW || bmp.getHeight() != mMirrorH) {
                        DiagnosticLog.append("帧尺寸变化 " + mMirrorW + "x" + mMirrorH
                                + " → " + bmp.getWidth() + "x" + bmp.getHeight() + "，重算绘制矩阵");
                        mMirrorW = bmp.getWidth();
                        mMirrorH = bmp.getHeight();
                        applyClusterTransform();
                    }
                    // 四边裁剪：先按用户设置的像素值从原图上裁出子区域，再铺满渲染。
                    Bitmap display = cropFrame(bmp);
                    if (mFrameView != null) mFrameView.setFrame(display, mMirrorMatrix);
                    if (!mFrameRenderedLogged) {
                        mFrameRenderedLogged = true;
                        DiagnosticLog.append("root 守护进程首帧已提交 MirrorFrameView 绘制 ("
                                + display.getWidth() + "x" + display.getHeight() + ")");
                        updateStatus("root 守护进程绘制中，" + display.getWidth() + "x" + display.getHeight());
                    }
                }
            });
        }

        @Override
        public void onError(final String msg) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    DiagnosticLog.append("! root 守护进程错误: " + msg);
                    if (!mSocketGotFrame && !mSocketFallbackDone) {
                        // 首帧前失败：守护进程没起/端口不通，降级 root 帧流（su 拉起）
                        mSocketFallbackDone = true;
                        DiagnosticLog.append("root 守护进程首帧前失败，降级 root 帧流");
                        updateStatus("root 守护进程失败，降级 root 帧流...");
                        stopSocketSource();
                        if (tryStartRootStream()) return;
                        if (tryStartRootCapture()) return;
                        setEngineActive("none");
                        setRunning(false, "root 引擎均不可用: " + msg);
                        stopSelf();
                    } else {
                        updateStatus("root 守护进程中断: " + msg);
                    }
                }
            });
        }
    };

    private void stopSocketSource() {
        if (mSocketSource != null) {
            try {
                mSocketSource.stop();
            } catch (Throwable ignore) {
            }
            mSocketSource = null;
        }
        mSocketGotFrame = false;
    }

    /** 引擎 RS：root 帧流（app_process 助手 + SurfaceControl.screenshot，高性能）。 */
    private boolean tryStartRootStream() {
        try {
            if (mRootStream != null) return true;
            mRootStreamGotFrame = false;
            mRootStreamFallbackDone = false;
            mRootStream = new RootStreamSource();
            setEngineActive("root_stream");
            setRunning(true, sTargetSummary);
            DiagnosticLog.append("root 帧流引擎启动(app_process+SurfaceControl) -> " + sTargetSummary);
            updateStatus("root 帧流启动，" + mMirrorW + "x" + mMirrorH + " @" + ROOT_STREAM_FPS + "fps，等待助手进程...");
            mRootStream.start(this, mMirrorW, mMirrorH, ROOT_STREAM_FPS, mRootStreamCallback);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "root stream start failed", t);
            DiagnosticLog.append("root 帧流引擎启动失败: " + t.getMessage());
            stopRootStream();
            setEngineActive("none");
            updateStatus("root 帧流引擎失败: " + t.getMessage());
            return false;
        }
    }

    /** root 帧流回调：在 RootStreamSource 读取线程，帧绘制投递主线程。 */
    private final RootStreamSource.Callback mRootStreamCallback = new RootStreamSource.Callback() {
        @Override
        public void onFirstFrame(int w, int h) {
            mRootStreamGotFrame = true;
            DiagnosticLog.append("root 帧流拿到真实画面帧 (RGBA " + w + "x" + h + ")");
        }

        @Override
        public void onFrame(final Bitmap bmp, int seq) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (mFrameView != null) mFrameView.setFrame(bmp, mMirrorMatrix);
                    if (!mFrameRenderedLogged) {
                        mFrameRenderedLogged = true;
                        DiagnosticLog.append("root 帧流首帧已提交 MirrorFrameView 绘制 ("
                                + bmp.getWidth() + "x" + bmp.getHeight() + ")");
                        updateStatus("root 帧流绘制中，" + bmp.getWidth() + "x" + bmp.getHeight());
                    }
                }
            });
        }

        @Override
        public void onError(final String msg) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    DiagnosticLog.append("! root 帧流错误: " + msg);
                    if (!mRootStreamGotFrame && !mRootStreamFallbackDone) {
                        // 首帧前失败：助手进程没起来/被 ROM 拒绝，降级 screencap 循环兜底
                        mRootStreamFallbackDone = true;
                        DiagnosticLog.append("root 帧流首帧前失败，降级 screencap 循环");
                        updateStatus("root 帧流失败，降级 screencap 循环...");
                        stopRootStream();
                        if (tryStartRootCapture()) return;
                        setEngineActive("none");
                        setRunning(false, "root 引擎均不可用: " + msg);
                        stopSelf();
                    } else {
                        // 投屏中途断流：提示但保留窗口，等待用户停止重投
                        updateStatus("root 帧流中断: " + msg);
                    }
                }
            });
        }
    };

    private void stopRootStream() {
        if (mRootStream != null) {
            try {
                mRootStream.stop();
            } catch (Throwable ignore) {
            }
            mRootStream = null;
        }
        mRootStreamGotFrame = false;
    }

    /** 引擎 A：系统合成器直连镜像(需 CAPTURE_VIDEO_OUTPUT，priv-app)。
     *  T2 测试版：优先尝试"安全虚拟显示"(VIRTUAL_DISPLAY_FLAG_SECURE) 以承载 FLAG_SECURE 内容；
     *  若 5 秒内无任何帧回调，自动回退普通 AUTO_MIRROR 再试一次，并在日志里明确标注结果。 */
    private boolean tryStartDirect() {
        if (AppPrefs.hasSecureCapturePermission(this)) {
            reportT2("T2 前置通过：已持有 CAPTURE_SECURE_VIDEO_OUTPUT，开始尝试安全虚拟显示");
            if (startDirectInternal(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_SECURE, true)) {
                return true;
            }
            DiagnosticLog.append("[T2] 安全虚拟显示创建失败 → 回退普通 AUTO_MIRROR");
        } else {
            reportT2("❌ T2 失败(前置)：未持有 CAPTURE_SECURE_VIDEO_OUTPUT —— 请确认 priv-app 已装 + 白名单 XML 已写 + 已重启");
            DiagnosticLog.append("[T2] 未持有 CAPTURE_SECURE_VIDEO_OUTPUT → 只能走普通 AUTO_MIRROR");
        }
        return startDirectInternal(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, false);
    }

    /** 用指定 flags 启动直连镜像。secure=true 时挂 5 秒无帧自动回退。 */
    private boolean startDirectInternal(int flags, boolean secure) {
        try {
            if (mVirtualDisplay != null) return true;
            ensureImageReader();
            mDirectSecureMode = secure;
            DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
            mVirtualDisplay = createVirtualDisplayCompat(dm, "ClusterMirrorDirect",
                    mMirrorW, mMirrorH, mMirrorDpi, mImageReader.getSurface(), flags);
            setEngineActive("direct");
            setRunning(true, sTargetSummary);
            String mode = secure ? "安全虚拟显示(FLAG_SECURE)" : "普通 AUTO_MIRROR";
            DiagnosticLog.append("[T2] 直连镜像已启动[" + mode + "] -> " + sTargetSummary
                    + " " + mMirrorW + "x" + mMirrorH);
            reportT2("T2 进行中：已启动[" + mode + "]，等待主屏画面…（最多等 5 秒）");
            Log.d(TAG, "direct mirror started (" + mode + ") -> display " + sTargetSummary);
            if (secure) armDirectSecuralFallback();
            return true;
        } catch (Throwable t) {
            Throwable cause = (t instanceof java.lang.reflect.InvocationTargetException)
                    ? ((java.lang.reflect.InvocationTargetException) t).getCause() : t;
            if (cause instanceof SecurityException) {
                Log.w(TAG, "direct engine needs CAPTURE_VIDEO_OUTPUT (priv-app). " + cause.getMessage());
                DiagnosticLog.append("[T2] 直连镜像被拒(" + (secure ? "SECURE" : "普通")
                        + "，无权限): " + cause.getMessage());
                mDirectBlockReason = "（普通安装无直连权限，已改用媒体投影截屏）";
            } else {
                Log.e(TAG, "direct mirror failed", t);
                DiagnosticLog.append("[T2] 直连镜像异常(" + (secure ? "SECURE" : "普通") + "): "
                        + (cause != null ? cause.getMessage() : t.getMessage()));
                mDirectBlockReason = "（直连镜像异常: " + (cause != null ? cause.getMessage() : t.getMessage()) + "）";
            }
            setEngineActive("none");
            updateStatus("直连引擎失败: " + mDirectBlockReason);
            return false;
        }
    }

    /** T2：安全虚拟显示 5 秒内没有任何 ImageReader 帧回调 → 判定不可用，回退普通模式。 */
    private void armDirectSecuralFallback() {
        if (mDirectFallbackArmed) return;
        mDirectFallbackArmed = true;
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mImageCallbackLogged || !mDirectSecureMode) return; // 已出帧或已切换，不用回退
                DiagnosticLog.append("[T2] 安全虚拟显示 5 秒内无任何帧回调 → 判定不可用，回退普通 AUTO_MIRROR");
                reportT2("❌ T2 失败：安全虚拟显示 5 秒内无任何帧 → 已回退普通 AUTO_MIRROR"
                        + "（说明 VIRTUAL_DISPLAY_FLAG_SECURE 在本车不起作用）");
                teardownDirect();
                startDirectInternal(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, false);
            }
        }, 5000);
    }

    /** 只拆 direct 相关的虚拟显示/ImageReader，不动其它引擎。 */
    private void teardownDirect() {
        if (mVirtualDisplay != null) {
            try {
                mVirtualDisplay.release();
            } catch (Throwable ignore) {
            }
            mVirtualDisplay = null;
        }
        if (mImageReader != null) {
            try {
                mImageReader.setOnImageAvailableListener(null, null);
                mImageReader.close();
            } catch (Throwable ignore) {
            }
            mImageReader = null;
        }
        mImageCallbackLogged = false;
        mFrameRenderedLogged = false;
        mFrameErrorLogged = false;
        mDirectSecureMode = false;
    }

    /**
     * 兼容不同系统版本的 createVirtualDisplay。
     * 低版本(API<36)：flags 在 surface 前；(String,int,int,int,int,Surface,Callback,Handler)
     * 高版本(API36+)：flags 在 surface 后；(String,int,int,int,Surface,int,Callback,Handler)
     * 用反射按运行时实际存在的方法调用，避免编译期(API36)签名在低版本车机上 NoSuchMethodError。
     */
    private VirtualDisplay createVirtualDisplayCompat(DisplayManager dm, String name,
                                                      int w, int h, int dpi, Surface surface, int flags)
            throws Exception {
        java.lang.reflect.Method m = null;
        try {
            m = DisplayManager.class.getMethod("createVirtualDisplay",
                    String.class, int.class, int.class, int.class,
                    Surface.class, int.class, VirtualDisplay.Callback.class, Handler.class);
        } catch (NoSuchMethodException ignore) {
        }
        if (m != null) {
            return (VirtualDisplay) m.invoke(dm, name, w, h, dpi, surface, flags, null, mHandler);
        }
        m = DisplayManager.class.getMethod("createVirtualDisplay",
                String.class, int.class, int.class, int.class,
                int.class, Surface.class, VirtualDisplay.Callback.class, Handler.class);
        return (VirtualDisplay) m.invoke(dm, name, w, h, dpi, flags, surface, null, mHandler);
    }

    /** 引擎 B：MediaProjection 媒体投影(普通安装可用)。 */
    private void tryStartMediaProjection() {
        try {
            if (mProjection == null) {
                mProjection = mProjectionManager.getMediaProjection(mProjectionResultCode, mProjectionData);
            }
            if (mProjection == null) {
                DiagnosticLog.append("! getMediaProjection 返回 null（授权数据无效）");
                setRunning(false, "媒体投影授权数据无效");
                stopSelf();
                return;
            }
            if (mVirtualDisplay != null) return;
            ensureImageReader();
            mVirtualDisplay = mProjection.createVirtualDisplay(
                    "ClusterMirrorProjection",
                    mMirrorW, mMirrorH, mMirrorDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    mImageReader.getSurface(), null, mHandler);
            if (mVirtualDisplay == null) {
                DiagnosticLog.append("! createVirtualDisplay 返回 null（AUTO_MIRROR 失败）");
                setRunning(false, "虚拟显示创建失败(null)");
                stopSelf();
                return;
            }
            setEngineActive("media_projection");
            setRunning(true, sTargetSummary);
            DiagnosticLog.append("媒体投影启动(ImageReader 渲染) -> " + sTargetSummary);
            updateStatus("媒体投影启动，" + mMirrorW + "x" + mMirrorH + "，等待主屏画面...");
            Log.d(TAG, "media projection started (image-reader) -> display " + sTargetSummary);
            android.widget.Toast.makeText(this, R.string.engine_b_warn, android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Log.e(TAG, "media projection failed", t);
            DiagnosticLog.append("媒体投影启动失败: " + t.getMessage());
            updateStatus("媒体投影失败: " + t.getMessage());
            setRunning(false, "媒体投影启动失败: " + t.getMessage());
            stopSelf();
        }
    }

    /** ImageReader 帧回调：把最新一帧主屏画面交给 MirrorFrameView 绘制。 */
    private final ImageReader.OnImageAvailableListener mImageListener =
            new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    renderMediaFrame();
                }
            };

    /** 渲染最新一帧：在渲染线程做 CPU 拷贝 + 双缓冲交换，再投递主线程只做轻量绘制提交。 */
    private void renderMediaFrame() {
        if (mImageReader == null) return;
        if (!mImageCallbackLogged) {
            mImageCallbackLogged = true;
            String mode = mDirectSecureMode ? "安全虚拟显示(FLAG_SECURE)" : "普通 AUTO_MIRROR";
            DiagnosticLog.append("[T2] 收到首帧回调，模式=" + mode + "（虚拟显示有输出，渲染线程）");
            updateStatus("[" + mode + "] 已收到首帧，正在检测画面内容…");
        }
        long now = SystemClock.uptimeMillis();
        if (now - mLastFrameRenderMs < FRAME_INTERVAL_MS) return;
        Image image = null;
        try {
            image = mImageReader.acquireLatestImage();
            if (image == null) {
                if (!mFrameErrorLogged) {
                    mFrameErrorLogged = true;
                    DiagnosticLog.append("! acquireLatestImage 返回 null（虚拟显示有回调但无帧可读）");
                }
                return;
            }
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int width = image.getWidth();
            int height = image.getHeight();
            if (width <= 0 || height <= 0) return;

            if (mBackBitmap == null || mBackBitmap.getWidth() != width || mBackBitmap.getHeight() != height) {
                mBackBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            if (rowStride == width * pixelStride) {
                buf.rewind();
                mBackBitmap.copyPixelsFromBuffer(buf);
            } else {
                // row 有 padding：先重排成连续像素再拷入 bitmap（少见，稳妥处理）
                ByteBuffer packed = ByteBuffer.allocate(width * height * pixelStride);
                for (int y = 0; y < height; y++) {
                    buf.position(y * rowStride);
                    buf.limit(y * rowStride + width * pixelStride);
                    packed.put(buf);
                }
                packed.rewind();
                mBackBitmap.copyPixelsFromBuffer(packed);
            }

            // 关键：虚拟显示(RGBA_8888)的帧 alpha 通道常为 0（未合成），否则 drawBitmap
            // 画出来的是全透明图，物理仪表盘只见占位文字。这里强制 alpha=255 不透明。
            if (!mAlphaForcedLogged) {
                mAlphaForcedLogged = true;
                int srcAlpha = (mBackBitmap.getPixel(10, 10) >>> 24);
                DiagnosticLog.append("帧像素 alpha 采样=" + srcAlpha + "（若为 0 即为透明根因，已强制不透明）");
            }
            if (mPixelBuf == null || mPixelBuf.length < width * height) {
                mPixelBuf = new int[width * height];
            }
            mBackBitmap.getPixels(mPixelBuf, 0, width, 0, 0, width, height);
            for (int i = 0; i < mPixelBuf.length; i++) mPixelBuf[i] |= 0xFF000000;
            mBackBitmap.setPixels(mPixelBuf, 0, width, 0, 0, width, height);

            // 帧内容黑屏检测：周期性采样像素，判定画面源到底是"有内容"还是"纯黑"。
            // 首帧必测一次，此后每 FRAME_CONTENT_CHECK_INTERVAL 帧复测一次（防日志刷屏）。
            mFrameSeq++;
            if (mFrameSeq == 1 || (mFrameSeq % FRAME_CONTENT_CHECK_INTERVAL == 0)) {
                analyzeFrameContent(mPixelBuf, width, height);
            }

            // 双缓冲交换：渲染线程只写 mBackBitmap，交换后 mFrontBitmap 交给主线程绘制，无竞争
            Bitmap tmp = mFrontBitmap;
            mFrontBitmap = mBackBitmap;
            mBackBitmap = tmp;
            mLastFrameRenderMs = SystemClock.uptimeMillis();

            final int fw = width;
            final int fh = height;
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    // 四边裁剪后铺满渲染（与 root socket 路径一致）
                    Bitmap display = cropFrame(mFrontBitmap);
                    if (mFrameView != null) mFrameView.setFrame(display, mMirrorMatrix);
                    if (!mFrameRenderedLogged) {
                        mFrameRenderedLogged = true;
                        DiagnosticLog.append("首帧已提交 MirrorFrameView 绘制 (" + fw + "x" + fh + ")");
                        updateStatus("绘制中，" + fw + "x" + fh);
                    }
                }
            });
        } catch (Throwable t) {
            if (!mFrameErrorLogged) {
                mFrameErrorLogged = true;
                DiagnosticLog.append("! 帧渲染异常: " + t.getMessage());
            }
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }

    /** 帧内容黑屏检测：采样网格像素，统计平均亮度与黑色占比，判定画面源是否有内容。 */
    private void analyzeFrameContent(int[] pixels, int width, int height) {
        if (pixels == null || width <= 0 || height <= 0) return;
        long lumSum = 0;
        int blackCount = 0;
        int total = 0;
        int stepX = Math.max(1, width / 96);   // 横向最多 ~96 个采样点
        int stepY = Math.max(1, height / 24);  // 纵向最多 ~24 个采样点
        for (int y = 0; y < height; y += stepY) {
            for (int x = 0; x < width; x += stepX) {
                int px = pixels[y * width + x];
                int r = (px >> 16) & 0xFF;
                int g = (px >> 8) & 0xFF;
                int b = px & 0xFF;
                int lum = (r * 299 + g * 587 + b * 114) / 1000; // 感知亮度
                lumSum += lum;
                if (lum < 16) blackCount++;
                total++;
            }
        }
        if (total == 0) return;
        int avgLum = (int) (lumSum / total);
        int blackPct = (blackCount * 100) / total;
        String verdict;
        if (avgLum < 8 && blackPct > 90) {
            verdict = "画面源=纯黑(疑似无内容/截屏失败)";
        } else if (avgLum < 40 && blackPct > 60) {
            verdict = "画面源=极暗(可能有内容但很黑)";
        } else {
            verdict = "画面源=有内容(非黑，截屏正常)";
        }
        DiagnosticLog.append("[帧检测] 采样=" + total + " 平均亮度=" + avgLum
                + " 黑色占比=" + blackPct + "% 判定=" + verdict);
        // T2：首帧内容检测就是最终判定 —— 有帧不等于有内容，必须看这里。
        if (mFrameSeq == 1) {
            String mode = mDirectSecureMode ? "安全虚拟显示(FLAG_SECURE)" : "普通 AUTO_MIRROR";
            boolean black = (avgLum < 8 && blackPct > 90);
            reportT2(black
                    ? "❌ T2 失败：[" + mode + "] 有帧但画面全黑（平均亮度=" + avgLum + "，黑占比=" + blackPct + "%）"
                    : "✅ T2 成功：[" + mode + "] 画面有内容（平均亮度=" + avgLum + "，黑占比=" + blackPct + "%）");
        }
    }

    private void stopEngine() {
        if (mVirtualDisplay != null) {
            try {
                mVirtualDisplay.release();
            } catch (Throwable ignore) {
            }
            mVirtualDisplay = null;
        }
        if (mImageReader != null) {
            try {
                mImageReader.setOnImageAvailableListener(null, null);
                mImageReader.close();
            } catch (Throwable ignore) {
            }
            mImageReader = null;
        }
        if (mBackBitmap != null) {
            try {
                mBackBitmap.recycle();
            } catch (Throwable ignore) {
            }
            mBackBitmap = null;
        }
        mFrontBitmap = null;
        mPixelBuf = null;
        invalidateCropCache();
        if (mRenderThread != null) {
            try {
                mRenderThread.quitSafely();
            } catch (Throwable ignore) {
            }
            mRenderThread = null;
            mRenderHandler = null;
        }
        mLastFrameRenderMs = 0;
        stopSocketSource();
        mSocketFallbackDone = false;
        stopRootStream();
        mRootStreamFallbackDone = false;
        mRootCapturing = false;
        mRootFirstFrameLogged = false;
        if (mRootHandler != null) {
            try {
                mRootHandler.removeCallbacksAndMessages(null);
            } catch (Throwable ignore) {
            }
        }
        if (mRootThread != null) {
            try {
                mRootThread.quitSafely();
            } catch (Throwable ignore) {
            }
            mRootThread = null;
            mRootHandler = null;
        }
        if (mProjection != null) {
            try {
                mProjection.stop();
            } catch (Throwable ignore) {
            }
            mProjection = null;
        }
        setEngineActive("none");
    }

    private void stopMirroring() {
        DiagnosticLog.append("停止投屏");
        stopEngine();
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (dm != null) {
            try {
                dm.unregisterDisplayListener(mDisplayListener);
            } catch (Throwable ignore) {
            }
        }
        mHandler.removeCallbacksAndMessages(mActivationToken);
        InCallClusterBridge.cancel();
        if (mPresentation != null) {
            try {
                mPresentation.dismiss();
            } catch (Throwable ignore) {
            }
        }
        mFrameView = null;
        mPresentation = null;
        mClusterContext = null;
        mClusterDisplay = null;
        mClusterSurface = null;
        setRunning(false, "");
    }

    private final DisplayManager.DisplayListener mDisplayListener = new DisplayManager.DisplayListener() {
        @Override
        public void onDisplayAdded(int displayId) {
        }

        @Override
        public void onDisplayRemoved(int displayId) {
            if (mClusterDisplay != null && displayId == mClusterDisplay.getDisplayId()) {
                Log.w(TAG, "cluster display removed, stopping");
                stopSelf();
            }
        }

        @Override
        public void onDisplayChanged(int displayId) {
        }
    };

    @Override
    public void onDestroy() {
        mHandler.removeCallbacks(mAutoLogRunnable);
        stopMirroring();
        sInstance = null;
        DiagnosticLog.append("MirrorService 销毁");
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // 仪表盘镜像画面裁剪（四边各裁多少像素，先裁后铺满渲染）
    // ------------------------------------------------------------------

    /** 按用户设置的四边裁剪像素值，从源图上裁出子区域；全 0 时原样返回。
     *  复用裁剪目标 Bitmap（参数不变时不重分配），每帧用 Canvas 重绘保证内容最新。 */
    private Bitmap cropFrame(Bitmap src) {
        if (src == null || src.isRecycled()) return src;
        int w = src.getWidth();
        int h = src.getHeight();
        int left = AppPrefs.getCropLeft(this);
        int top = AppPrefs.getCropTop(this);
        int right = AppPrefs.getCropRight(this);
        int bottom = AppPrefs.getCropBottom(this);
        // 边界保护：裁剪值不能越界，且至少保留 1 像素
        left = Math.max(0, Math.min(left, w - 1));
        top = Math.max(0, Math.min(top, h - 1));
        right = Math.max(0, Math.min(right, w - 1));
        bottom = Math.max(0, Math.min(bottom, h - 1));
        int cw = w - left - right;
        int ch = h - top - bottom;
        if (cw <= 0 || ch <= 0) {
            invalidateCropCache();
            return src;
        }
        if (left == 0 && top == 0 && right == 0 && bottom == 0) {
            invalidateCropCache();
            return src;
        }
        // 参数或源尺寸变化时重建裁剪目标位图
        if (mCropCache == null || mCropCache.isRecycled()
                || mCropCache.getWidth() != cw || mCropCache.getHeight() != ch) {
            invalidateCropCache();
            mCropCache = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888);
        }
        // 每帧把源图裁剪区域重绘到缓存位图上（内容始终最新，且无每帧重分配）
        android.graphics.Canvas cv = new android.graphics.Canvas(mCropCache);
        cv.drawBitmap(src, new android.graphics.Rect(left, top, left + cw, top + ch),
                new android.graphics.Rect(0, 0, cw, ch), null);
        return mCropCache;
    }

    /** 释放裁剪缓存并复位快照。 */
    private void invalidateCropCache() {
        if (mCropCache != null) {
            try {
                if (!mCropCache.isRecycled()) mCropCache.recycle();
            } catch (Throwable ignore) {
            }
            mCropCache = null;
        }
    }

    /** 把裁剪后的画面 fit 铺满仪表盘视口（居中，保持宽高比，无用户缩放/平移）。 */
    private void applyClusterTransform() {
        if (mFrameView == null) return;
        int viewW = mFrameView.getWidth();
        int viewH = mFrameView.getHeight();
        if (viewW <= 0 || viewH <= 0 || mMirrorW <= 0 || mMirrorH <= 0) return;
        // 裁剪后的实际尺寸（用于 fit 计算）
        int left = Math.max(0, Math.min(AppPrefs.getCropLeft(this), mMirrorW - 1));
        int top = Math.max(0, Math.min(AppPrefs.getCropTop(this), mMirrorH - 1));
        int right = Math.max(0, Math.min(AppPrefs.getCropRight(this), mMirrorW - 1));
        int bottom = Math.max(0, Math.min(AppPrefs.getCropBottom(this), mMirrorH - 1));
        int cw = Math.max(1, mMirrorW - left - right);
        int ch = Math.max(1, mMirrorH - top - bottom);
        float scale = Math.min((float) viewW / cw, (float) viewH / ch);
        float ox = (viewW - cw * scale) / 2f;
        float oy = (viewH - ch * scale) / 2f;
        mMirrorMatrix.reset();
        mMirrorMatrix.setScale(scale, scale);
        mMirrorMatrix.postTranslate(ox, oy);
        // 若已有帧，立即按新矩阵重绘
        if (mFrontBitmap != null) {
            Bitmap display = cropFrame(mFrontBitmap);
            mFrameView.setFrame(display, mMirrorMatrix);
        }
        mFrameView.invalidate();
    }

    /** UI 调整参数后请求重算画面变换（若正在投屏）。 */
    public static void requestAdjust() {
        MirrorService svc = sInstance;
        if (svc == null || !sRunning) return;
        svc.mHandler.post(svc::applyClusterTransform);
    }

    /** 更新仪表盘 Presentation 上的诊断占位文字（跨线程安全）。 */
    private void updateStatus(String status) {
        ClusterMirrorPresentation p = mPresentation;
        if (p != null) p.updateStatus(status);
        DiagnosticLog.append("[占位] " + status);
    }

    private void setEngineActive(String engine) {
        sActiveEngine = engine;
    }

    private void setRunning(boolean running, String message) {
        sRunning = running;
        if (message != null) sTargetSummary = message;
        Intent it = new Intent(ACTION_STATUS);
        it.putExtra(EXTRA_RUNNING, running);
        it.putExtra(EXTRA_ENGINE_ACTIVE, sActiveEngine);
        sendBroadcast(it);
    }
}
