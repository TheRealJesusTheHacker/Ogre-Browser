## Ogre Browser: Android 1.3.9 and Desktop 1.5.0

### Downloads
- **Ogre-Browser-1.3.9.apk**: Android (8.0+)
- **Ogre-Browser-Desktop-1.5.0.exe**: Windows installer
- **Ogre-Browser-Desktop-1.5.0.deb**: Debian/Ubuntu (`sudo apt install ./Ogre-Browser-Desktop-1.5.0.deb`)

### Persistent tabs
Your tabs come back after you close the browser, on both phone and desktop. Normal and Tor tabs are restored with their address, title and selection. Private tabs are never saved. If you turn on **Clear browsing data on exit**, nothing is saved or restored.

**New in Android 1.3.9:** saved tabs now restore lazily. At launch only the tab you were on loads; every other tab loads the first time you open it. This makes startup with many saved tabs much faster and lighter on memory. Desktop already worked this way.

### Also in this release (first GitHub release of these lines)
- Android: uBlock Origin filter lists pinned to the bundled snapshots, plus an in-app update check (Settings → Updates)
- Desktop 1.2–1.5: Chrome parity toolbar, Favorites with import, tab sessions, scoped network blocking, Global Privacy Control, query-parameter stripping and cosmetic (element-hiding) filtering

### Signing note (Android)
This APK is signed with the new **Ogre Browser release key**:
`05:DB:01:8A:B2:08:38:98:CD:F3:D3:00:EE:40:5B:0D:2D:58:6D:DD:8C:89:0C:D6:78:CD:5A:2F:A3:7B:D7:A6`.
If an older Ogre Browser APK is installed, Android will refuse to update it in place. Uninstall it once, then install this APK. Later releases signed with this key will update normally.
