package net.sentinelsafeguard.browserapp.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen
import org.jetbrains.skia.Image as SkiaImage

// ---------------------------------------------------------------------------
// The Ogre mark on desktop — the owner's approved treatment,
// mirrored from the Android composable constant for constant
// (ui/OgreLogo.kt in the phone app): concept A framed by an
// emerald glow whose intensity is the ONLY animated quantity.
// The artwork itself never scales, skews, morphs, or moves —
// owner's words: "No transformations only living breathing and
// snorting."
//
// Behavior (owner spec, 2026-11-13, FINAL): on the HOME hero the
// mark PLAYS ONCE — the glow swells from its rest alpha (0.21)
// to its peak (0.30) over a 1.5 s EaseInOutSine inhale, then
// settles back to exactly 0.21 over a 1.9 s exhale — and the
// STILL mark stays permanently. The final animated state IS the
// still rendering, so there is no switch or jump. Everywhere
// else (About) the still from the start. [reduced] comes from
// the app's own Settings switch on desktop: no play at all.
// ---------------------------------------------------------------------------

/** Halo footprint relative to the mark (Android: OGRE_HALO_FACTOR). */
private const val OGRE_HALO_FACTOR = 1.24f

/** The glow's rest-state core alpha (Android: OGRE_GLOW_REST). */
private const val OGRE_GLOW_REST = 0.21f

/** The breath's peak core alpha (Android: OGRE_GLOW_MAX). */
private const val OGRE_GLOW_MAX = 0.30f

/** One breath, played once (Android: OGRE_BREATH_IN/OUT_MS). */
private const val OGRE_BREATH_IN_MS = 1500
private const val OGRE_BREATH_OUT_MS = 1900

private val OgreArtwork: ImageBitmap by lazy {
    val bytes = Thread.currentThread().contextClassLoader
        .getResourceAsStream("ogre-logo-512.png")?.readBytes()
        ?: error("ogre-logo-512.png missing from desktop resources")
    SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
}

@Composable
fun OgreLogoMark(
    size: Dp,
    corner: Dp,
    reduced: Boolean,
    playOnce: Boolean = false,
    modifier: Modifier = Modifier,
) {
    // The glow state. It starts at rest; the play-once effect is
    // the only thing that ever moves it, and it leaves it exactly
    // back at rest — from then on this renders the still mark.
    val glow = remember { Animatable(OGRE_GLOW_REST) }
    LaunchedEffect(playOnce, reduced) {
        if (playOnce && !reduced) {
            glow.animateTo(
                OGRE_GLOW_MAX,
                tween(OGRE_BREATH_IN_MS, easing = EaseInOutSine),
            )
            glow.animateTo(
                OGRE_GLOW_REST,
                tween(OGRE_BREATH_OUT_MS, easing = EaseInOutSine),
            )
        }
    }
    val glowAlpha = glow.value
    Box(
        modifier = modifier.size(size * OGRE_HALO_FACTOR),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(size * OGRE_HALO_FACTOR)
                .background(
                    Brush.radialGradient(
                        listOf(
                            SentinelGreen.copy(alpha = glowAlpha),
                            SentinelGreen.copy(alpha = glowAlpha * 0.35f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )
        Image(
            bitmap = OgreArtwork,
            contentDescription = null,
            modifier = Modifier.size(size).clip(RoundedCornerShape(corner)),
            contentScale = ContentScale.Crop,
        )
    }
}
