package io.nightfish.lightnovelreader.plugin.linovelib.source

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LinovelibSearchWindowTest {
    private class Window(var usable: Boolean = true)
    private var focused: Window? = null
    private var hints = 0
    private val windows = LinovelibSearchWindow({ focused }, Window::usable) { hints++ }

    @Test
    fun backgroundSearchWaitsForResumeEvenIfThePausedWindowStillHasFocus() = runBlocking {
        val old = Window()
        windows.resume(old)
        windows.pause(old)
        focused = old
        val search = async(start = CoroutineStart.UNDISPATCHED) { windows.await() }
        assertFalse(search.isCompleted)
        assertEquals(0, hints)
        val next = Window()
        windows.resume(next)
        windows.pause(old)
        assertSame(next, withTimeout(1000) { search.await() })
    }

    @Test
    fun refreshingAfterEnableReusesTheWindowUntilItPauses() = runBlocking {
        val owner = Window()
        focused = owner
        assertSame(owner, windows.await())
        focused = null
        assertSame(owner, withTimeout(1000) { windows.await() })
        assertEquals(0, hints)
    }

    @Test
    fun pauseImmediatelyAfterEnablingSuppressesTheInitialHintAndStaleFocus() = runBlocking {
        val old = Window()
        focused = old
        windows.pause(old)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { windows.await() }
        assertFalse(pending.isCompleted)
        assertEquals(0, hints)
        windows.resume(old)
        windows.pause(old)
        yield()
        assertFalse(pending.isCompleted)
        val next = Window()
        windows.resume(next)
        assertSame(next, withTimeout(1000) { pending.await() })
    }

    @Test
    fun missingInitialWindowHintsOnceAndSkipsFinishingScreens() = runBlocking {
        val search = async(start = CoroutineStart.UNDISPATCHED) { windows.await() }
        assertFalse(search.isCompleted)
        assertEquals(1, hints)
        windows.resume(Window(usable = false))
        yield()
        assertFalse(search.isCompleted)
        val next = Window()
        windows.resume(next)
        assertSame(next, withTimeout(1000) { search.await() })
        assertEquals(1, hints)
    }

    @Test
    fun unloadEndsPendingSearchAndLateResumeCannotReviveIt() = runBlocking {
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { windows.await() }.exceptionOrNull()
        }
        assertFalse(pending.isCompleted)
        windows.close()
        windows.resume(Window())
        assertTrue(withTimeout(1000) { pending.await() } is SearchVerificationCancelled)
    }

    @Test
    fun cancellingAWaitingSearchLeavesTheNextSearchUsable() = runBlocking {
        val pending = async(start = CoroutineStart.UNDISPATCHED) { windows.await() }
        pending.cancelAndJoin()
        val next = Window()
        windows.resume(next)
        assertSame(next, windows.await())
        assertTrue(pending.isCancelled)
    }
}
