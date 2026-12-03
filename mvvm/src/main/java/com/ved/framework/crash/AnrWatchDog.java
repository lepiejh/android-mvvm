package com.ved.framework.crash;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.ved.framework.utils.KLog;
import com.ved.framework.utils.Utils;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * 主线程 watchdog（看门狗）：Android 应用层拿不到系统 ANR 回调（/data/anr/ 需系统权限），
 * 采用与 ANR-WatchDog / BlockCanary 同款的探测方案——
 * 后台线程周期性向主线程 post 一个探针任务，若超过阈值仍未执行，
 * 说明主线程被阻塞（软 ANR），此时抓取主线程调用栈构造 {@link AnrException}，
 * 交给 {@link CustomActivityOnCrash} 的 UncaughtExceptionHandler 处理：
 * <ul>
 *     <li>复用全部既有处置（时间戳防循环 → 策略分派 → DefaultErrorActivity），
 *         ANR 详情随 EXTRA_STACK_TRACE 展示在错误页；</li>
 *     <li>若主线程只是执行了耗时消息（ANR 后自行恢复），startActivity 请求已在
 *         system_server 排队，恢复后错误页照常弹出；若主线程永久死锁，
 *         错误页无法弹出，由系统 ANR 弹窗兜底——应用层方案的能力边界。</li>
 * </ul>
 * 检测为「软 ANR」语义：主线程繁忙（连续处理大量消息）也可能超过阈值被误判，
 * 阈值建议不低于 5000ms（与系统输入事件 ANR 阈值一致）。
 */
final class AnrWatchDog extends Thread {

    private static final String TAG = "AnrWatchDog";

    /** ANR 触发后的冷却期：uncaughtException 链通常已杀进程，线程随之消亡；
     *  若走了 DelegatePreviousHandler 等未杀进程的分支，避免连续 ANR 反复弹页 */
    private static final long COOLDOWN_MS = 10_000;

    /** ANR 落盘记录保留份数 */
    private static final int ANR_TRACE_KEEP = 5;

    private final long timeoutMs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** 主线程探针：执行到即证明主线程活着 */
    private volatile boolean mainTicked;

    private final Runnable probe = () -> mainTicked = true;

    private AnrWatchDog(long timeoutMs) {
        super("CAOC-AnrWatchDog");
        this.timeoutMs = timeoutMs;
        setDaemon(true);
    }

    /**
     * 启动 watchdog（daemon 线程，进程结束自动消亡）。
     *
     * @param timeoutMs 主线程阻塞判定阈值（毫秒）
     */
    static void install(long timeoutMs) {
        new AnrWatchDog(timeoutMs).start();
    }

    @Override
    public void run() {
        KLog.i(TAG, "ANR watchdog started, timeout = " + timeoutMs + "ms");
        while (!isInterrupted()) {
            mainTicked = false;
            mainHandler.post(probe);
            try {
                sleep(timeoutMs);
            } catch (InterruptedException e) {
                break;
            }
            if (!mainTicked) {
                onAnrDetected();
                try {
                    sleep(COOLDOWN_MS);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    /** 构造 ANR 异常并注入既有崩溃处理链 */
    private void onAnrDetected() {
        try {
            KLog.e(TAG, "ANR detected: main thread blocked for more than " + timeoutMs + "ms");
            Thread mainThread = Looper.getMainLooper().getThread();
            AnrException anr = new AnrException(timeoutMs, mainThread.getName(), mainThread.getStackTrace());
            // 先无条件落盘再走处理链：错误页可能因主线程死锁、崩溃循环判定或系统拦截而弹不出来，
            // 文件是唯一可靠的现场证据（阻塞时长 + 主线程完整栈），下次启动/调试时可直接查看
            dumpAnrToFile(anr);
            Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
            if (handler != null) {
                handler.uncaughtException(mainThread, anr);
            }
        } catch (Throwable t) {
            // watchdog 自身绝不能崩：异常吞掉并记录，冷却后继续探测
            KLog.e(TAG, "ANR watchdog failed to handle anr: " + t);
        }
    }

    /**
     * ANR 现场落盘到 files/anr/anr_时间戳.txt（应用内部存储，无需任何权限）。
     * 故意不走 KLog.init/initFileLog 开关——使用者经常在 release 包关闭日志，
     * 而 ANR 现场恰恰在 release 上才最需要留存。
     */
    private static void dumpAnrToFile(AnrException anr) {
        try {
            Context ctx = Utils.getContext();
            if (ctx == null) {
                return;
            }
            File dir = new File(ctx.getFilesDir(), "anr");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File file = new File(dir, "anr_" + stamp + ".txt");
            StringWriter sw = new StringWriter();
            anr.printStackTrace(new PrintWriter(sw));
            try (FileWriter fw = new FileWriter(file)) {
                fw.write(sw.toString());
            }
            KLog.e(TAG, "ANR trace saved: " + file.getAbsolutePath());
            pruneOldTraces(dir);
        } catch (Throwable t) {
            KLog.e(TAG, "Failed to save anr trace: " + t);
        }
    }

    /** 只保留最近 {@link #ANR_TRACE_KEEP} 份 ANR 记录，防止无限堆积 */
    private static void pruneOldTraces(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= ANR_TRACE_KEEP) {
            return;
        }
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = ANR_TRACE_KEEP; i < files.length; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }
}
