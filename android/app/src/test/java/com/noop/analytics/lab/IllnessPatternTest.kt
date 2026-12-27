package com.noop.analytics.lab

import com.noop.analytics.lab.IllnessPattern.Day
import com.noop.analytics.lab.IllnessPattern.Episode
import com.noop.analytics.lab.IllnessPattern.Signal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IllnessPatternTest {
    /** A steady person: tiny night-to-night wobble, well inside every signal's floor. */
    private fun healthy(d: Long) = Day(
        day = d,
        restingHr = 58.0 + (d % 2),
        hrv = 60.0 - (d % 3),
        breathing = 16.0 + 0.1 * (d % 2),
        skinTemp = 0.05 * (d % 2),
        sleepMin = 450.0,
        strain = 40.0 + (d % 3),
    )

    /** Resting HR +6 (3 spreads), HRV -15 (3), breathing +1.6 (2), skin temp +0.5 (2.5). */
    private fun unwell(d: Long) = healthy(d).let {
        it.copy(restingHr = it.restingHr!! + 6, hrv = it.hrv!! - 15, breathing = it.breathing!! + 1.6, skinTemp = it.skinTemp!! + 0.5)
    }

    /** Days [from, to], unwell from `onset - lead` through `onset + 4`. */
    private fun series(from: Long, to: Long, onset: Long, lead: Int, skip: Set<Long> = emptySet()): List<Day> =
        (from..to).filter { it !in skip }.map { d -> if (d in (onset - lead)..(onset + 4)) unwell(d) else healthy(d) }

    @Test
    fun recoversTheLeadTimeThatWasInjected() {
        for (lead in listOf(0, 1, 2, 3)) {
            val e = Episode(start = 100, end = 104)
            val a = IllnessPattern.analyse(series(40, 140, onset = 100, lead = lead), e, listOf(e))
            assertEquals("lead $lead", lead, a.leadDays)
            assertNotNull(a.firstMover)
        }
    }

    @Test
    fun usualIsThePersonsOwnAndUsesTheFloors() {
        val e = Episode(100, 104)
        val a = IllnessPattern.analyse(series(40, 140, 100, 2), e, listOf(e))
        assertEquals(58.5, a.usual.getValue(Signal.RESTING_HR).mean, 1e-9)
        assertEquals(2.0, a.usual.getValue(Signal.RESTING_HR).sd, 1e-9)       // wobble 0.5 < floor 2
        assertEquals(5.0, a.usual.getValue(Signal.HRV).sd, 1e-9)
        val onset = a.days.first { it.lag == 0 }
        // Day 100 is even: resting HR 58 + 6 against a usual of 58.5.
        assertEquals(5.5, onset.readings.getValue(Signal.RESTING_HR).delta, 1e-9)
        assertEquals(2.75, onset.readings.getValue(Signal.RESTING_HR).z, 1e-9)
        // HRV falling is the illness-ward direction, so its z is positive.
        assertTrue(onset.readings.getValue(Signal.HRV).z > 2.5)
        assertTrue(onset.readings.getValue(Signal.HRV).delta < 0)
    }

    @Test
    fun aHealthyRunUpHasNoEarlySign() {
        val e = Episode(100, 104)
        // Nothing moved before or on the day; the illness shows from the day after.
        val days = (40L..140L).map { d -> if (d in 101..104) unwell(d) else healthy(d) }
        val a = IllnessPattern.analyse(days, e, listOf(e))
        assertNull(a.leadDays)
        assertFalse(a.hasSignature)
    }

    @Test
    fun anIsolatedBlipDaysEarlierIsNotAFirstSign() {
        val e = Episode(100, 104)
        val days = (40L..140L).map { d -> if (d == 95L || d in 100..104) unwell(d) else healthy(d) }
        val a = IllnessPattern.analyse(days, e, listOf(e))
        assertEquals(0, a.leadDays)          // only the onset day itself, not five days before
    }

    @Test
    fun oneMissingNightDoesNotBreakTheRunUp() {
        val e = Episode(100, 104)
        val a = IllnessPattern.analyse(series(40, 140, 100, 3, skip = setOf(98L)), e, listOf(e))
        assertEquals(3, a.leadDays)
    }

    @Test
    fun anIllnessInTheFirstWeeksBorrowsItsUsualFromAfterRecovery() {
        val e = Episode(100, 104)
        // Only five nights exist before onset.
        val a = IllnessPattern.analyse(series(95, 140, 100, 2), e, listOf(e))
        assertEquals(58.5, a.usual.getValue(Signal.RESTING_HR).mean, 0.1)
        assertEquals(2, a.leadDays)
        // ...and without enough healthy nights anywhere there is no usual, and no claim.
        val thin = IllnessPattern.analyse(series(95, 110, 100, 2), e, listOf(e))
        assertTrue(thin.usual.isEmpty())
        assertNull(thin.leadDays)
    }

    @Test
    fun todayMatchesARunUpAndNotANormalMorning() {
        val e = Episode(100, 104)
        val past = series(40, 200, 100, 2)
        val analyses = listOf(IllnessPattern.analyse(past, e, listOf(e)))
        assertTrue(analyses[0].hasSignature)

        // A normal morning, eight weeks later.
        val quiet = IllnessPattern.matchToday(past, today = 160, episodes = listOf(e), analyses = analyses)!!
        assertTrue(quiet.matched.isEmpty())
        assertFalse(quiet.isEarlySign)
        assertEquals(1, quiet.comparable)

        // The same two signals moving for two mornings.
        val again = past.map { d ->
            if (d.day == 159L || d.day == 160L) d.copy(restingHr = d.restingHr!! + 6, hrv = d.hrv!! - 15) else d
        }
        val m = IllnessPattern.matchToday(again, 160, listOf(e), analyses)!!
        assertEquals(1, m.matched.size)
        assertTrue(m.isEarlySign)
        assertEquals(setOf(Signal.RESTING_HR, Signal.HRV), m.readings.keys)
        assertFalse(m.hardDayBefore)

        // One signal alone is not the pattern that illness had.
        val one = past.map { d -> if (d.day == 159L || d.day == 160L) d.copy(restingHr = d.restingHr!! + 6) else d }
        assertTrue(IllnessPattern.matchToday(one, 160, listOf(e), analyses)!!.matched.isEmpty())
    }

    @Test
    fun aHardDayBeforeIsFlagged() {
        val e = Episode(100, 104)
        val past = series(40, 200, 100, 2)
        val analyses = listOf(IllnessPattern.analyse(past, e, listOf(e)))
        val days = past.map { d ->
            when (d.day) {
                159L -> d.copy(strain = 80.0)
                160L -> d.copy(restingHr = d.restingHr!! + 8, hrv = d.hrv!! - 20)
                else -> d
            }
        }
        val m = IllnessPattern.matchToday(days, 160, listOf(e), analyses)!!
        assertTrue(m.hardDayBefore)
    }

    @Test
    fun sickDaysAreLeftOutOfUsualAndNothingIsJudgedWhileSick() {
        val e = Episode(100, 104)
        val days = series(40, 200, 100, 2)
        // Day 120 looks back over 85..112, which contains the whole illness.
        val u = IllnessPattern.usual(days, anchor = 120, episodes = listOf(e))
        assertEquals(58.5, u.getValue(Signal.RESTING_HR).mean, 0.2)
        assertEquals(2.0, u.getValue(Signal.RESTING_HR).sd, 1e-9)
        val analyses = listOf(IllnessPattern.analyse(days, e, listOf(e)))
        assertNull(IllnessPattern.matchToday(days, 102, listOf(e), analyses))          // sick
        assertNull(IllnessPattern.matchToday(days, 107, listOf(e), analyses))          // three-day tail
        assertNotNull(IllnessPattern.matchToday(days, 130, listOf(e), analyses))
        assertNull(IllnessPattern.matchToday(days, 130, listOf(Episode(125, null)), analyses))   // open illness
    }

    @Test
    fun backToNormalNeedsTwoNormalMornings() {
        val open = Episode(100, null)
        val days = (40L..110L).map { d -> if (d in 98..107) unwell(d) else healthy(d) }
        assertFalse(IllnessPattern.backToNormal(days, today = 107, episodes = listOf(open), open = open))
        assertFalse(IllnessPattern.backToNormal(days, today = 108, episodes = listOf(open), open = open))
        assertTrue(IllnessPattern.backToNormal(days, today = 109, episodes = listOf(open), open = open))
    }

    @Test
    fun aRelapseWithinThreeDaysIsTheSameIllness() {
        val first = Episode(100, 104)
        assertEquals(listOf(Episode(100, null)), IllnessPattern.merge(listOf(first), Episode(107, null)))
        assertEquals(listOf(first, Episode(108, null)), IllnessPattern.merge(listOf(first), Episode(108, null)))
        assertEquals(listOf(Episode(90, 92), first), IllnessPattern.merge(listOf(first), Episode(90, 92)))
        assertEquals(listOf(Episode(96, 104)), IllnessPattern.merge(listOf(first), Episode(96, 98)))
    }

    @Test
    fun summaryTakesTheMiddleOfSeveralIllnesses() {
        val eps = listOf(Episode(100, 104), Episode(200, 203), Episode(300, 306))
        val leads = listOf(1, 2, 3)
        val days = (40L..360L).map { d ->
            val i = eps.indexOfFirst { d in (it.start - leads[eps.indexOf(it)])..(it.end!!) }
            if (i >= 0) unwell(d) else healthy(d)
        }
        val analyses = eps.map { IllnessPattern.analyse(days, it, eps) }
        assertEquals(listOf(1, 2, 3), analyses.map { it.leadDays })
        val s = IllnessPattern.summary(analyses)
        assertEquals(2, s.leadDays)
        assertEquals(5, s.lastsDays)          // 5, 4 and 7 days
        assertEquals(3, s.analysed)
        val course = IllnessPattern.typicalCourse(analyses, Signal.RESTING_HR)
        assertTrue(course.first { it.first == -5 }.second < 1.0)
        assertTrue(course.first { it.first == 0 }.second > 2.0)
    }
}
