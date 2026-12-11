package com.mixva.app.domain.export

import org.junit.Assert.*
import org.junit.Test

class RetryClassifierTest {
    @Test fun `io and space are retryable`() {
        assertTrue(RetryClassifier.isRetryable("Input/output error"))
        assertTrue(RetryClassifier.isRetryable("No space left on device"))
        assertTrue(RetryClassifier.isRetryable("Permission denied on uri"))
    }

    @Test fun `codec and argument errors are not retryable`() {
        assertFalse(RetryClassifier.isRetryable("Unknown encoder 'x'"))
        assertFalse(RetryClassifier.isRetryable("Invalid argument"))
        assertFalse(RetryClassifier.isRetryable("No such file or directory"))
        assertFalse(RetryClassifier.isRetryable("Invalid data found when processing input"))
        assertFalse(RetryClassifier.isRetryable("corrupt input"))
        assertFalse(RetryClassifier.isRetryable("moov atom not found"))
    }

    @Test fun `unknown error defaults to retryable`() {
        assertTrue(RetryClassifier.isRetryable("something odd happened"))
    }
}
