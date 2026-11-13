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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import net.sentinelsafeguard.browserapp.R
import net.sentinelsafeguard.browserapp.ui.theme.SentinelGreen

// ---------------------------------------------------------------------------
// The Ogre mark — the browser's OWN logo (owner pick, 2026-11-13:
// Concept A, the geometric line ogre head). It carries the two
// branding surfaces, home hero and About. The artwork itself is
// the delivered static asset (drawable-nodpi/ogre_logo.png,
// byte-pinned in IconAndMotionTest); the Sentinel Safeguard logo
// is not in this app at all — Sentinel Safeguard LLC remains only
// as the copyright text line in About.
//
// THE MARK DOES NOT TRANSFORM; IT BREATHES (owner's rule,
// verbatim: "No transformations only living breathing and
// snorting."). The artwork NEVER changes shape — no scale pulse,
// no morph, no warp, no movement, in the app or anywhere; the
// emblem renders pixel-true and still, and even the halo keeps
// its shape: only its intensity breathes. The approved animated
// brand master (brand/ogre-logo-alive-loop.mp4 — the constructed
// loop: breathing glow + a soft nostril-vapor snort, first frame
// pixel-identical to last) is the external/web motion reference
// for this treatment; the video is NEVER embedded in the app.
//
// LIVING BEHAVIOR — FINAL (owner spec, 2026-11-13, release gate
// for 1.2.0): on the HOME hero the mark PLAYS ONCE — one slow
// breath, the emerald glow swelling from its rest state and
// settling back to exactly that rest state — and then the STILL
// mark stays permanently in place. The sequence's final state IS
// the still rendering: the animated value ends exactly at
// OGRE_GLOW_REST and every frame after it is the identical static
// composition, so there is no switch, no crossfade, no jump.
// The About mark never plays — the living moment belongs to Home.
// Reduced motion (family motion law): no play at all, on any
// surface — the still mark from the start.
// ---------------------------------------------------------------------------

/** Halo footprint relative to the mark: the glow needs room to
 *  breathe around the artwork's edges. */
private const val OGRE_HALO_FACTOR = 1.24f

/** The halo's rest-state core alpha — where the breath starts,
 *  where it returns, and where the still mark lives forever.
 *  Restrained on purpose; this is a presence, not a beacon. */
private const val OGRE_GLOW_REST = 0.21f

/** The breath's peak core alpha — one swell, then it settles. */
private const val OGRE_GLOW_MAX = 0.30f

/** One breath, played once: a 1.5 s inhale and a 1.9 s exhale —
 *  slow enough to read as alive, never as motion competing with
 *  content. */
private const val OGRE_BREATH_IN_MS = 1500
private const val OGRE_BREATH_OUT_MS = 1900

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
            painter = painterResource(R.drawable.ogre_logo),
            contentDescription = null,
            modifier = Modifier.size(size).clip(RoundedCornerShape(corner)),
            contentScale = ContentScale.Crop,
        )
    }
}
