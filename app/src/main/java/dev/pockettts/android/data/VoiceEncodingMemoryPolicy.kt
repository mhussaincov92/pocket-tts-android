package dev.pockettts.android.data

/**
 * A deterministic fallback policy for voice cloning when a phone runs short of memory.
 * Retry only genuine allocation failures; other model or audio errors should be shown directly.
 */
object VoiceEncodingMemoryPolicy {
    private val shorterLengths = listOf(45, 30, 20, 15, 10, 5)

    fun retryLengths(requestedSeconds: Int): List<Int> {
        require(requestedSeconds in 1..60) {
            "Requested voice sample length must be between 1 and 60 seconds."
        }
        return (listOf(requestedSeconds) + shorterLengths.filter { it < requestedSeconds }).distinct()
    }

    fun isMemoryAllocationFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        val visited = HashSet<Throwable>()
        val markers = listOf(
            "failed to allocate memory",
            "allocate raw internal",
            "bad allocation",
            "std::bad_alloc",
            "out of memory",
            "memory allocation",
        )
        while (current != null && visited.add(current)) {
            if (current is OutOfMemoryError) return true
            val message = current.message?.lowercase().orEmpty()
            if (markers.any(message::contains)) return true
            current = current.cause
        }
        return false
    }
}
