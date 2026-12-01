package net.sentinelsafeguard.browserapp.data

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * In-app update check (1.3.8, owner UPDATE STANDARD 2026-12-01:
 * every app checks, recommends, and shows an update button)
 * against the site's versions feed — the feed the site itself
 * generates from the hosted shelf bytes on every release
 * (https://sentinelsafeguard.net/api/versions.json, schema 1).
 * Follows Sentinel Mail's UpdateCheck pattern (Mail 1.3.0),
 * adapted to this codebase's JSON idiom (org.json).
 *
 * The feed's contract, read from the site's own source: `apps`
 * is keyed by product slug ("ogre" for this app) and carries
 * ANDROID editions only — name, package, versionName,
 * versionCode (NULLABLE: null means the site has no verified
 * code for the row, which this checker treats as "no signal",
 * never as a guess), apkUrl, file, size, sha256, notes, date —
 * plus a top-level productsPage URL, which is the download
 * hand-off: the app never downloads or installs anything
 * itself.
 *
 * WHEN it runs (the privacy shape, deliberate): Ogre is a
 * privacy browser, so there is NO launch beacon. The check runs
 * when the user opens Settings or About (once per process) or
 * taps "Check now". The fetch is a plain HTTPS GET to Sentinel's
 * own domain from the app process — never through Tor, never
 * through the browsing engine, carrying no identifier beyond
 * the request itself. Tor space never runs it.
 *
 * The desktop edition does not run this check today: it is a
 * separate module compiled from a pinned snapshot of these
 * sources, and the feed carries no desktop edition — its honest
 * state is the products page, and the parity train can carry
 * this file when the snapshot anchor next moves.
 *
 * Parsing and evaluation are pure and unit-tested; the network
 * half is a thin shell.
 */
object UpdateCheck {

    const val FEED_URL = "https://sentinelsafeguard.net/api/versions.json"
    const val PRODUCT_SLUG = "ogre"
    const val ANDROID_PACKAGE = "net.sentinelsafeguard.ogrebrowser"

    /** The download hand-off when the feed itself is silent:
     *  the products page is where every edition's current
     *  build lives. */
    const val PRODUCTS_PAGE_URL = "https://sentinelsafeguard.net/products"

    data class FeedEntry(
        val versionName: String?,
        val versionCode: Long?,
        val notes: String?,
        val date: String?,
        val productsPage: String?,
    )

    sealed interface Result {
        /** The feed carries a strictly newer build for this
         *  edition. [productsPage] is the hand-off target. */
        data class Available(
            val versionName: String?,
            val notes: String?,
            val productsPage: String?,
        ) : Result

        /** The feed's build is this build (or older). */
        data object Current : Result

        /** The feed has no usable signal for this edition (a
         *  null versionCode, or no Ogre entry). */
        data object NoSignal : Result

        /** The check itself failed (network, malformed feed). */
        data class Failed(val reason: String) : Result
    }

    /** The Ogre entry out of a feed document, or null when the
     *  document is not the feed / carries no Ogre entry. Pure. */
    fun parseFeed(jsonText: String): FeedEntry? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val apps = root.optJSONObject("apps") ?: return null
        val entry = apps.optJSONObject(PRODUCT_SLUG) ?: return null
        // The package must match this app — a feed that names
        // another package under our slug is not a signal about
        // us.
        val pkg = entry.optString("package").ifEmpty { null }
        if (pkg != null && pkg != ANDROID_PACKAGE) return null
        return FeedEntry(
            versionName = entry.optString("versionName").ifEmpty { null },
            // org.json materialises numbers as Number; anything
            // else (null, string) is no signal, never a guess.
            versionCode = (entry.opt("versionCode") as? Number)?.toLong(),
            notes = entry.optString("notes").ifEmpty { null },
            date = entry.optString("date").ifEmpty { null },
            productsPage = root.optString("productsPage").ifEmpty { null },
        )
    }

    /**
     * Feed entry + this build → verdict. Pure.
     *
     * [myVersionCode] is this build's Android versionCode; with
     * either side's code missing there is no honest comparison,
     * so: NoSignal. Version NAMES are never compared.
     */
    fun evaluate(entry: FeedEntry?, myVersionCode: Long?): Result {
        if (entry == null) return Result.NoSignal
        val feedCode = entry.versionCode ?: return Result.NoSignal
        val mine = myVersionCode ?: return Result.NoSignal
        return if (feedCode > mine) {
            Result.Available(entry.versionName, entry.notes, entry.productsPage)
        } else {
            Result.Current
        }
    }

    /** Fetch + evaluate. Blocking; call off the main thread. */
    fun fetch(myVersionCode: Long?): Result {
        val text = try {
            val conn = (URL(FEED_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
            }
            conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: Exception) {
            return Result.Failed(e.message ?: e.javaClass.simpleName)
        }
        return evaluate(parseFeed(text), myVersionCode)
    }
}
