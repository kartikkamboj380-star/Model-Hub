package org.junit.jupiter.api

object Assertions {
    fun assertTrue(condition: Boolean) { if (!condition) throw AssertionError("expected true") }
    fun assertTrue(condition: Boolean, message: String) { if (!condition) throw AssertionError(message) }
    fun assertFalse(condition: Boolean) { if (condition) throw AssertionError("expected false") }
    fun assertFalse(condition: Boolean, message: String) { if (condition) throw AssertionError(message) }
    fun assertEquals(expected: Any?, actual: Any?) {
        if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>")
    }
    fun assertEquals(expected: Any?, actual: Any?, message: String) {
        if (expected != actual) throw AssertionError("$message: expected <$expected> but was <$actual>")
    }
    fun assertEquals(expected: Long, actual: Long) { if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>") }
    fun assertEquals(expected: Int, actual: Int) { if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>") }
    fun assertEquals(expected: Float, actual: Float, delta: Float) {
        if (!(Math.abs(expected - actual) <= delta)) throw AssertionError("expected <$expected> but was <$actual> (delta $delta)")
    }
    fun assertEquals(expected: Double, actual: Double, delta: Double) {
        if (!(Math.abs(expected - actual) <= delta)) throw AssertionError("expected <$expected> but was <$actual> (delta $delta)")
    }
    fun assertArrayEquals(expected: FloatArray, actual: FloatArray, delta: Float) {
        if (expected.size != actual.size) throw AssertionError("array sizes differ: ${'$'}{expected.size} vs ${'$'}{actual.size}")
        for (i in expected.indices) {
            if (!(Math.abs(expected[i] - actual[i]) <= delta)) throw AssertionError("element $i: expected <${'$'}{expected[i]}> but was <${'$'}{actual[i]}>")
        }
    }
    fun assertArrayEquals(expected: IntArray, actual: IntArray) {
        if (expected.size != actual.size) throw AssertionError("array sizes differ")
        for (i in expected.indices) if (expected[i] != actual[i]) throw AssertionError("element $i: expected <${'$'}{expected[i]}> but was <${'$'}{actual[i]}>")
    }
    fun assertNull(value: Any?) { if (value != null) throw AssertionError("expected null but was <$value>") }
    fun assertNotNull(value: Any?) { if (value == null) throw AssertionError("expected non-null") }
    fun assertNotNull(value: Any?, message: String) { if (value == null) throw AssertionError(message) }
    fun <T : Throwable> assertThrows(expectedType: Class<T>, executable: () -> Unit): T {
        try {
            executable()
        } catch (t: Throwable) {
            if (expectedType.isInstance(t)) return expectedType.cast(t)
            throw AssertionError("unexpected exception type ${'$'}{t.javaClass.name}: ${'$'}{t.message}")
        }
        throw AssertionError("expected ${'$'}{expectedType.name} to be thrown")
    }
}
