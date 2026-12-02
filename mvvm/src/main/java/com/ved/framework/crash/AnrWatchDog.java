package com.ved.framework.crash;

import android.os.Handler;
import android.os.Looper;

import com.ved.framework.utils.KLog;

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
            Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
            if (handler != null) {
                handler.uncaughtException(mainThread, anr);
            }
        } catch (Throwable t) {
            // watchdog 自身绝不能崩：异常吞掉并记录，冷却后继续探测
            KLog.e(TAG, "ANR watchdog failed to handle anr: " + t);
        }
    }
}
