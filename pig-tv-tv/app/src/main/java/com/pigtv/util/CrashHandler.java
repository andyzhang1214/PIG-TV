package com.pigtv.util;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃日志落盘。
 *
 * TV 版原来完全没有 UncaughtExceptionHandler —— 崩了只有一句「很抱歉，影视已停止运行」，
 * 拿不到任何堆栈，排查只能靠猜。这里把 Java 层未捕获异常写进文件，
 * 用户把文件内容发回来就能直接定位。
 *
 * 注意：native 崩溃（SIGSEGV，比如 quickjs 求值 ESM、加固壳解密）走不到这里，
 * 那种只能靠 adb logcat。
 */
public class CrashHandler implements Thread.UncaughtExceptionHandler {

    private static final String TAG = "CrashHandler";
    private static final String FILE_NAME = "PTV-崩溃日志.txt";

    private final Context appContext;
    private final Thread.UncaughtExceptionHandler defaultHandler;

    private CrashHandler(Context ctx) {
        this.appContext = ctx.getApplicationContext();
        this.defaultHandler = Thread.getDefaultUncaughtExceptionHandler();
    }

    public static void install(Context ctx) {
        if (ctx == null) return;
        Thread.UncaughtExceptionHandler cur = Thread.getDefaultUncaughtExceptionHandler();
        if (cur instanceof CrashHandler) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(ctx));
    }

    @Override
    public void uncaughtException(Thread thread, Throwable ex) {
        try {
            String text = buildReport(thread, ex);
            Log.e(TAG, text);
            writeFile(text);
        } catch (Throwable ignored) {
            // 记日志本身不能再崩，否则就死循环了
        }
        // 交回系统默认处理：该弹「已停止运行」还是弹，但从这一刻起我们有日志了
        if (defaultHandler != null) {
            defaultHandler.uncaughtException(thread, ex);
        } else {
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(10);
        }
    }

    private String buildReport(Thread thread, Throwable ex) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        try {
            ex.printStackTrace(pw);
        } catch (Throwable ignored) {
        }
        pw.flush();
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
        return "\n================ 崩溃 " + time + " ================\n"
                + "线程: " + (thread == null ? "?" : thread.getName()) + "\n"
                + "机型: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "系统: Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "版本: " + versionName() + "\n"
                + "堆栈:\n" + sw + "\n";
    }

    private String versionName() {
        try {
            return appContext.getPackageManager()
                    .getPackageInfo(appContext.getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /**
     * 取「上次崩溃」并把它从待读状态里摘掉（改名为 .old.txt，不删，留着继续查）。
     * <p>
     * 三个落点都要试：Download 是首选，但电视上「所有文件访问权限」经常没开，
     * 那时 writeFile 会退到 App 外部目录甚至内部目录 —— 只看 Download 就永远读不到。
     * 读不到就返回 null，调用方静默跳过，不要因为查日志把首页搞崩。
     *
     * @return 最近一次崩溃的报告；没有则 null
     */
    public static String consumeLast(Context ctx) {
        if (ctx == null) return null;
        for (File f : candidatesOf(ctx)) {
            if (f == null || !f.exists() || f.length() == 0) continue;
            String all;
            try {
                all = readAll(f);
            } catch (Throwable t) {
                continue;
            }
            // 同一份文件可能累积了好几次崩溃，只把最后一段给用户看（前面的是历史）
            int at = all.lastIndexOf("================ 崩溃 ");
            String last = at > 0 ? all.substring(at) : all;
            if (last.trim().length() == 0) continue;
            try {
                File bak = new File(f.getParentFile(), "PTV-崩溃日志.old.txt");
                //noinspection ResultOfMethodCallIgnored
                bak.delete();
                //noinspection ResultOfMethodCallIgnored
                f.renameTo(bak);
            } catch (Throwable ignored) {
            }
            return last;
        }
        return null;
    }

    private static String readAll(File f) throws Exception {
        java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) {
            sb.append(line).append('\n');
            // 一份日志正常几 KB，真遇到异常膨胀的也只取前 64KB，别把内存吃掉
            if (sb.length() > 65536) break;
        }
        br.close();
        return sb.toString();
    }

    private void writeFile(String text) {
        // 优先写 Download（用户能直接翻到）；不行退到 App 外部私有目录，最后退内部目录
        for (File f : candidates()) {
            if (f == null) continue;
            try {
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileWriter fw = new FileWriter(f, true);
                fw.write(text);
                fw.flush();
                fw.close();
                Log.e(TAG, "崩溃日志已写入 " + f.getAbsolutePath());
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private File[] candidates() {
        return candidatesOf(appContext);
    }

    /** 日志可能落在哪三处：Download（首选）→ App 外部目录 → App 内部目录 */
    private static File[] candidatesOf(Context ctx) {
        if (ctx == null) return new File[0];
        File dl = null;
        try {
            dl = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), FILE_NAME);
        } catch (Throwable ignored) {
        }
        File ext = null;
        try {
            ext = ctx.getExternalFilesDir(null);
        } catch (Throwable ignored) {
        }
        File extFile = ext == null ? null : new File(ext, FILE_NAME);
        File data = new File(ctx.getFilesDir(), FILE_NAME);
        return new File[]{dl, extFile, data};
    }
}
