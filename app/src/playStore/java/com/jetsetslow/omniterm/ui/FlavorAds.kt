package com.jetsetslow.omniterm.ui

import android.app.Activity
import android.util.Log
import android.widget.FrameLayout
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.ump.UserMessagingPlatform
import com.jetsetslow.omniterm.billing.AdsConsentManager

private const val ADS_TAG = "OmniTermAds"

/**
 * Play Store flavor: About → "Ad privacy choices". A build that shows ads must let the user revisit
 * the consent they gave on first launch; UMP's privacy options form is that entry point. The
 * source-available flavor has no ads, so its version of this renders nothing.
 */
@Composable
fun FlavorAdPrivacyButton(modifier: Modifier = Modifier) {
    val activity = androidx.activity.compose.LocalActivity.current ?: return
    OutlinedButton(
        onClick = {
            // The form needs fresh consent info. The banner requests it, but a user who bought ad
            // removal never mounts the banner, so ask here first rather than relying on it.
            val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
            consentInfo.requestConsentInfoUpdate(
                activity,
                com.google.android.ump.ConsentRequestParameters.Builder().build(),
                {
                    UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                        if (formError != null) {
                            Log.w(ADS_TAG, "Privacy options form failed: ${formError.errorCode} ${formError.message}")
                        }
                    }
                },
                { requestError ->
                    Log.w(ADS_TAG, "Consent info update failed: ${requestError.errorCode} ${requestError.message}")
                },
            )
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.AdsClick, contentDescription = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text("Ad privacy choices")
    }
}

/**
 * Play Store flavor: resolve the device advertising ID for support diagnostics. This is a blocking
 * Play Services IPC call, so it runs off the main thread. If the user has limited ad tracking the
 * SDK reports it, and any failure (no Play Services, error) degrades to a readable placeholder
 * rather than throwing.
 */
suspend fun flavorAdvertisingId(context: android.content.Context): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val info = com.google.android.gms.ads.identifier.AdvertisingIdClient.getAdvertisingIdInfo(context)
            if (info.isLimitAdTrackingEnabled) "limited by user" else (info.id ?: "unavailable")
        } catch (e: Exception) {
            "unavailable (${e.javaClass.simpleName})"
        }
    }

// AdMob banner unit, injected at build time (ADMOB_BANNER_UNIT_ID env var / gradle property).
// Local builds fall back to Google's official sample/TEST unit; playStore release builds fail at
// configuration if the sample IDs are still in place (see app/build.gradle.kts).
private val BANNER_AD_UNIT_ID = com.jetsetslow.omniterm.BuildConfig.ADMOB_BANNER_UNIT_ID

/**
 * Play Store flavor: a single anchored adaptive banner. It's deliberately the smallest standard
 * placement (one bottom banner, no interstitials/rewarded/overlays) so it stays non-intrusive. The
 * caller in `main` only mounts this when the user has NOT bought ad removal or the full unlock, so
 * a paying user never sees it.
 *
 * Ads are gated behind UMP consent (Google's EU User Consent Policy): the SDK is initialized and the
 * banner is requested only after consent has been resolved and permits ad requests. Until then this
 * renders nothing (no blank reserved space, no un-consented ad call).
 */
@Composable
fun FlavorAdBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val activity = context as? Activity ?: return

    // Resolve consent once, then flip canShow so the banner composes. UMP caches across launches.
    var canShow by remember { mutableStateOf(AdsConsentManager.canRequestAds) }
    LaunchedEffect(Unit) {
        if (AdsConsentManager.canRequestAds) {
            canShow = true
        } else {
            AdsConsentManager.ensureConsentAndInit(activity) {
                canShow = AdsConsentManager.canRequestAds
            }
        }
    }

    if (!canShow) {
        // In debug builds, make "consent not resolved yet → no ad request" visible so a blank bottom
        // bar isn't mistaken for the banner failing to load. Stripped from release (renders nothing).
        if (com.jetsetslow.omniterm.BuildConfig.DEBUG) {
            androidx.compose.material3.Text(
                "[ads: awaiting consent — no request yet]",
                modifier = modifier.height(50.dp), // The banner's own least height, so a debug build is laid out like a release.
                fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    // Size the adaptive banner for the width it is given, not the screen's: beside the landscape
    // navigation rail the slot is narrower than the display, and AdMob shows nothing at all when the
    // banner is wider than its slot.
    BoxWithConstraints(modifier) {
        val widthDp = maxWidth.value.toInt().coerceIn(320, 4096)
        val adSize = remember(widthDp) {
            AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp)
        }
        // Reserve the banner's height up front. AndroidView starts at height 0 and the AdView only sizes
        // itself once the ad loads asynchronously; without a reserved height the bottom bar under-measures
        // and screen content can briefly render under the banner. heightIn(min=) fixes the slot height.
        val adHeightDp = remember(adSize) { adSize.height.coerceAtLeast(50).dp }

        key(widthDp) {
            AndroidView(
                modifier = Modifier.fillMaxWidth().heightIn(min = adHeightDp),
                factory = { ctx ->
                    // Wrap in a FrameLayout so Compose has a stable host even before the ad loads.
                    FrameLayout(ctx).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.WRAP_CONTENT,
                        )
                        // Debug-only overlay surfacing load failures on-screen; never created in release.
                        var debugStatus: android.widget.TextView? = null
                        val adView = AdView(ctx).apply {
                            setAdSize(adSize)
                            adUnitId = BANNER_AD_UNIT_ID
                            // Log load results so "no ad shown" is diagnosable in logcat (filter: OmniTermAds)
                            // — a failed load (e.g. no fill, wrong unit) is otherwise indistinguishable from a
                            // banner that simply hasn't been mounted.
                            adListener = object : AdListener() {
                                override fun onAdFailedToLoad(error: LoadAdError) {
                                    Log.w(ADS_TAG, "Banner failed to load: code=${error.code} message=${error.message} domain=${error.domain}")
                                    // Debug builds: show the failure (code 3 = no fill is the usual culprit on a
                                    // fresh unit) on-screen so it isn't mistaken for a missing banner. Release: silent.
                                    if (com.jetsetslow.omniterm.BuildConfig.DEBUG) {
                                        debugStatus?.text = ctx.getString(
                                            com.jetsetslow.omniterm.R.string.ad_debug_load_failed,
                                            error.code,
                                            error.message,
                                        )
                                        debugStatus?.visibility = android.view.View.VISIBLE
                                    }
                                }

                                override fun onAdLoaded() {
                                    Log.i(ADS_TAG, "Banner loaded ($BANNER_AD_UNIT_ID)")
                                    debugStatus?.visibility = android.view.View.GONE
                                }
                            }
                            loadAd(AdRequest.Builder().build())
                        }
                        addView(adView)
                        if (com.jetsetslow.omniterm.BuildConfig.DEBUG) {
                            debugStatus = android.widget.TextView(ctx).apply {
                                textSize = 10f
                                gravity = android.view.Gravity.CENTER
                                visibility = android.view.View.GONE
                                layoutParams = FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                    FrameLayout.LayoutParams.WRAP_CONTENT,
                                )
                            }
                            addView(debugStatus)
                        }
                    }
                },
            )
        }
    }
}
