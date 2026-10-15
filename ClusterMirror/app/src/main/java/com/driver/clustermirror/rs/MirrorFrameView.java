package com.driver.clustermirror.rs;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.util.Log;
import android.view.Surface;
import android.view.View;

/**
 * 用普通 View 承载主屏镜像帧（onDraw 里 Canvas 绘制）。
 *
 * 关键：UNI-V 仪表盘的 HDMI 转发管线对"普通 View 的窗口显示列表"是放行的
 * （诊断占位 TextView 能上屏即为证据），而对 TextureView / SurfaceView 的
 * 独立 Surface 层不可靠（实测只显示占位文字、看不到 TextureView 的帧）。
 * 因此改用普通 View + onDraw 绘制，走与占位文字完全相同的窗口路径，保证上屏。
 */
public class MirrorFrameView extends View {
    private static final String TAG = "ClusterMirror/FrameView";
    private Bitmap mBitmap;
    private final Matrix mMatrix = new Matrix();
    private boolean mDrawnLogged;

    /** 可选：直接绘制到独立 Surface（用于验证 TextureView Surface 层能否上屏）。 */
    private Surface mDirectSurface;
    private final Rect mDstRect = new Rect();

    // ------------------------------------------------------------------
    // 帧率探针（v1.35）：实车反馈「跟手性和以前差不多」但没有任何数字，
    // 这里分别统计【送帧】和【上屏】两个速率，每 3 秒写一行 [帧率] 日志。
    //   送帧 = setFrame 被调用的频率（源头给了多少帧）
    //   上屏 = onDraw / drawToSurface 真正执行的频率（仪表盘真正画了多少帧）
    // 两者差距大 → 瓶颈在 View 绘制/合成；两者都低 → 瓶颈在采集侧。
    // ------------------------------------------------------------------
    private static final long FPS_WINDOW_MS = 3000L;
    private long mFpsWindowStartMs;
    private int mSentFrames;
    private int mPaintedFrames;

    public MirrorFrameView(Context context) {
        super(context);
        setWillNotDraw(false);
    }

    /** 设置直绘 Surface（TextureView 的 Surface）。null 表示关闭直绘，走 onDraw 软绘。 */
    public void setDirectSurface(Surface surface) {
        mDirectSurface = surface;
    }

    /** 更新当前帧及其变换矩阵，触发重绘。 */
    public void setFrame(Bitmap bitmap, Matrix matrix) {
        mBitmap = bitmap;
        if (matrix != null) mMatrix.set(matrix);
        mSentFrames++;
        // 若配置了直绘 Surface，直接锁定 Surface 的 Canvas 绘制（后台线程安全）
        if (mDirectSurface != null && bitmap != null && !bitmap.isRecycled()) {
            drawToSurface(bitmap);
            return;
        }
        invalidate();
        reportFpsTick("软绘(onDraw)");
    }

    /** 每满一个统计窗口就写一行帧率日志，并把窗口清零。 */
    private void reportFpsTick(String path) {
        long now = android.os.SystemClock.uptimeMillis();
        if (mFpsWindowStartMs == 0L) {
            mFpsWindowStartMs = now;
            return;
        }
        long span = now - mFpsWindowStartMs;
        if (span < FPS_WINDOW_MS) return;
        float sent = mSentFrames * 1000f / span;
        float painted = mPaintedFrames * 1000f / span;
        DiagnosticLog.append("[FPS] 引擎=" + MirrorService.getActiveEngine() + " 路径=" + path
                + " 送帧=" + String.format(java.util.Locale.US, "%.1f", sent) + "fps"
                + " 上屏=" + String.format(java.util.Locale.US, "%.1f", painted) + "fps"
                + " 窗口=" + span + "ms 送帧数=" + mSentFrames + " 上屏帧数=" + mPaintedFrames);
        mFpsWindowStartMs = now;
        mSentFrames = 0;
        mPaintedFrames = 0;
    }

    private void drawToSurface(Bitmap bmp) {
        Surface s = mDirectSurface;
        if (s == null || !s.isValid()) return;
        try {
            Canvas c = s.lockCanvas(null);
            if (c == null) return;
            try {
                c.drawColor(0xFF000000);
                int sw = s.hashCode(); // no-op 占位避免未使用
                c.drawBitmap(bmp, mMatrix, null);
            } finally {
                s.unlockCanvasAndPost(c);
            }
            mPaintedFrames++;
            if (!mDrawnLogged) {
                mDrawnLogged = true;
                Log.i(TAG, "已直绘到 Surface 首帧 " + bmp.getWidth() + "x" + bmp.getHeight());
                DiagnosticLog.append("已直绘到 TextureView Surface 首帧 (" + bmp.getWidth() + "x" + bmp.getHeight() + ")");
            }
            reportFpsTick("直绘(Surface)");
        } catch (Throwable t) {
            Log.w(TAG, "drawToSurface failed: " + t.getMessage());
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mBitmap != null && !mBitmap.isRecycled()) {
            canvas.drawBitmap(mBitmap, mMatrix, null);
            mPaintedFrames++;
            if (!mDrawnLogged) {
                mDrawnLogged = true;
                DiagnosticLog.append("MirrorFrameView.onDraw 已绘制首帧 (" + mBitmap.getWidth() + "x" + mBitmap.getHeight() + ")");
            }
        }
    }
}
