package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.ui.UiText
import com.jetsetslow.omniterm.ui.cronSummary
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The CRON tab labels each entry with what its schedule means. It used to recognise only the four
 * presets the screen itself can create, so anything written by hand -- by far the common case on a
 * real server -- was labelled "Custom schedule": a name that describes nothing, shown next to a
 * Delete button.
 */
class CronSummaryTest {

    @Test
    fun `the four presets still read as themselves`() {
        assertEquals(UiText.Plural(R.plurals.cron_every_hours, 1), cronSummary("0 * * * *"))
        assertEquals(UiText.Res(R.string.cron_every_day_at, listOf(UiText.Raw("02:00"))), cronSummary("0 2 * * *"))
        assertEquals(
            UiText.Res(R.string.cron_at, listOf(UiText.Res(R.string.cron_every_sunday), UiText.Raw("02:00"))),
            cronSummary("0 2 * * 0"),
        )
        assertEquals(
            UiText.Res(R.string.cron_monthly_on_day_at, listOf(1, UiText.Raw("02:00"))),
            cronSummary("0 2 1 * *"),
        )
    }

    @Test
    fun `the shapes people actually write are described`() {
        assertEquals(UiText.Plural(R.plurals.cron_every_minutes, 5), cronSummary("*/5 * * * *"))
        assertEquals(UiText.Plural(R.plurals.cron_every_minutes, 1), cronSummary("* * * * *"))
        assertEquals(UiText.Res(R.string.cron_every_hour_at_past, listOf(UiText.Raw("30"))), cronSummary("30 * * * *"))
        assertEquals(
            UiText.Res(
                R.string.cron_every_hours_at_past,
                listOf(UiText.Plural(R.plurals.cron_every_hours, 6), UiText.Raw("00")),
            ),
            cronSummary("0 */6 * * *"),
        )
        assertEquals(
            UiText.Res(R.string.cron_at, listOf(UiText.Res(R.string.cron_every_weekday), UiText.Raw("07:30"))),
            cronSummary("30 7 * * 1-5"),
        )
        assertEquals(
            UiText.Res(R.string.cron_at, listOf(UiText.Res(R.string.cron_every_saturday), UiText.Raw("09:00"))),
            cronSummary("0 9 * * 6"),
        )
    }

    @Test
    fun `shorthands say what they do`() {
        assertEquals(UiText.Res(R.string.cron_at_every_boot), cronSummary("@reboot"))
        assertEquals(UiText.Res(R.string.cron_every_day_at, listOf(UiText.Raw("00:00"))), cronSummary("@daily"))
        assertEquals(UiText.Plural(R.plurals.cron_every_hours, 1), cronSummary("@hourly"))
    }

    @Test
    fun `something genuinely unusual is admitted as unusual`() {
        // Better than a confident wrong sentence about when someone's job will run.
        assertEquals(UiText.Res(R.string.cron_custom_schedule), cronSummary("0 0 1,15 */2 3"))
        assertEquals(UiText.Res(R.string.cron_custom_schedule), cronSummary("gibberish"))
        assertEquals(UiText.Res(R.string.cron_custom_schedule), cronSummary("0 2 * *"))
    }
}
