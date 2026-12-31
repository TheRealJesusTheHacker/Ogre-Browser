## Ogre Browser Desktop 1.7.0: a new look

The engine stays Chromium 152. Android stays at version 1.4.0.

### Downloads
- **Ogre-Browser-Desktop-1.7.0.exe**: Windows installer
- **Ogre-Browser-Desktop-1.7.0.deb**: Debian/Ubuntu (`sudo apt install ./Ogre-Browser-Desktop-1.7.0.deb`)
- **Ogre-Browser-1.4.0.apk**: Android (8.0+), the same file as in the 1.4.0 release

### Look
- **The title bar is dark** on Windows 11 and matches the browser.
- **The menu opens in front of the page.** Before, an open page covered most of it. It has icons and shortcuts, and fits small screens down to About.
- **Home fits your screen**, and scrolls when it does not.
- New tabs, toolbar and address bar. The address shows the site's name first; plain http is always spelled out.
- Settings, Shields, History, Favorites, Downloads and About are laid out as cards. A switch that is off now looks off.

### Privacy
- **The engine no longer contacts Google by itself.** Before, it did so seconds after every start: update checks, clock, account check, search warm-up.
- **Known limits:** WebSocket connections are not judged by the blocker in any tab, and service worker and shared worker requests are judged in private tabs only.

### Signing (Android)
Signed with the Ogre Browser release key
`05:DB:01:8A:B2:08:38:98:CD:F3:D3:00:EE:40:5B:0D:2D:58:6D:DD:8C:89:0C:D6:78:CD:5A:2F:A3:7B:D7:A6`.
