package app.keyflow.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

/** Monochrome keyboard colours with one violet-blue accent, following the system light/dark mode. */
data class Palette(
    val background: Int,
    val key: Int,
    val keyPressed: Int,
    val special: Int,
    val text: Int,
    val textMuted: Int,
    val accent: Int,
    val accentSoft: Int,
    val accentText: Int,
    val deleted: Int,
    val divider: Int,
    val popup: Int,
    val dark: Boolean,
) {
    companion object {
        fun of(ctx: Context): Palette {
            val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            return if (dark) Palette(
                background = Color.parseColor("#1B1B1F"), key = Color.parseColor("#3A3A40"),
                keyPressed = Color.parseColor("#55555C"), special = Color.parseColor("#2A2A2F"),
                text = Color.parseColor("#F5F5F7"), textMuted = Color.parseColor("#A1A1A6"),
                accent = Color.parseColor("#8B7BFF"), accentSoft = Color.parseColor("#2E2A55"),
                accentText = Color.parseColor("#C4BBFF"), deleted = Color.parseColor("#FF8A80"),
                divider = Color.parseColor("#2E2E34"), popup = Color.parseColor("#4A4A52"), dark = true,
            ) else Palette(
                background = Color.parseColor("#E9EAEE"), key = Color.WHITE,
                keyPressed = Color.parseColor("#D4D5DA"), special = Color.parseColor("#C9CBD2"),
                text = Color.parseColor("#1D1D1F"), textMuted = Color.parseColor("#6E6E73"),
                accent = Color.parseColor("#6D5CF6"), accentSoft = Color.parseColor("#E6E2FE"),
                accentText = Color.parseColor("#4B3BD6"), deleted = Color.parseColor("#B42318"),
                divider = Color.parseColor("#D6D7DC"), popup = Color.WHITE, dark = false,
            )
        }
    }
}
