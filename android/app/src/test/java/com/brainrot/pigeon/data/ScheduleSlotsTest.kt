package com.brainrot.pigeon.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleSlotsTest {

    @Test
    fun nextSlotIsOneDayLaterAtSeven() {
        val last = ScheduleSlots.at(LocalDate.of(2026, 11, 23), 19, 0)
        val now = ScheduleSlots.at(LocalDate.of(2026, 11, 24), 10, 0)

        val next = ScheduleSlots.nextAfter(last, now)

        assertEquals(ScheduleSlots.at(LocalDate.of(2026, 11, 24), 19, 0), next)
        assertEquals(19, ScheduleSlots.timeOf(next).hour)
        assertEquals(0, ScheduleSlots.timeOf(next).minute)
    }

    @Test
    fun nextSlotSkipsPastSlots() {
        val last = ScheduleSlots.at(LocalDate.of(2026, 1, 1), 19, 0)
        val now = ScheduleSlots.at(LocalDate.of(2026, 11, 24), 10, 0)

        val next = ScheduleSlots.nextAfter(last, now)

        assertTrue(next > now)
        assertEquals(19, ScheduleSlots.timeOf(next).hour)
        assertEquals(0, ScheduleSlots.timeOf(next).minute)
        assertEquals(ScheduleSlots.at(LocalDate.of(2026, 11, 24), 19, 0), next)
    }

    @Test
    fun manualSlotUsesAlgiersTime() {
        val at = ScheduleSlots.at(LocalDate.of(2026, 11, 24), 19, 0)
        assertEquals(18, java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneOffset.UTC).hour)
    }

    @Test
    fun instagramReelsAndTvAreSchedulable() {
        assertTrue(SchedulePolicy.canScheduleUrl("https://www.instagram.com/reel/ABC123/"))
        assertTrue(SchedulePolicy.canScheduleUrl("https://instagram.com/reels/ABC123/"))
        assertTrue(SchedulePolicy.canScheduleUrl("https://www.instagram.com/tv/ABC123/"))
    }

    @Test
    fun instagramPostsAreRejectedLikeTheShareUi() {
        assertFalse(SchedulePolicy.canScheduleUrl("https://www.instagram.com/p/ABC123/"))
    }

    @Test
    fun instagramProfilesAndAudioAreNotSchedulable() {
        assertFalse(SchedulePolicy.canScheduleUrl("https://www.instagram.com/brainrot.pigeon/"))
        assertFalse(SchedulePolicy.canScheduleUrl("https://www.instagram.com/reels/audio/123456/"))
    }

    @Test
    fun tiktokVideosAreSchedulableButProfilesAreNot() {
        assertTrue(SchedulePolicy.canScheduleUrl("https://www.tiktok.com/@user/video/1234567890"))
        assertTrue(SchedulePolicy.canScheduleUrl("https://m.tiktok.com/v/1234567890.html"))
        assertTrue(SchedulePolicy.canScheduleUrl("https://vm.tiktok.com/ABC123/"))
        assertFalse(SchedulePolicy.canScheduleUrl("https://www.tiktok.com/@user"))
    }

    @Test
    fun plannerSpacesScheduledItemsByOneDay() {
        val now = ScheduleSlots.at(LocalDate.of(2026, 11, 24), 10, 0)
        val first = ScheduleSlots.at(LocalDate.of(2026, 11, 24), 19, 0)
        val items = listOf(link("ABC123"), localFile(), link("DEF456"))

        val planned = SchedulePlanner.assign(items, first, now)

        assertEquals(first, planned[0].schedule?.at)
        assertNull(planned[1].schedule)
        assertEquals(
            ScheduleSlots.at(LocalDate.of(2026, 11, 25), 19, 0),
            planned[2].schedule?.at,
        )
    }

    @Test
    fun manualDateDefaultsToTomorrowWhenTodayHasPassed() {
        val now = ScheduleSlots.at(LocalDate.of(2026, 11, 24), 20, 0)

        assertEquals(
            LocalDate.of(2026, 11, 25),
            SchedulePlanner.defaultManualDate(19, 0, now),
        )
        assertEquals(
            LocalDate.of(2026, 11, 24),
            SchedulePlanner.defaultManualDate(21, 0, now),
        )
    }

    @Test
    fun localFilesAndOtherLinksAreNotSchedulable() {
        assertFalse(SchedulePolicy.canScheduleUrl(null))
        assertFalse(SchedulePolicy.canScheduleUrl("https://example.com/video/123"))
        assertFalse(SchedulePolicy.canSchedule(localFile()))
    }

    @Test
    fun scheduleNeedsServerMinimumLead() {
        val now = 1_000_000L
        assertFalse(ScheduleSlots.isValidFuture(now + ScheduleSlots.MIN_LEAD_MS, now))
        assertTrue(ScheduleSlots.isValidFuture(now + ScheduleSlots.MIN_LEAD_MS + 1, now))
    }

    @Test
    fun newerRescheduleClearsOldFailureAndPublishProof() {
        val old = PublishSchedule(
            at = 10L,
            state = ScheduleSlots.STATE_FAILED,
            error = "old",
            stageAt = 100L,
            publishedAt = 50L,
            cleanupError = "clean",
            cleanupActive = true,
            cleanupR2Deleted = true,
            cleanupRecordsPresent = false,
        )
        val fresh = PublishSchedule(
            at = 20L,
            state = ScheduleSlots.STATE_SCHEDULED,
            stageAt = 200L,
        )

        val merged = mergeSchedules(fresh, old)!!

        assertEquals(ScheduleSlots.STATE_SCHEDULED, merged.state)
        assertEquals(20L, merged.at)
        assertNull(merged.error)
        assertNull(merged.cleanupError)
        assertFalse(merged.cleanupActive)
        assertFalse(merged.cleanupR2Deleted)
        assertTrue(merged.cleanupRecordsPresent)
        assertEquals(0L, merged.publishedAt)
        assertEquals(200L, merged.stageAt)
    }

    @Test
    fun olderSnapshotDoesNotUndoPublishing() {
        val live = PublishSchedule(
            at = 10L,
            state = ScheduleSlots.STATE_PUBLISHING,
            stageAt = 200L,
        )
        val stale = PublishSchedule(
            at = 10L,
            state = ScheduleSlots.STATE_PREPARED,
            stageAt = 100L,
        )

        val merged = mergeSchedules(stale, live)!!

        assertEquals(ScheduleSlots.STATE_PUBLISHING, merged.state)
    }

    @Test
    fun publishedReelCannotBeReorderedOrPublishedAgain() {
        val at = System.currentTimeMillis() + 24 * 3600 * 1000L
        val published = PublishSchedule(
            at = at,
            state = ScheduleSlots.STATE_PUBLISHED,
            publishedAt = 1L,
        )
        val unverified = PublishSchedule(
            at = at,
            state = ScheduleSlots.STATE_UNVERIFIED,
            publishedAt = 1L,
        )

        assertFalse(published.canEditSchedule)
        assertFalse(published.canPublishNow)
        assertFalse(unverified.canEditSchedule)
        assertFalse(unverified.canPublishNow)
        assertFalse(
            SavedItem(
                id = "x",
                platform = "instagram",
                url = "https://www.instagram.com/reel/ABC123/",
                schedule = published,
            ).canReorder(),
        )
    }

    private fun link(code: String) = SavedItem(
        id = "id-$code",
        platform = "instagram",
        kind = "reel",
        url = "https://www.instagram.com/reel/$code/",
    )

    private fun localFile() = SavedItem(
        id = "file",
        platform = "video",
        kind = "file",
        filePath = "/tmp/a.mp4",
    )
}
