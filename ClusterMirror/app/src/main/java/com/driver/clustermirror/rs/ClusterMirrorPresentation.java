package com.driver.clustermirror.rs;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 在仪表盘辅助屏(display #N)上显示镜像画面的 Presentation。
 *
 * 渲染承载：TextureView（提供 Surface，供 H264Decoder 硬解直接上屏，对标 DiPlay 整机镜像链路）。
 * 同时保留 MirrorFrameView（普通 View）作为 RGBA 裸帧回退路径。
 *
 * 关键：投影激活序列（InCallClusterBridge.openProjection）完整走通后，TextureView 的独立
 * Surface 层能被 incall 转发到物理仪表盘（DiPlay 实车已验证同一链路）。
 */
public class ClusterMirrorPresentation extends Presentation {

    private static final String TAG = "ClusterMirror/Presentation";

    private MirrorFrameView mFrameView;
    private TextureView mTextureView;
    private TextView mStatusLayer;
    private Surface mTextureSurface;

    /** TextureView 就绪时回调，把 Surface 交给镜像服务绑定解码器。 */
    public interface SurfaceReadyListener {
        void onSurfaceReady(Surface surface);
        void onSurfaceDestroyed();
    }

    private SurfaceReadyListener mSurfaceListener;

    public ClusterMirrorPresentation(Context outerContext, Display display) {
        super(outerContext, display);
        setCancelable(false);
    }

    public void setSurfaceReadyListener(SurfaceReadyListener listener) {
        mSurfaceListener = listener;
    }

    private String versionName() {
        try {
            return getContext().getPackageManager().getPackageInfo(
                    getContext().getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private String basePlaceholder(String status) {
        return "ClusterMirror 诊断占位层  v" + versionName() + "\n\n" +
                "【若你能看到这段文字】\n" +
                "  = Presentation 窗口 + incall 投影通道已通\n" +
                "  黑屏原因 = 画面源没写进 TextureView\n\n" +
                "【若仪表盘是纯黑 / 显示高德】\n" +
                "  = 投影源没切到本窗口，需修激活序列\n\n" +
                "状态: " + status;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window win = getWindow();
        win.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);

        FrameLayout root = new FrameLayout(getContext());

        // 底层：诊断占位文字
        mStatusLayer = new TextView(getContext());
        mStatusLayer.setGravity(Gravity.CENTER);
        mStatusLayer.setTextColor(Color.rgb(64, 224, 255));
        mStatusLayer.setBackgroundColor(Color.rgb(16, 16, 16));
        mStatusLayer.setTypeface(Typeface.MONOSPACE);
        mStatusLayer.setTextSize(22);
        mStatusLayer.setText(basePlaceholder("初始化..."));

        // 上层：TextureView（H264 硬解直上屏）
        mTextureView = new TextureView(getContext());
        mTextureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
                Log.i(TAG, "cluster TextureView surface available " + width + "x" + height);
                mTextureSurface = new Surface(texture);
                if (mSurfaceListener != null) mSurfaceListener.onSurfaceReady(mTextureSurface);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
                Log.i(TAG, "cluster TextureView surface destroyed");
                if (mSurfaceListener != null) mSurfaceListener.onSurfaceDestroyed();
                if (mTextureSurface != null) {
                    mTextureSurface.release();
                    mTextureSurface = null;
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture texture) {
            }
        });

        // 回退层：普通 View（RGBA 裸帧 Canvas 绘制）
        mFrameView = new MirrorFrameView(getContext());

        root.addView(mStatusLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(mTextureView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(mFrameView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        win.addContentView(root, new WindowManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** 当前 TextureView 的 Surface（可能尚未就绪，为 null）。 */
    public Surface getTextureSurface() {
        return mTextureSurface;
    }

    /** 回退路径：普通 View 绘制 RGBA 帧。 */
    public MirrorFrameView getFrameView() {
        return mFrameView;
    }

    /** 更新占位文字（跨线程安全）。 */
    public void updateStatus(final String status) {
        if (mStatusLayer == null) return;
        mStatusLayer.post(new Runnable() {
            @Override
            public void run() {
                mStatusLayer.setText(basePlaceholder(status));
            }
        });
    }
}
