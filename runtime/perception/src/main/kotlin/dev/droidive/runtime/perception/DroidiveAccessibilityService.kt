package dev.droidive.runtime.perception

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicLong

/**
 * Accessibility connection owned by the user through Android settings. It updates lightweight
 * connection state from events; it never traverses or uploads the interface tree automatically.
 */
class DroidiveAccessibilityService : AccessibilityService() {
    private val generation = AtomicLong(0)

    @Volatile var lastEventPackage: String? = null
        private set
    @Volatile var lastEventElapsedMs: Long = 0L
        private set
    @Volatile var lastEventType: Int = 0
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        generation.incrementAndGet()
        lastEventPackage = event.packageName?.toString()
        lastEventType = event.eventType
        lastEventElapsedMs = System.nanoTime() / 1_000_000L
    }

    override fun onInterrupt() {
        // No continuous work is performed in this callback.
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    fun currentGeneration(): Long = generation.get()

    fun incrementLocalGeneration(): Long = generation.incrementAndGet()

    companion object {
        @Volatile
        var instance: DroidiveAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null

        fun current(): DroidiveAccessibilityService? = instance
    }
}
