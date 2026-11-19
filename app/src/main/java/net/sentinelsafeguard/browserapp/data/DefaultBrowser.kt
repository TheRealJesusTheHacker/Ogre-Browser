package net.sentinelsafeguard.browserapp.data

// ---------------------------------------------------------------------------
// Default-browser decisions (1.3.0) — PURE: no Android types.
// The UI layer gathers the two platform facts (the RoleManager
// answer on API 29+, the resolved VIEW-handler package below
// it) and this object decides. Keeping the decision here means
// the "which mechanism, and what counts as default" rules are
// unit-tested, and the Android glue in the UI cannot drift into
// asking the wrong question on the wrong API level.
// ---------------------------------------------------------------------------

object DefaultBrowser {

    /** How the default-browser status is determined and the
     *  set-default request is launched on a given API level. */
    enum class Method { ROLE_MANAGER, INTENT_RESOLUTION }

    enum class Status { DEFAULT, NOT_DEFAULT }

    /** API 29 (Android 10) is where RoleManager / ROLE_BROWSER
     *  exists; below it the only honest signal is which package
     *  the system resolves a web VIEW intent to. */
    fun useRoleManager(sdkInt: Int): Boolean = sdkInt >= 29

    fun methodFor(sdkInt: Int): Method =
        if (useRoleManager(sdkInt)) Method.ROLE_MANAGER else Method.INTENT_RESOLUTION

    /** The decision. On the role path ONLY [roleHeld] counts —
     *  a stale intent resolution must not overrule the role the
     *  system itself reports. On the legacy path ONLY the
     *  resolved package counts: default exactly when the system
     *  resolves web links to this app's own package. */
    fun isDefault(
        sdkInt: Int,
        roleHeld: Boolean?,
        resolvedPackage: String?,
        ownPackage: String,
    ): Boolean = when (methodFor(sdkInt)) {
        Method.ROLE_MANAGER -> roleHeld == true
        Method.INTENT_RESOLUTION ->
            !resolvedPackage.isNullOrBlank() && resolvedPackage == ownPackage
    }

    fun statusFor(
        sdkInt: Int,
        roleHeld: Boolean?,
        resolvedPackage: String?,
        ownPackage: String,
    ): Status =
        if (isDefault(sdkInt, roleHeld, resolvedPackage, ownPackage)) {
            Status.DEFAULT
        } else {
            Status.NOT_DEFAULT
        }

    /** The Home banner's whole rule: shown only when Ogre is
     *  NOT the default AND the owner has not dismissed it. It
     *  never reappears after dismissal, and never appears while
     *  Ogre is the default. */
    fun shouldShowHomeBanner(isDefault: Boolean, dismissed: Boolean): Boolean =
        !isDefault && !dismissed
}
