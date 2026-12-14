package studio.veyra.app

import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock

/** Serial decoder owns the codec; pause retains one in-flight frame. */
class PlaybackSession(@JvmField val uri: String) {
    private external fun nativeResetClock()
    private external fun nativeDelayNs(pts: Long, now: Long): Long
    @JvmField val cancel = AtomicBoolean(false)
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var paused = false
    private var revision = 0L
    private var clockRevision = -1L
    private var rangeIn = -1L
    private var rangeOut = 0L
    private var rangeStart = 0L
    private var rangeEnd = 0L
    private var lastSource = -1L
    class RangeEnd : CancellationException()

    fun setRange(input: Long, output: Long, start: Long, end: Long) = lock.withLock {
        require(input >= 0 && output > input && start >= 0 && end > start)
        rangeIn = input; rangeOut = output; rangeStart = start; rangeEnd = end; lastSource = -1
    }
    fun lastSource(): Long = lock.withLock { lastSource }
    fun pause() = lock.withLock { paused = true; revision++; changed.signalAll() }
    fun resume() = lock.withLock { paused = false; revision++; changed.signalAll() }
    fun resetTiming() = lock.withLock { revision++; changed.signalAll() }
    fun close() = lock.withLock { cancel.set(true); changed.signalAll() }
    private fun check() { if (cancel.get()) throw CancellationException() }
    private fun waitForChange(ms: Long) {
        try { changed.await(ms, TimeUnit.MILLISECONDS) }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw CancellationException() }
    }
    /** No unbounded queue; source timestamps are mapped onto composition time. */
    fun offer(frame: VideoFrame, target: VulkanPreview, paced: Boolean) = lock.withLock {
        check()
        val source = frame.pts
        val mapped = if (rangeIn >= 0) {
            if (source >= rangeOut) throw RangeEnd()
            if (source < rangeIn || source <= lastSource) return@withLock
            val pts = Math.addExact(rangeStart, source - rangeIn)
            if (pts >= rangeEnd) throw RangeEnd()
            frame.withPts(pts)
        } else frame
        var pendingSince = System.nanoTime()
        while (true) {
            check()
            if (paused) { waitForChange(100); pendingSince = System.nanoTime(); continue }
            if (clockRevision != revision) {
                nativeResetClock(); clockRevision = revision; pendingSince = System.nanoTime()
            }
            check(!target.failed()) { "Preview surface unavailable" }
            if (target.pending()) {
                check(System.nanoTime() - pendingSince <= 2_000_000_000L) { "Preview frame presentation timed out" }
                waitForChange(2); continue
            }
            val delay = if (paced) nativeDelayNs(mapped.pts, System.nanoTime()) else 0L
            if (delay > 0) { waitForChange((delay / 1_000_000).coerceIn(1, 10)); continue }
            check(); target.showFrame(mapped); lastSource = source; return@withLock
        }
    }
    fun awaitRunning() = lock.withLock {
        check(); while (paused) { waitForChange(100); check() }
    }
    fun offerComposite(frame: CompositeFrame, target: VulkanPreview, paced: Boolean) = lock.withLock {
        var pendingSince = System.nanoTime()
        while (true) {
            check()
            if (paused) { waitForChange(100); pendingSince = System.nanoTime(); continue }
            if (clockRevision != revision) { nativeResetClock(); clockRevision = revision; pendingSince = System.nanoTime() }
            check(!target.failed()) { "Preview surface unavailable" }
            if (target.pending()) {
                check(System.nanoTime() - pendingSince <= 2_000_000_000L) { "Composition presentation timed out" }
                waitForChange(2); continue
            }
            val delay = if (paced) nativeDelayNs(frame.pts, System.nanoTime()) else 0L
            if (delay > 0) { waitForChange((delay/1_000_000).coerceIn(1,10)); continue }
            check(); target.showComposite(frame); return@withLock
        }
    }
    fun drain(target: VulkanPreview) = lock.withLock {
        var since = System.nanoTime()
        while (target.pending() && !target.failed()) {
            check()
            if (paused) { waitForChange(100); since = System.nanoTime(); continue }
            check(System.nanoTime() - since <= 2_000_000_000L) { "Final frame presentation timed out" }
            waitForChange(2)
        }
        check()
        check(!target.failed()) { "Preview surface unavailable" }
    }
}
