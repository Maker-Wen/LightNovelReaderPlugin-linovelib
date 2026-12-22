package io.nightfish.lightnovelreader.plugin.linovelib.source

import kotlinx.coroutines.CompletableDeferred
import java.lang.ref.WeakReference

/** 只在主线程读写。T 在插件里是阅读器的 Activity。 */
internal class LinovelibSearchWindow<T : Any>(
    private val initialWindow: () -> T?,
    private val usable: (T) -> Boolean,
    private val onMissingInitialWindow: () -> Unit,
) {
    // 只在刚启用、还没有收到生命周期通知时，才允许从系统查找已有窗口。
    private var foreground: WeakReference<T>? = null
    private var waiting: CompletableDeferred<Unit>? = null
    private var closed = false

    fun resume(owner: T) {
        if (closed) return
        foreground = WeakReference(owner)
        waiting?.complete(Unit)
    }

    fun pause(owner: T) {
        if (foreground == null || foreground?.get() === owner) foreground = WeakReference(null)
    }

    fun close() {
        closed = true
        foreground?.clear()
        waiting?.complete(Unit)
    }

    suspend fun await(): T {
        if (foreground == null && !closed) {
            val owner = initialWindow()?.takeIf(usable)
            if (owner != null) resume(owner) else onMissingInitialWindow()
        }
        while (!closed) {
            foreground?.get()?.takeIf(usable)?.let { return it }
            // 搜索会话串行请求验证码。只等下一次恢复，不持有已经暂停的窗口。
            val resumed = CompletableDeferred<Unit>()
            waiting = resumed
            try {
                resumed.await()
            } finally {
                waiting = null
            }
        }
        throw SearchVerificationCancelled()
    }
}
