/*
 *  Copyright 2017 Google Inc.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package com.ved.framework.bus.event;

import com.ved.framework.utils.KLog;

import java.util.concurrent.atomic.AtomicBoolean;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

/**
 * A lifecycle-aware observable that sends only new updates after subscription, used for events like
 * navigation and Snackbar messages.
 * <p>
 * This avoids a common problem with events: on configuration change (like rotation) an update
 * can be emitted if the observer is active. This LiveData only calls the observable if there's
 * an explicit call to setValue() or call().
 * <p>
 * Note that only one observer is going to be notified of changes.
 * <p>
 * <b>设计约束（勿改，曾因误"加固"导致平板上按钮事件被静默吞掉）：</b>
 * <ul>
 *     <li>不要在 setValue 里做「observer/owner 是否存活」检查再决定丢弃事件——
 *         LiveData 内部的 LifecycleBoundObserver 会动态管理活跃性并在 DESTROYED 时自动反注册，
 *         外部缓存的 owner 快照会过期（如页面 B observe 覆盖 A、B 销毁后返回 A，
 *         快照指向已销毁的 B，而活跃的 A 的事件被误丢）；</li>
 *     <li>不要用 WeakReference 包装 observer——super.observe() 后 LiveData 本就强持有它，
 *         弱引用毫无必要，反而引入依赖 GC 的判断；</li>
 *     <li>不要在重复 observe 时 removeObserver 旧订阅——多 observer 场景由
 *         mPending 的 CAS 保证只有一个收到，移除会改变通知对象并可能泄漏内部订阅。</li>
 * </ul>
 */
public class SingleLiveEvent<T> extends MutableLiveData<T> {

    private static final String TAG = "SingleLiveEvent";

    private final AtomicBoolean mPending = new AtomicBoolean(false);

    @MainThread
    public void observe(@NonNull LifecycleOwner owner, @NonNull final Observer<? super T> observer) {

        if (hasActiveObservers()) {
            KLog.w(TAG, "Multiple observers registered but only one will be notified of changes.");
        }

        // Observe the internal MutableLiveData
        super.observe(owner, new Observer<T>() {
            @Override
            public void onChanged(@Nullable T t) {
                if (mPending.compareAndSet(true, false)) {
                    try {
                        observer.onChanged(t);
                    } catch (Exception e) {
                        KLog.e(TAG, e.getMessage());
                    }
                }
            }
        });
    }

    @MainThread
    public void setValue(@Nullable T t) {
        mPending.set(true);
        super.setValue(t);
    }

    /**
     * Used for cases where T is Void, to make calls cleaner.
     */
    @MainThread
    public void call() {
        setValue(null);
    }
}
