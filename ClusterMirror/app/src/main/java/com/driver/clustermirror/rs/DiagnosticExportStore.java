package com.driver.clustermirror.rs;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;

/**
 * 诊断报告导出：无需文件选择器与 androidx 依赖。
 *  - Android 10+（Q+）：写入 MediaStore Downloads（公共“下载/ClusterMirror”目录）。
 *  - Android 9 及以下（本车机）：写入私有外部目录
 *      /sdcard/Android/data/&lt;pkg&gt;/files/diagnostic-reports/，返回路径供 adb pull。
 */
public final class DiagnosticExportStore {

    /** 自动写日志的固定文件名(覆盖写入，不堆积)。 */
    private static final String AUTO_LIVE_NAME = "clustermirror_diag_live.txt";
    /** 单份日志内容上限(字符)，防止无限制增长(内存缓冲已限 600 行，这里双保险)。 */
    private static final int MAX_AUTO_CHARS = 200_000;

    /** 导出结果：uri(Q+) 或 path(Android 9)。 */
    public static final class Result {
        public final Uri uri;
        public final String path;
        public final boolean savedInApp;

        Result(Uri uri, String path, boolean savedInApp) {
            this.uri = uri;
            this.path = path;
            this.savedInApp = savedInApp;
        }
    }

    private DiagnosticExportStore() {
    }

    /** 自动写日志(live)：固定文件名、覆盖写入，不归档堆积；单份内容做大小上限保护。 */
    public static void saveAuto(Context context, String report) {
        String limited = report;
        if (limited.length() > MAX_AUTO_CHARS) limited = limited.substring(0, MAX_AUTO_CHARS);
        try {
            File dir = new File(context.getFilesDir(), "diagnostic-reports");
            File file = new File(dir, AUTO_LIVE_NAME);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            try (OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(file), StandardCharsets.UTF_8)) {
                w.write(limited);
            }
        } catch (Exception ignore) {
        }
    }

    public static Result save(Context context, String fileName, String report) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                Uri uri = saveToDownloads(context.getContentResolver(), fileName, report);
                return new Result(uri, null, false);
            } catch (Exception ignore) {
            }
        }
        // Android 9(本车机)：主写内部私有目录 —— /data/data/<pkg>/files/diagnostic-reports/，
        // 与 DiPlay 一致、便于 root 车机在 /data/data 下直接 adb 查看；
        // 同时写外部一份 /sdcard/Android/data/<pkg>/files/ 作为备份。
        String internalPath = null;
        String externalPath = null;
        try {
            File internal = saveInDir(new File(context.getFilesDir(), "diagnostic-reports"), fileName, report);
            internalPath = internal.getAbsolutePath();
        } catch (Exception ignore) {
        }
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir != null) {
                File external = saveInDir(new File(dir, "diagnostic-reports"), fileName, report);
                externalPath = external.getAbsolutePath();
            }
        } catch (Exception ignore) {
        }
        if (internalPath != null) {
            return new Result(null, internalPath, true);
        }
        if (externalPath != null) {
            return new Result(null, externalPath, false);
        }
        DiagnosticLog.append("导出诊断报告失败: 内部/外部目录均不可写");
        return null;
    }

    private static File saveInDir(File dir, String fileName, String report) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("report dir unavailable");
        File file = new File(dir, fileName);
        String limited = (report.length() > MAX_AUTO_CHARS)
                ? report.substring(0, MAX_AUTO_CHARS) : report;
        try (OutputStreamWriter w = new OutputStreamWriter(
                new FileOutputStream(file), StandardCharsets.UTF_8)) {
            w.write(limited);
        }
        // 只保留最新 8 份，避免目录膨胀。
        File[] list = dir.listFiles();
        if (list != null) {
            Arrays.sort(list, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (int i = 8; i < list.length; i++) list[i].delete();
        }
        return file;
    }

    private static Uri saveToDownloads(ContentResolver resolver, String fileName, String report)
            throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
        v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
        v.put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/ClusterMirror");
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("downloads provider unavailable");
        try {
            ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "w");
            if (pfd == null) throw new IOException("open pfd failed");
            try (OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(pfd.getFileDescriptor()), StandardCharsets.UTF_8)) {
                w.write(report);
            } finally {
                pfd.close();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            if (resolver.update(uri, done, null, null) != 1) {
                throw new IOException("publish failed");
            }
            return uri;
        } catch (Exception e) {
            resolver.delete(uri, null, null);
            throw e;
        }
    }
}
