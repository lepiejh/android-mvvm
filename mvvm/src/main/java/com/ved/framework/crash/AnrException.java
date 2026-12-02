package com.ved.framework.crash;

import androidx.annotation.NonNull;

/**
 * ANR（应用无响应）异常：由 {@link AnrWatchDog} 检测到主线程阻塞超时后构造，
 * 注入 {@link CustomActivityOnCrash} 的既有崩溃处理链——复用时间戳防循环、
 * 响应策略分派与 DefaultErrorActivity 展示，不为 ANR 新增任何分派分支。
 * <p>{@code printStackTrace()} 的输出即错误页「错误详情」中展示的内容：
 * 第一行说明（阻塞时长）+ 被阻塞主线程当时的调用栈（卡在哪里一目了然）。
 */
final class AnrException extends Throwable {

    private static final long serialVersionUID = 1L;

    /**
     * @param timeoutMs          watchdog 判定阈值（主线程阻塞超过该时长即触发）
     * @param blockedThreadName  被阻塞线程名（通常为 "main"）
     * @param blockedThreadStack 被阻塞线程当时的调用栈快照
     */
    AnrException(long timeoutMs, @NonNull String blockedThreadName,
                 @NonNull StackTraceElement[] blockedThreadStack) {
        super("ANR: 线程 '" + blockedThreadName + "' 已阻塞超过 " + timeoutMs
                + "ms（应用层 watchdog 检测，非系统 ANR 弹窗）\n"
                + "以下为被阻塞线程当时的调用栈：");
        setStackTrace(blockedThreadStack.clone());
    }
}
