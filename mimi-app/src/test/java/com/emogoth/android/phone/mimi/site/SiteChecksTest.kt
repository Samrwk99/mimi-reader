package com.emogoth.android.phone.mimi.site

import com.emogoth.android.phone.mimi.site.engine.BrowserCheckException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteChecksTest {
    @Test
    fun anOldErrorDoesNotBringACheckBack() {
        val error = RuntimeException(BrowserCheckException("x.test", "https://x.test/b/catalog.json"))
        assertNotNull(SiteChecks.find(error))
        assertEquals("https://x.test/b/catalog.json", SiteChecks.pageFor("b@x.test"))
        assertTrue(SiteChecks.isPaused("tech@x.test"))
        assertFalse(SiteChecks.isPaused("b@y.test"))
        assertFalse(SiteChecks.isWaiting("b"))

        SiteChecks.passed("x.test")
        // Still the same kind of error, but the check itself is over.
        assertNotNull(SiteChecks.find(error))
        assertFalse(SiteChecks.isWaiting("b@x.test"))
        assertNull(SiteChecks.find(RuntimeException("something else")))
    }
}
