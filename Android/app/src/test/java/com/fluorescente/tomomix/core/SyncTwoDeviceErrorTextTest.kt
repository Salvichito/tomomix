package com.fluorescente.tomomix.core

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * A Sync error's words come from the app's strings. Reading one once called itself forever
 * (a stack overflow): Android crashed when the iPhone deleted Sync, and on opening Sync's
 * settings. Here the real default path runs; with no app around, the app's strings can't be
 * reached, so it must end in that (not in a stack overflow).
 */
class SyncTwoDeviceErrorTextTest {
    @Test fun readingAnErrorMessageDoesNotCallItself() {
        val saved = SyncException.text
        SyncException.text = SyncException.appText
        try {
            for (kind in SyncException.Kind.entries) {
                val e = SyncException(kind, detail = "x")
                val failure = runCatching { e.message }.exceptionOrNull()
                assertFalse("$kind: reading its message called itself", failure is StackOverflowError)
            }
        } finally {
            SyncException.text = saved
        }
    }
}
