## Ogre Browser Desktop 1.6.2: pages that load, and a faster start

Same look. The engine stays Chromium 152. Android stays at version 1.4.0.

### Downloads
- **Ogre-Browser-Desktop-1.6.2.exe**: Windows installer
- **Ogre-Browser-Desktop-1.6.2.deb**: Debian/Ubuntu (`sudo apt install ./Ogre-Browser-Desktop-1.6.2.deb`)
- **Ogre-Browser-1.4.0.apk**: Android (8.0+), the same file as in the 1.4.0 release

### Fixed
- **Blank tabs.** A page could stay white with its address as the title, because the ad-hiding script sometimes ran before the page existed.
- **Blank Tor tabs.** When several Tor tabs opened together, only the first one loaded.
- **Private tabs on Windows.** They could refuse every page with "could not be given its own isolated storage", because the setup behind them never started. The same message could also appear after another private tab was closed quickly or opened about 15 seconds earlier.
- **Saving on Windows.** History, favorites, settings and the tab session kept their first save and refused the later ones.
- **Tor session cleanup.** After a crashed Tor window its session folder could stay on disk until the next start. The wipe now keeps trying for a few seconds.
- **Hard to read text** in Settings, History, Favorites, Shields and About.

### Privacy
- Chromium's page preloading is off everywhere. A page could use it to reach a blocked site.
- In private tabs, requests from service workers and shared workers now go through the blocker.
- **Known limits:** WebSocket connections are not judged by the blocker in any tab, and service worker and shared worker requests are judged in private tabs only.

### Start and memory
- The window appears first and the engine starts behind it. Links clicked while it starts are kept.
- The Windows installer now carries its own engine and downloads nothing at first start. The very first start unpacks it once, which can take up to a minute on a slow PC.
- The filter lists use about a quarter of the memory they did.

### Signing (Android)
Signed with the Ogre Browser release key
`05:DB:01:8A:B2:08:38:98:CD:F3:D3:00:EE:40:5B:0D:2D:58:6D:DD:8C:89:0C:D6:78:CD:5A:2F:A3:7B:D7:A6`.
