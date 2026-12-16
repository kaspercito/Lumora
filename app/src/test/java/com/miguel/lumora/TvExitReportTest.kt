package com.lagradost.cloudstream3

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvExitReportTest {
    @Test fun recentForegroundExit() {
        assertTrue(TvExitReport.relevant(20_000, false, true))
        assertFalse(TvExitReport.relevant(20_000, true, true))
        assertFalse(TvExitReport.relevant(20_000, false, false))
    }

    @Test fun ignoresStaleAndFutureEvents() {
        assertFalse(TvExitReport.relevant(1_800_001, false, true))
        assertFalse(TvExitReport.relevant(-1, false, true))
    }
}
