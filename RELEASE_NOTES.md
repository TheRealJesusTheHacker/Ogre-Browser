## Ogre Browser: Android 1.4.0 and Desktop 1.6.0, the polish release

Same Emerald Depth look, same Ogre logo and app icon. Sharper everywhere.

### Downloads
- **Ogre-Browser-1.4.0.apk**: Android (8.0+)
- **Ogre-Browser-Desktop-1.6.0.exe**: Windows installer
- **Ogre-Browser-Desktop-1.6.0.deb**: Debian/Ubuntu (`sudo apt install ./Ogre-Browser-Desktop-1.6.0.deb`)

### Android
- **A readable address bar.** It shows the site's domain (e.g. `en.wikipedia.org`) until you tap it, and the field is much wider: the back arrow only appears when there's a page to go back to, and reload has moved to the menu.
- **Chrome-style action row** at the top of the menu: forward, favorite, reload, share.
- **Cleaner home page.** The top bar no longer repeats the home page's search box. The "make default" banner is now a proper card with one clear button.
- **Tab tray redesign.** Each tab shows a badge for its kind (site initial, private eye, or Tor key), and the open tab has an emerald outline. Tor tabs sit directly under their Tor controls; before, the Tor header appeared twice. New tab, Private and Tor are now three easy tiles.
- The tab-switcher button now has a screen-reader label.

### Desktop
- **The window fits your screen.** On smaller or scaled displays it used to open wider than the screen and hide the toolbar's right side. It now centers, and opens maximized when needed.
- **Back and forward arrows are visible.** They were drawn almost black on the dark bar.
- The same new default-browser banner as on the phone.
- Links passed to Ogre when it launches (for example from a shortcut or "Open with") now open in a tab.

### Still included
Persistent tabs with lazy restore, uBlock Origin pinned lists, Tor tabs that fail closed, and private tabs that write nothing.

### Signing (Android)
Signed with the Ogre Browser release key
`05:DB:01:8A:B2:08:38:98:CD:F3:D3:00:EE:40:5B:0D:2D:58:6D:DD:8C:89:0C:D6:78:CD:5A:2F:A3:7B:D7:A6`. It updates 1.3.9 in place. Older (pre-1.3.9) installs must uninstall once.
