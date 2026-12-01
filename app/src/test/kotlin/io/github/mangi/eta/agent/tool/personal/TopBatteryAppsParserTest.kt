package io.github.mangi.eta.agent.tool.personal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopBatteryAppsParserTest {
    @Test
    fun parsesColorOsBreakdownAndResolvesTopUids() {
        val mapped = mutableListOf<Int>()
        val report = checkNotNull(TopBatteryAppsParser.parse(
            """
            System: 25m 12s realtime (on battery, screen off/doze)
            Estimated power use (mAh):
              Capacity: 6100, Computed drain: 1586, actual drain: 1500-1700
              Global
                screen: 50 apps: 49
                wakelock: 27 apps: 26 duration: 15m 12s
              (on battery, screen on)
                screen: 34 apps: 33
              (on battery, screen off/doze)
                wakelock: 12 apps: 11 duration: 10m 2s
              (not on battery, screen off/doze)
                wakelock: 1 apps: 1 duration: 500ms
              UID 1000: 105 fg: 74 (5m 12s) bg: 14 (3m) fgs: 4 (4m) cached: 0.03
              UID u0a393: 1224 fg: 20 (1m 8s) bg: 840 (10m 2s) fgs: 121 (3m 9s) cached: 4
                (on battery, screen off/doze) wakelock=8 (2m) wakelock:bg=6 (1m)
                (not on battery, screen off/doze) wakelock=4 (1m) wakelock:bg=3 (1m)
              UID u0a575: 130 fg: 100 (5m) bg: 10 (2m) fgs: 0 (0s) cached: 0

            Other stats:
              UID u0a001: 9000
            """.trimIndent(), 2,
        ) { uid ->
            mapped += uid
            listOf(TopBatteryAppsParser.App(if (uid == 10393) "example.first" else "example.second", "Example $uid"))
        })
        assertEquals(listOf(10393, 10575), mapped)
        assertEquals(6100.0, report.summary.getDouble("capacity_mah"), 0.0)
        assertEquals(1586.0, report.summary.getDouble("computed_drain_mah"), 0.0)
        assertEquals(1700.0, report.summary.getDouble("actual_drain_max_mah"), 0.0)
        assertEquals(50.0, report.summary.getDouble("screen_mah"), 0.0)
        assertEquals(27.0, report.summary.getDouble("wakelock_mah"), 0.0)
        assertEquals(12.0, report.summary.getDouble("screen_off_wakelock_mah"), 0.0)
        assertEquals("10m 2s", report.summary.getString("screen_off_wakelock_duration"))
        assertTrue(report.summary.getString("screen_off_on_battery").contains("25m 12s"))
        val first = report.items.first()
        assertEquals("example.first", first.getString("package_name"))
        assertEquals(1224.0, first.getDouble("total_mah"), 0.0)
        assertEquals(840.0, first.getDouble("bg_mah"), 0.0)
        assertEquals("10m 2s", first.getString("bg_duration"))
        assertEquals(6.0, first.getDouble("screen_off_wakelock_mah"), 0.0)
        assertTrue(first.getBoolean("potential_background_drain"))
        assertFalse(report.items[1].getBoolean("potential_background_drain"))
    }

    @Test
    fun blankLineClearsUidBeforeTrailingSummaryAndNextSection() {
        val report = checkNotNull(TopBatteryAppsParser.parse(
            """
            Estimated power use (mAh):
              (not on battery, screen off/doze)
              UID u0a393: 20 fg: 3
                (on battery, screen off/doze) wakelock:bg=2 (1m)

            System: 12m realtime (on battery, screen off/doze)
            Estimated power use (mAh):
              screen: 25
              (on battery, screen off/doze)
                wakelock: 8 (3m)
            """.trimIndent(), 15,
        ) { emptyList() })
        assertEquals("System: 12m realtime (on battery, screen off/doze)",
            report.summary.getString("screen_off_on_battery"))
        assertEquals(25.0, report.summary.getDouble("screen_mah"), 0.0)
        assertEquals(8.0, report.summary.getDouble("screen_off_wakelock_mah"), 0.0)
        assertEquals(2.0, report.items.single().getDouble("screen_off_wakelock_mah"), 0.0)
    }

    @Test
    fun handlesUnmappedAndMultiUserUids() {
        assertEquals(1000, TopBatteryAppsParser.androidUid("1000"))
        assertEquals(110575, TopBatteryAppsParser.androidUid("u1a575"))
        assertEquals(99123, TopBatteryAppsParser.androidUid("u0i123"))
        assertNull(TopBatteryAppsParser.androidUid("unknown"))
        assertNull(TopBatteryAppsParser.parse("Unsupported service", 1) { emptyList() })
        val report = checkNotNull(TopBatteryAppsParser.parse(
            "Estimated power use (mAh):\n UID 1000: 10 bg: 9 screen-off-wakelock: 8", 15,
        ) { emptyList() })
        assertEquals(0, report.items.single().getJSONArray("apps").length())
        assertTrue(report.items.single().getBoolean("potential_background_drain"))
    }
}
