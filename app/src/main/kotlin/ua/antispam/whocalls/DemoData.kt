package ua.antispam.whocalls

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout

/** Made-up data for the settings preview and the demo screen. */
internal object DemoData {
    const val SAMPLE_NUMBER = "+380 91 000 00 00"

    /** A dangerous-looking number with a few comments in the user's language. */
    fun sampleInfo(context: Context) = NumberInfo(
        url = "", percent = 92, level = Level.DANGEROUS, ratingCount = 14, lastRatingDate = "14.10.2026", owner = null,
        comments = listOf(
            PageComment(Level.DANGEROUS, Level.DANGEROUS.siteLabel, context.getString(R.string.preview_comment), "14.10.2026"),
            PageComment(Level.DANGEROUS, Level.DANGEROUS.siteLabel, context.getString(R.string.preview_comment2), "13.10.2026"),
            PageComment(Level.ANNOYING, Level.ANNOYING.siteLabel, context.getString(R.string.preview_comment3), "11.10.2026"),
            PageComment(Level.NEUTRAL, Level.NEUTRAL.siteLabel, context.getString(R.string.preview_comment4), "09.10.2026"),
        ),
    )
}

/** Stand-in call screen (gradient plus light shapes) to preview the card on, so its see-through effect is visible. */
internal fun Context.callScreenBackdrop(minHeightDp: Int): FrameLayout {
    val backdrop = FrameLayout(this).apply {
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF2B3A55.toInt(), 0xFF0B111C.toInt()))
            .apply { cornerRadius = dpF(14f) }
        setPadding(dp(10), dp(10), dp(10), dp(10))
        minimumHeight = dp(minHeightDp)
    }
    backdrop.addView(
        View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99FFFFFF.toInt()) } },
        FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER),
    )
    backdrop.addView(
        View(this).apply { background = roundedRect(0x99FFFFFF.toInt(), dpF(6f)) },
        FrameLayout.LayoutParams(MATCH_PARENT, dp(12), Gravity.BOTTOM).apply { bottomMargin = dp(28) },
    )
    return backdrop
}
