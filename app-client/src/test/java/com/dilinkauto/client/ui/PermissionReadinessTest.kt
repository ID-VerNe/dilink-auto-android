package com.dilinkauto.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionReadinessTest {

    @Test
    fun evaluateReportsReadyWhenAllActivePermissionsGranted() {
        val summary = ReadinessSummary.evaluate(
            hasBatteryExemption = true,
            hasNotificationPermission = true,
        )
        assertTrue(summary.isReady)
        assertFalse(summary.hasMissingPermissions)
        assertEquals(0, summary.missingCount)
        assertEquals(emptyList<RequiredPermission>(), summary.missingPermissions)
    }

    @Test
    fun evaluateReportsOnlyBatteryWhenBatteryMissing() {
        val summary = ReadinessSummary.evaluate(
            hasBatteryExemption = false,
            hasNotificationPermission = true,
        )
        assertFalse(summary.isReady)
        assertTrue(summary.hasMissingPermissions)
        assertEquals(1, summary.missingCount)
        assertEquals(listOf(RequiredPermission.BATTERY), summary.missingPermissions)
    }

    @Test
    fun evaluateReportsOnlyNotificationsWhenNotificationsMissing() {
        val summary = ReadinessSummary.evaluate(
            hasBatteryExemption = true,
            hasNotificationPermission = false,
        )
        assertFalse(summary.isReady)
        assertTrue(summary.hasMissingPermissions)
        assertEquals(1, summary.missingCount)
        assertEquals(listOf(RequiredPermission.NOTIFICATIONS), summary.missingPermissions)
    }

    @Test
    fun evaluateReportsBothBatteryAndNotificationsWhenBothMissing() {
        val summary = ReadinessSummary.evaluate(
            hasBatteryExemption = false,
            hasNotificationPermission = false,
        )
        assertFalse(summary.isReady)
        assertTrue(summary.hasMissingPermissions)
        assertEquals(2, summary.missingCount)
        assertEquals(
            listOf(RequiredPermission.BATTERY, RequiredPermission.NOTIFICATIONS),
            summary.missingPermissions,
        )
    }
}
