package com.quickdaily

import java.time.LocalDateTime
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test

class BetaLoggerConcurrencyTest {

    private val pattern = Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}$""")

    @Test
    fun formatLogTimestampIsThreadSafeUnderConcurrentLoad() {
        val pool = Executors.newFixedThreadPool(12)
        try {
            val base = LocalDateTime.of(2026, 12, 10, 16, 30, 45, 123_000_000)
            val tasks = (0 until 12).map { threadIndex ->
                pool.submit(Callable {
                    repeat(200) { step ->
                        val formatted = BetaLogger.formatLogTimestamp(base.plusNanos((threadIndex * 1000L + step) * 1_000_000L))
                        assertTrue("Unexpected timestamp format: $formatted", pattern.matches(formatted))
                    }
                    true
                })
            }
            tasks.forEach { assertTrue(it.get(10, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
    }
}
