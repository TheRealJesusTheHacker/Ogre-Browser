## Ogre Browser Desktop 1.6.1: a real default browser

Same Emerald Depth look, same Ogre logo and app icon. Android stays at 1.4.0, and its APK is included here unchanged so the latest release has every download.

### Downloads
- **Ogre-Browser-Desktop-1.6.1.exe**: Windows installer
- **Ogre-Browser-Desktop-1.6.1.deb**: Debian/Ubuntu (`sudo apt install ./Ogre-Browser-Desktop-1.6.1.deb`)
- **Ogre-Browser-1.4.0.apk**: Android (8.0+), unchanged from the 1.4.0 release

### Desktop
- **"Set as default browser" now works.** Before, neither installer told your computer that Ogre is a web browser, so Windows never listed Ogre in Default Apps and Linux had no link handler to switch to. Now Ogre registers itself as a browser for your user account when it starts. It needs no admin rights.
  - **Windows:** the button opens Default Apps directly on Ogre's page. Choose **Set default** to finish. Windows always asks you to confirm this yourself.
  - **Linux:** one click sets it and checks that it worked. The app menu shows a single Ogre entry.
- **Links from other apps open in your Ogre window.** Clicking a link in email, chat or a document opens it as a new tab in the window you already have and brings that window to the front. Before, every click started a second copy of the browser on the same profile.

### Still included
Everything from the 1.4.0 / 1.6.0 polish release: the window fits your screen, visible back and forward arrows, persistent tabs with lazy restore, uBlock Origin pinned lists, Tor tabs that fail closed, and private tabs that write nothing.

### Signing (Android)
Signed with the Ogre Browser release key
`05:DB:01:8A:B2:08:38:98:CD:F3:D3:00:EE:40:5B:0D:2D:58:6D:DD:8C:89:0C:D6:78:CD:5A:2F:A3:7B:D7:A6`.
