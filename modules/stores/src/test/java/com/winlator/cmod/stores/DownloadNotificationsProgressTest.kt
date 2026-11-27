package com.winlator.cmod.stores

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNotificationsProgressTest {
    @Test fun notificationProgressHandlesLargeDownloadsWithoutOverflow() {
        assertEquals(500, DownloadNotifications.progress(8_000_000_000, 16_000_000_000))
        assertEquals(1000, DownloadNotifications.progress(20, 10))
        assertEquals(0, DownloadNotifications.progress(10, 0))
    }
}
