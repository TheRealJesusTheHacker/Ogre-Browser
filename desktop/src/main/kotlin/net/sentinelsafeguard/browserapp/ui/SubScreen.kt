package net.sentinelsafeguard.browserapp.ui

// ---------------------------------------------------------------------------
// The main window's sub-screens, as named by the shared chrome
// logic (ui/ChromeLogic.kt's subScreenFor / subScreenForTorReturn).
//
// On Android this enum is declared in ui/BrowserScreen.kt, which
// is not part of the desktop's shared sources (the desktop chrome
// is its own composables). The desktop supplies the IDENTICAL
// type here so the synced ChromeLogic and its pins
// (ToolbarLogicTest) compile and mean the same thing on both
// platforms. The desktop window's own panel state stays the
// desktop Panel enum (desktop/BrowserController.kt);
// BrowserController.openToolbarDestination maps between the two
// through ChromeLogic.subScreenFor, so the mapping the phone
// pins is the mapping the desktop runs.
// ---------------------------------------------------------------------------

enum class SubScreen { NONE, FAVORITES, HISTORY, DOWNLOADS, SETTINGS, ABOUT, TOR_CONNECTIONS }
