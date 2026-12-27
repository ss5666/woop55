package com.noop.analytics.lab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StayPointsTest {
    // 0.001 degrees of latitude is about 111 m.
    private val officeLat = 28.6600
    private val officeLon = 77.2700

    /** Fixes every 3 minutes at one spot, with a little jitter and a step counter that climbs. */
    private fun at(
        lat: Double, lon: Double, fromS: Long, minutes: Int, stepsFrom: Long?, stepsPerFix: Long = 0,
    ): List<StayPoints.Fix> = (0..minutes / 3).map { k ->
        StayPoints.Fix(
            ts = fromS + k * 180L,
            lat = lat + (k % 3 - 1) * 0.0003,
            lon = lon + (k % 2) * 0.0003,
            accuracyM = 60.0,
            steps = stepsFrom?.plus(k * stepsPerFix),
        )
    }

    /** Driving north: about 2 km between fixes. */
    private fun drive(fromLat: Double, lon: Double, fromS: Long, fixes: Int, steps: Long?): List<StayPoints.Fix> =
        (0 until fixes).map { k -> StayPoints.Fix(fromS + k * 180L, fromLat + k * 0.018, lon, 60.0, steps) }

    @Test
    fun distanceIsAboutRight() {
        assertEquals(111.2, StayPoints.distanceM(28.0, 77.0, 28.001, 77.0), 0.5)
        assertEquals(0.0, StayPoints.distanceM(28.0, 77.0, 28.0, 77.0), 1e-9)
    }

    @Test
    fun drivingIsNeverAPlace() {
        assertTrue(StayPoints.stays(drive(28.50, 77.20, 0L, 20, steps = 1000L)).isEmpty())
    }

    @Test
    fun anOfficeVisitWithWalkingCounts() {
        val trail = drive(28.588, 77.27, 0L, 4, steps = 1000L) +
            at(officeLat, officeLon, 900L, minutes = 21, stepsFrom = 1000L, stepsPerFix = 30)
        val stays = StayPoints.stays(trail)
        assertEquals(1, stays.size)
        assertEquals(900L, stays[0].startTs)
        assertEquals(21 * 60L, stays[0].durationS)
        assertEquals(210L, stays[0].steps)
        assertEquals(officeLat, stays[0].lat, 0.001)
    }

    @Test
    fun aTrafficJamIsDropped() {
        // Twenty-one minutes inside a few hundred metres, not one step: a jam, or waiting in the car.
        val trail = drive(28.588, 77.27, 0L, 4, steps = 1000L) +
            at(officeLat, officeLon, 900L, minutes = 21, stepsFrom = 1000L, stepsPerFix = 0) +
            drive(28.70, 77.27, 2400L, 4, steps = 1000L)
        assertTrue(StayPoints.stays(trail).isEmpty())
    }

    @Test
    fun aFewStrayStepsInAJamAreNotEnough() {
        val trail = at(officeLat, officeLon, 0L, minutes = 21, stepsFrom = 1000L, stepsPerFix = 4)   // 28 steps
        assertTrue(StayPoints.stays(trail).isEmpty())
    }

    @Test
    fun aLongStopCountsEvenWithoutSteps() {
        val trail = at(officeLat, officeLon, 0L, minutes = 48, stepsFrom = 1000L, stepsPerFix = 0)
        assertEquals(1, StayPoints.stays(trail).size)
    }

    @Test
    fun withoutAStepCounterTheBarIsTwentyFiveMinutes() {
        assertTrue(StayPoints.stays(at(officeLat, officeLon, 0L, minutes = 21, stepsFrom = null)).isEmpty())
        assertEquals(1, StayPoints.stays(at(officeLat, officeLon, 0L, minutes = 27, stepsFrom = null)).size)
    }

    @Test
    fun countsRule() {
        assertFalse(StayPoints.counts(500L, 500L))
        assertTrue(StayPoints.counts(700L, 40L))
        assertFalse(StayPoints.counts(700L, 39L))
        assertTrue(StayPoints.counts(2_700L, 0L))
        assertFalse(StayPoints.counts(1_400L, null))
        assertTrue(StayPoints.counts(1_500L, null))
    }

    @Test
    fun aVagueFixFarAwayDoesNotBreakAStay() {
        val good = at(officeLat, officeLon, 0L, minutes = 30, stepsFrom = 0L, stepsPerFix = 20)
        val stray = StayPoints.Fix(ts = 800L, lat = officeLat + 0.05, lon = officeLon, accuracyM = 3_000.0, steps = 80L)
        val stays = StayPoints.stays(good + stray)
        assertEquals(1, stays.size)
        assertEquals(30 * 60L, stays[0].durationS)
    }

    @Test
    fun aRebootedStepCounterReadsAsUnknown() {
        // Counter falls from 5000 to near zero mid-stay: 21 minutes with unknown steps is not enough.
        val a = at(officeLat, officeLon, 0L, minutes = 9, stepsFrom = 5000L, stepsPerFix = 50)
        val b = at(officeLat, officeLon, 720L, minutes = 9, stepsFrom = 10L, stepsPerFix = 50)
        assertTrue(StayPoints.stays(a + b).isEmpty())
    }

    @Test
    fun sameSpotOnTwoDaysIsOnePlaceAndFarApartIsTwo() {
        val day = 86_400L
        val trail =
            at(officeLat, officeLon, 0L, minutes = 60, stepsFrom = 0L, stepsPerFix = 10) +
                at(28.5700, 77.2400, 7_200L, minutes = 30, stepsFrom = 500L, stepsPerFix = 20) +
                at(officeLat + 0.001, officeLon, day, minutes = 90, stepsFrom = 2000L, stepsPerFix = 10)
        val places = StayPoints.places(StayPoints.stays(trail))
        assertEquals(2, places.size)
        assertEquals(2, places[0].stays.size)                 // the office, longest first
        assertEquals((60 + 90) * 60L, places[0].totalS)
        assertEquals(1, places[1].stays.size)
        assertEquals(28.57, places[1].lat, 0.001)
    }
}
