package com.driver.clustermirror.rs;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.widget.Button;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 控制面板：点“开始投屏”即把整个中控(主屏)原样镜像到仪表盘辅助屏。
 * 引擎：
 *   直连镜像(direct)   —— 非截屏、低延迟，需 priv-app(root+adb)；
 *   媒体投影(projection)—— 截屏投屏，普通安装即可。
 */
public class MainActivity extends Activity {
    private static final int REQ_MEDIA_PROJECTION = 1001;
    public static final String EXTRA_AUTOSTART = "autostart_requested";

    private TextView mStatusTitle;
    private TextView mTargetInfo;
    private TextView mEngineStatus;
    private TextView mDisplaysList;
    private Button mBtnStart;
    private Button mBtnStop;
    private Switch mSwitchAutostart;
    private RadioGroup mEngineGroup;
    private RadioButton mRbAuto;
    private RadioButton mRbDirect;
    private RadioButton mRbProjection;
    private RadioButton mRbRoot;
    private RadioButton mRbRootStream;
    private Button mBtnReset;
    private Button mBtnExport;
    private Button mBtnDaemonStop;
    private Button mBtnDaemonStart;
    private SeekBar mCropTop;
    private SeekBar mCropBottom;
    private SeekBar mCropLeft;
    private SeekBar mCropRight;
    private Switch mSwitchDirectSurface;
    private Button mBtnVProbe;
    private TextView mVprobeResult;

    private final BroadcastReceiver mStatusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (MirrorService.ACTION_STATUS.equals(intent.getAction())) {
                boolean running = intent.getBooleanExtra(MirrorService.EXTRA_RUNNING, false);
                String engine = intent.getStringExtra(MirrorService.EXTRA_ENGINE_ACTIVE);
                updateStatusUi(running, engine);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        mStatusTitle = findViewById(R.id.statusTitle);
        mTargetInfo = findViewById(R.id.targetInfo);
        mEngineStatus = findViewById(R.id.engineStatus);
        mDisplaysList = findViewById(R.id.displaysList);
        mBtnStart = findViewById(R.id.btnStart);
        mBtnStop = findViewById(R.id.btnStop);
        mSwitchAutostart = findViewById(R.id.switchAutostart);
        mEngineGroup = findViewById(R.id.engineGroup);
        mRbAuto = findViewById(R.id.engineAuto);
        mRbDirect = findViewById(R.id.engineDirect);
        mRbProjection = findViewById(R.id.engineProjection);
        mRbRoot = findViewById(R.id.engineRoot);
        mRbRootStream = findViewById(R.id.engineRootStream);
        mBtnReset = findViewById(R.id.btnReset);
        mBtnExport = findViewById(R.id.btnExport);
        mBtnDaemonStop = findViewById(R.id.btnDaemonStop);
        mBtnDaemonStart = findViewById(R.id.btnDaemonStart);
        mCropTop = findViewById(R.id.cropTop);
        mCropBottom = findViewById(R.id.cropBottom);
        mCropLeft = findViewById(R.id.cropLeft);
        mCropRight = findViewById(R.id.cropRight);
        mSwitchDirectSurface = findViewById(R.id.switchDirectSurface);
        mBtnVProbe = findViewById(R.id.btnVProbe);
        mVprobeResult = findViewById(R.id.vprobeResult);
        String lastReport = VirtualDisplayProbe.getLastReport();
        if (lastReport != null && lastReport.length() > 0) mVprobeResult.setText(lastReport);

        mSwitchAutostart.setChecked(AppPrefs.isAutoStart(this));
        mSwitchAutostart.setOnCheckedChangeListener((buttonView, isChecked) ->
                AppPrefs.setAutoStart(this, isChecked));

        mSwitchDirectSurface.setChecked(AppPrefs.useDirectSurface(this));
        mSwitchDirectSurface.setOnCheckedChangeListener((buttonView, isChecked) ->
                AppPrefs.setUseDirectSurface(this, isChecked));

        // 引擎选择
        String engine = AppPrefs.getEngine(this);
        if ("direct".equals(engine)) mRbDirect.setChecked(true);
        else if ("media_projection".equals(engine)) mRbProjection.setChecked(true);
        else if ("root_capture".equals(engine)) mRbRoot.setChecked(true);
        else if ("root_stream".equals(engine)) mRbRootStream.setChecked(true);
        else mRbAuto.setChecked(true);
        mEngineGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.engineDirect) AppPrefs.setEngine(this, "direct");
            else if (checkedId == R.id.engineProjection) AppPrefs.setEngine(this, "media_projection");
            else if (checkedId == R.id.engineRoot) AppPrefs.setEngine(this, "root_capture");
            else if (checkedId == R.id.engineRootStream) AppPrefs.setEngine(this, "root_stream");
            else AppPrefs.setEngine(this, "auto");
        });

        // 画面裁剪：从偏好载入 + 拖动实时应用到仪表盘画面
        mCropTop.setProgress(AppPrefs.getCropTop(this));
        mCropBottom.setProgress(AppPrefs.getCropBottom(this));
        mCropLeft.setProgress(AppPrefs.getCropLeft(this));
        mCropRight.setProgress(AppPrefs.getCropRight(this));
        attachCropListener(mCropTop, p -> AppPrefs.setCropTop(this, p));
        attachCropListener(mCropBottom, p -> AppPrefs.setCropBottom(this, p));
        attachCropListener(mCropLeft, p -> AppPrefs.setCropLeft(this, p));
        attachCropListener(mCropRight, p -> AppPrefs.setCropRight(this, p));
        mBtnReset.setOnClickListener(v -> resetCrop());
        mBtnExport.setOnClickListener(v -> exportLog());
        mBtnDaemonStop.setOnClickListener(v -> {
            DiagnosticLog.append("点击停止守护进程");
            DaemonController.stop((ok, msg) -> runOnUiThread(() -> {
                if (ok) {
                    Toast.makeText(this, R.string.daemon_stopped, Toast.LENGTH_SHORT).show();
                    DiagnosticLog.append("守护进程已停止");
                } else {
                    Toast.makeText(this, R.string.daemon_failed, Toast.LENGTH_SHORT).show();
                    DiagnosticLog.append("守护进程停止失败: " + msg);
                }
            }));
        });
        mBtnDaemonStart.setOnClickListener(v -> {
            DiagnosticLog.append("点击启动守护进程");
            DaemonController.start((ok, msg) -> runOnUiThread(() -> {
                if (ok) {
                    Toast.makeText(this, R.string.daemon_started, Toast.LENGTH_SHORT).show();
                    DiagnosticLog.append("守护进程已启动");
                } else {
                    Toast.makeText(this, R.string.daemon_failed, Toast.LENGTH_SHORT).show();
                    DiagnosticLog.append("守护进程启动失败: " + msg);
                }
            }));
        });

        mBtnStart.setOnClickListener(v -> onStartClicked());
        mBtnStop.setOnClickListener(v -> {
            DiagnosticLog.append("点击停止投屏");
            MirrorService.stop(this);
            updateStatusUi(false, MirrorService.getActiveEngine());
        });
        findViewById(R.id.btnRefresh).setOnClickListener(v -> refreshDisplays());

        // 虚拟显示取证（v1.36）：一次性把多种 flag 组合各跑一遍、各存一帧 PNG
        mBtnVProbe.setOnClickListener(v -> {
            if (VirtualDisplayProbe.isRunning()) {
                Toast.makeText(this, R.string.vprobe_running, Toast.LENGTH_SHORT).show();
                return;
            }
            DiagnosticLog.append("点击虚拟显示取证");
            mVprobeResult.setText(getString(R.string.vprobe_running));
            VirtualDisplayProbe.start(this, report -> runOnUiThread(() -> {
                mVprobeResult.setText(report);
                Toast.makeText(this, R.string.vprobe_done, Toast.LENGTH_LONG).show();
            }));
        });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2000);
        }

        refreshDisplays();

        boolean autostart = getIntent().getBooleanExtra(EXTRA_AUTOSTART, false);
        if (autostart) {
            onStartClicked();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_AUTOSTART, false)) {
            onStartClicked();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatusUi(MirrorService.isRunning(), MirrorService.getActiveEngine());
        refreshDisplays();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(MirrorService.ACTION_STATUS);
        // Android 13+ 接收自定义广播需显式声明导出范围，否则抛 SecurityException
        if (Build.VERSION.SDK_INT >= 26) {
            registerReceiver(mStatusReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(mStatusReceiver, f);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        try {
            unregisterReceiver(mStatusReceiver);
        } catch (IllegalArgumentException ignore) {
        }
    }

    // ------------------------------------------------------------------
    // 启动投屏：直接把整个中控镜像到仪表盘
    // ------------------------------------------------------------------

    private void onStartClicked() {
        DiagnosticLog.append("点击开始投屏, engine=" + AppPrefs.getEngine(this));
        // 注意：仪表盘画面走 Presentation（应用窗口层），不再需要悬浮窗权限。
        // 不在 UI 层拦截“找不到仪表盘屏”：找不到时由 MirrorService 尝试 incall 激活后重试。
        // 普通安装先申请媒体投影授权，direct(priv-app) 直接启动服务。
        String engine = AppPrefs.getEngine(this);

        // Root 守护进程帧流引擎（首选，v1.33 起走 JPEG 传输，体积远小于裸 RGBA）：
        // init.rc 开机启动守护进程，App 连本地 socket 收帧，全程免 su 免密码免授权。
        // 服务内会按 socket→root_stream→root_capture→direct 顺序自动降级。
        if ("root_stream".equals(engine) || "auto".equals(engine)) {
            MirrorService.start(this, "root_socket", 0, null);
            return;
        }

        // Root 截屏引擎（验证级低帧率）：无需授权，su 循环 screencap。
        if ("root_capture".equals(engine)) {
            MirrorService.start(this, "root_capture", 0, null);
            return;
        }

        // 直连镜像：显式选择，或（普通安装无特权权限时）改走媒体投影。
        // 选「直连镜像」也会先试"安全虚拟显示(T2)"，5 秒无帧自动回退普通 AUTO_MIRROR。
        if (AppPrefs.hasCapturePermission(this) && "direct".equals(engine)) {
            MirrorService.start(this, "direct", 0, null);
            return;
        }

        // 普通安装：统一走媒体投影(截屏)，先申请授权
        if ("direct".equals(engine)) {
            Toast.makeText(this, R.string.direct_needs_privapp, Toast.LENGTH_LONG).show();
        }

        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                MirrorService.start(this, "media_projection", resultCode, data);
            } else {
                Toast.makeText(this, "未授予投屏授权", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ------------------------------------------------------------------
    // 画面调整 + 日志导出
    // ------------------------------------------------------------------

    private void attachCropListener(SeekBar bar, java.util.function.IntConsumer apply) {
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                apply.accept(progress);
                MirrorService.requestAdjust();
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
    }

    private void resetCrop() {
        AppPrefs.setCropTop(this, 0);
        AppPrefs.setCropBottom(this, 0);
        AppPrefs.setCropLeft(this, 0);
        AppPrefs.setCropRight(this, 0);
        mCropTop.setProgress(0);
        mCropBottom.setProgress(0);
        mCropLeft.setProgress(0);
        mCropRight.setProgress(0);
        MirrorService.requestAdjust();
        DiagnosticLog.append("画面裁剪复位");
        Toast.makeText(this, R.string.btn_reset, Toast.LENGTH_SHORT).show();
    }

    private void exportLog() {
        StringBuilder sb = new StringBuilder();
        sb.append("仪表盘投屏 诊断报告\n");
        sb.append("版本: v").append(versionName()).append("\n");
        sb.append("导出时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append("\n");
        sb.append("设备: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n");
        sb.append("系统: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("指纹: ").append(Build.FINGERPRINT).append("\n");
        sb.append("引擎设置: ").append(AppPrefs.getEngine(this)).append("\n");
        sb.append("仪表盘画面: Presentation(应用窗口层，无需悬浮窗权限)\n");
        sb.append("直连镜像权限: ").append(AppPrefs.hasCapturePermission(this) ? "已授予" : "未授予").append("\n");
        sb.append("画面裁剪: 上=").append(AppPrefs.getCropTop(this))
                .append(" 下=").append(AppPrefs.getCropBottom(this))
                .append(" 左=").append(AppPrefs.getCropLeft(this))
                .append(" 右=").append(AppPrefs.getCropRight(this)).append("\n");
        sb.append("\n==== 日志 ====\n").append(DiagnosticLog.dump());

        String fileName = "clustermirror_diag_" +
                new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".txt";
        DiagnosticExportStore.Result r = DiagnosticExportStore.save(this, fileName, sb.toString());
        if (r == null) {
            Toast.makeText(this, R.string.export_fail, Toast.LENGTH_LONG).show();
            DiagnosticLog.append("导出诊断日志失败");
            return;
        }
        if (r.uri != null) {
            Toast.makeText(this, R.string.export_q_ok + fileName, Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, R.string.export_path_hint + "\n" + r.path, Toast.LENGTH_LONG).show();
        }
        DiagnosticLog.append("导出诊断日志 -> " + (r.uri != null ? r.uri.toString() : r.path));
    }

    // ------------------------------------------------------------------
    // UI 刷新
    // ------------------------------------------------------------------

    private void updateStatusUi(boolean running, String engine) {
        mBtnStart.setEnabled(!running);
        mBtnStop.setEnabled(running);
        if (running) {
            mStatusTitle.setText(R.string.status_mirroring);
            mStatusTitle.setTextColor(0xFF1E8E3E);
            mTargetInfo.setText(getString(R.string.label_target) + "：" + MirrorService.getTargetSummary());
        } else {
            mStatusTitle.setText(R.string.status_idle);
            mStatusTitle.setTextColor(0xFFE0483E);
            Display cluster = DisplayHelper.findClusterDisplay(this);
            mTargetInfo.setText(cluster != null
                    ? "已找到仪表盘：屏幕 #" + cluster.getDisplayId()
                    : getString(R.string.no_display));
        }

        String engineLabel;
        if (running && "direct".equals(engine)) engineLabel = getString(R.string.engine_direct);
        else if (running && "media_projection".equals(engine)) engineLabel = getString(R.string.engine_projection);
        else if (running && "root_socket".equals(engine)) engineLabel = getString(R.string.engine_root_socket);
        else if (running && "root_stream".equals(engine)) engineLabel = getString(R.string.engine_root_stream);
        else if (running && "root_capture".equals(engine)) engineLabel = getString(R.string.engine_root);
        else engineLabel = getString(R.string.status_idle);
        mEngineStatus.setText(getString(R.string.engine_active) + "：" + engineLabel);

        // T2 测试：把阶段性结论直接显示在界面上。
        // 本车投屏只能在 U 盘模式下进行，而那时没有 adb，界面是唯一能当场看到结果的通道。
        String t2 = MirrorService.getT2Result();
        if (t2 != null && t2.length() > 0) {
            mEngineStatus.setText(t2);
            if (t2.startsWith("✅")) mEngineStatus.setTextColor(0xFF1E8E3E);
            else if (t2.startsWith("❌")) mEngineStatus.setTextColor(0xFFE0483E);
            else mEngineStatus.setTextColor(0xFF8A6D00);
        }
    }

    private void refreshDisplays() {
        StringBuilder sb = new StringBuilder();
        sb.append("版本: ").append(versionName()).append("\n");
        String t2 = MirrorService.getT2Result();
        sb.append("【T2 测试结论】").append(t2 == null || t2.length() == 0 ? "（还没开始）" : t2).append("\n\n");
        sb.append(DisplayHelper.listDisplays(this)).append("\n\n");
        sb.append("直连镜像权限(CAPTURE_VIDEO_OUTPUT)：")
                .append(AppPrefs.hasCapturePermission(this) ? "已授予(priv-app)" : "未授予(普通安装，投屏走媒体投影截屏)")
                .append("\n");
        // T2 测试：安全虚拟显示权限（决定"无守护进程"方案能否成立）
        sb.append("安全虚拟显示权限(CAPTURE_SECURE_VIDEO_OUTPUT)：")
                .append(AppPrefs.hasSecureCapturePermission(this) ? "已授予 ✅ T2 前置条件满足" : "未授予 ❌ 需 priv-app + 白名单")
                .append("\n系统：").append(Build.FINGERPRINT);
        mDisplaysList.setText(sb.toString());
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }
}
