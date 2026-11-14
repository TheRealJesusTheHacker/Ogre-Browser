package net.sentinelsafeguard.browserapp.desktop

// ---------------------------------------------------------------------------
// Desktop-only copy (EN + ES parity, like the shared tables).
// Everything here exists because the desktop facts differ from the
// phone's: a different engine, a bundled Tor daemon, no background
// media service. The honesty law applies to every line: a claim is
// here only if the desktop code makes it true.
// ---------------------------------------------------------------------------

object DesktopCopy {
    val EN: Map<String, String> = mapOf(
        "dt_engine_starting" to "Starting the browsing engine — the first launch unpacks it on this machine, which can take a moment.",
        "dt_engine_failed_title" to "The browsing engine could not start",
        "dt_engine_failed_body" to "No page was loaded. The engine log is at %1\$s.",
        "dt_retry" to "Try again",
        "dt_tab_tor_pending" to "Tor tab",
        "dt_tor_start_hint" to "Starting Tor opens this tab once the connection is ready — nothing loads before then.",
        "dt_tor_bootstrap_progress" to "Tor is connecting — %1\$d%%",
        "dt_open_tor_panel" to "Tor status",
        "dt_shields_engine_note" to "On desktop, Ogre blocks requests to known ad and tracker domains (%1\$s domains, from the same filter lists the Android edition bundles with uBlock Origin). It does not run uBlock Origin and does no cosmetic filtering — pages may show empty spaces where ads were removed.",
        "dt_shields_category_domains" to "Ad & tracker requests blocked",
        "dt_cookies_note" to "While protection is on for a site, third-party cookies for that site are refused. First-party cookies work normally. Private and Tor tabs keep all of their storage in memory only — nothing is written to disk.",
        "dt_https_note" to "Pages are upgraded to HTTPS. If the secure version fails, the page is not loaded over plain HTTP.",
        "dt_about_engine" to "Engine: Chromium %1\$s (CEF %2\$s), embedded with JCEF. The Android edition uses GeckoView — GeckoView has no desktop version, so the editions use different engines and this one states its own protections below rather than borrowing the phone's.",
        "dt_about_tor" to "Tor tabs route through a real Tor daemon bundled with this app (tor %1\$s, from the Tor Project). A Tor tab is created only after the daemon reports a built circuit AND its proxy port answers a live check; if either is lost, the tab's pages are closed and nothing falls back to a direct connection.",
        "dt_about_version" to "Ogre Browser Desktop %1\$s",
        "dt_about_data" to "Your data lives in %1\$s — nothing is sent anywhere by the app itself. There is no telemetry, no account, and no sync.",
        "dt_about_copyright" to "© 2026 Sentinel Safeguard LLC",
        "dt_settings_reduce_motion" to "Reduce motion",
        "dt_settings_reduce_motion_body" to "When on, the Ogre mark stays still and interface motion is kept to crossfades.",
        "dt_settings_site_compat_body" to "This edition is a desktop browser: every site gets the desktop site, so the Android edition's per-site desktop-mode choices and its YouTube Music rule are not needed here.",
        "dt_clear_data_cache_note" to "History and cookies are cleared now, private and Tor tabs are closed, and the engine cache is emptied the next time Ogre Browser starts.",
        "dt_download_cancel" to "Cancel download",
        "dt_download_canceled" to "Canceled",
        "dt_download_open" to "Open file",
        "dt_shortcuts_title" to "Keyboard shortcuts",
        "dt_shortcuts_body" to "Ctrl+T new tab · Ctrl+W close tab · Ctrl+Shift+T reopen closed tab · Ctrl+L address bar · Ctrl+R reload · Ctrl+F find in page · Ctrl+Tab next tab · Ctrl+Plus / Ctrl+Minus / Ctrl+0 zoom",
        "dt_tor_connections_country" to "Country",
        "dt_zoom" to "Zoom",
        "dt_clear_data_action" to "Clear data",
        "dt_menu_about" to "About Ogre Browser",
        "dt_menu_reopen_closed" to "Reopen closed tab",
        "dt_zoom_in" to "Zoom in",
        "dt_zoom_out" to "Zoom out",
        "dt_zoom_reset" to "Reset zoom",
        "dt_downloads_open_folder" to "Open Downloads folder",
    )

    val ES: Map<String, String> = mapOf(
        "dt_engine_starting" to "Iniciando el motor de navegación — el primer inicio lo desempaqueta en esta máquina, lo que puede tardar un momento.",
        "dt_engine_failed_title" to "El motor de navegación no pudo iniciarse",
        "dt_engine_failed_body" to "No se cargó ninguna página. El registro del motor está en %1\$s.",
        "dt_retry" to "Reintentar",
        "dt_tab_tor_pending" to "Pestaña Tor",
        "dt_tor_start_hint" to "Al iniciar Tor, esta pestaña se abre cuando la conexión esté lista — nada se carga antes.",
        "dt_tor_bootstrap_progress" to "Tor se está conectando — %1\$d%%",
        "dt_open_tor_panel" to "Estado de Tor",
        "dt_shields_engine_note" to "En escritorio, Ogre bloquea las solicitudes a dominios conocidos de anuncios y rastreadores (%1\$s dominios, de las mismas listas de filtros que la edición de Android incluye con uBlock Origin). No ejecuta uBlock Origin ni hace filtrado cosmético — las páginas pueden mostrar espacios vacíos donde se quitaron anuncios.",
        "dt_shields_category_domains" to "Solicitudes de anuncios y rastreadores bloqueadas",
        "dt_cookies_note" to "Mientras la protección esté activa para un sitio, se rechazan sus cookies de terceros. Las cookies propias funcionan con normalidad. Las pestañas privadas y Tor mantienen todo su almacenamiento solo en memoria — nada se escribe en disco.",
        "dt_https_note" to "Las páginas se actualizan a HTTPS. Si la versión segura falla, la página no se carga por HTTP simple.",
        "dt_about_engine" to "Motor: Chromium %1\$s (CEF %2\$s), integrado con JCEF. La edición de Android usa GeckoView — GeckoView no tiene versión de escritorio, así que las ediciones usan motores distintos y esta declara sus propias protecciones abajo en lugar de tomar las del teléfono.",
        "dt_about_tor" to "Las pestañas Tor pasan por un demonio Tor real incluido con esta app (tor %1\$s, del Tor Project). Una pestaña Tor se crea solo después de que el demonio informe de un circuito construido Y su puerto proxy responda a una comprobación en vivo; si se pierde cualquiera de los dos, las páginas de la pestaña se cierran y nada recurre a una conexión directa.",
        "dt_about_version" to "Ogre Browser Desktop %1\$s",
        "dt_about_data" to "Tus datos viven en %1\$s — la app en sí no envía nada a ninguna parte. No hay telemetría, ni cuenta, ni sincronización.",
        "dt_about_copyright" to "© 2026 Sentinel Safeguard LLC",
        "dt_settings_reduce_motion" to "Reducir movimiento",
        "dt_settings_reduce_motion_body" to "Cuando está activo, la marca Ogre permanece quieta y el movimiento de la interfaz se limita a fundidos.",
        "dt_settings_site_compat_body" to "Esta edición es un navegador de escritorio: cada sitio recibe el sitio de escritorio, así que las opciones de modo escritorio por sitio de la edición de Android y su regla de YouTube Music no son necesarias aquí.",
        "dt_clear_data_cache_note" to "El historial y las cookies se borran ahora, las pestañas privadas y Tor se cierran, y la caché del motor se vacía la próxima vez que se inicie Ogre Browser.",
        "dt_download_cancel" to "Cancelar descarga",
        "dt_download_canceled" to "Cancelada",
        "dt_download_open" to "Abrir archivo",
        "dt_shortcuts_title" to "Atajos de teclado",
        "dt_shortcuts_body" to "Ctrl+T pestaña nueva · Ctrl+W cerrar pestaña · Ctrl+Mayús+T reabrir pestaña cerrada · Ctrl+L barra de direcciones · Ctrl+R recargar · Ctrl+F buscar en la página · Ctrl+Tab pestaña siguiente · Ctrl+Más / Ctrl+Menos / Ctrl+0 zoom",
        "dt_tor_connections_country" to "País",
        "dt_zoom" to "Zoom",
        "dt_clear_data_action" to "Borrar datos",
        "dt_menu_about" to "Acerca de Ogre Browser",
        "dt_menu_reopen_closed" to "Reabrir pestaña cerrada",
        "dt_zoom_in" to "Acercar",
        "dt_zoom_out" to "Alejar",
        "dt_zoom_reset" to "Restablecer zoom",
        "dt_downloads_open_folder" to "Abrir la carpeta de descargas",
    )
}
