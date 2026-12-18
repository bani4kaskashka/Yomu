# Yomu for PC

The Windows version of Yomu. It reads comics from adult gallery sites in one clean window, so you do not have to use the sites' own pages.

> **18+ only.** Yomu shows explicit content from other websites. Use it only if you are an adult and this content is legal where you live.

It is the same app as the Android one, laid out for a mouse, a keyboard and a wide window. It reads the same 27 sites and does not download or save comics to your computer.

## Install and run

1. Download [Yomu-PC-windows.zip](https://github.com/bani4kaskashka/Yomu/releases/latest/download/Yomu-PC-windows.zip). It is in the same release as the Android app. Older versions are on the [Releases page](https://github.com/bani4kaskashka/Yomu/releases).
2. Unzip it anywhere, for example on your Desktop.
3. Open the `Yomu` folder and double-click `Yomu.exe`.

That is all. You do not need to install Java or anything else, it is inside the folder. To remove the app, delete the folder.

Needs Windows 10 or 11, 64-bit.

## What it does

- **Search** with one search box, and switch site with one click.
- **Sites** are shown in three groups: doujinshi and manga, series with chapters, western comics. Click **Edit** in the site list to hide the ones you do not use.
- **Sort** by newest, popular or top lists (what you can pick depends on the site).
- **Filter** by tags to include or exclude, type, language, rating and number of pages. The app only shows the filters the site you picked really has.
- **List or grid**: switch with the button next to Filters.
- **Gallery page**: cover, details, tags and page thumbnails. Click a tag to browse it. Right-click a tag to save it or block it. Blocked tags are hidden from results.
- **Artist pages** on 8muses and Erofus: click the artist name on a comic to see everything they made. Click the heart there to keep the artist in your favourites.
- **Reader**: scroll down like a webtoon, or flip pages left to right or right to left.
- **Library**: favourites and reading history. It remembers the page you stopped on.
- **Full screen**: click the button at the bottom of the bar on the left, or press **F11** or **Alt+Enter**. Gallery pages and the reader have the same button at the top right. It is real full screen: no title bar, no borders, and the Windows taskbar is covered. Press **Esc**, F11 or the button again to leave.
- **Sync**: keep favourites, history, saved tags and blocked tags the same on your phone and your computer. See "Sync with your other devices" below.

## Sync with your other devices

Yomu can keep your favourites, reading history, saved tags and blocked tags the same on all your devices, for example this computer and your phone with the Android app. Both need version 1.4 or newer.

There is no account and no server. The devices talk to each other directly over your own Wi-Fi or home network, and only while Yomu is open on both. Nothing leaves your network.

To connect a phone:

1. On the computer open **Settings**, find **Sync** and click **Show a code**. A picture (a QR code) and a short code like `ABCD-EFGH` appear.
2. The first time, Windows asks if Yomu may use the network. Click **Allow**. If you say no, the phone cannot reach the computer.
3. On the phone open Yomu, go to **Settings**, then **Sync**, and tap **Scan a code** to scan the picture. Or tap **Enter a code** and type the short code.
4. The window on the computer closes by itself and says which device joined. From now on the two stay the same.

You can also do it the other way round: show the code on the phone and click **Enter a code** on the computer. Showing it on the computer usually works better.

More devices join the same way, through any device that already syncs.

Good to know:

- Both devices must be on the same network, and Yomu must be open on both. Nothing syncs while the app is closed.
- A code works once and for 5 minutes.
- If you remove a favourite on one device, it is removed on the others too. When two devices changed the same thing, the newer change wins.
- Reading direction, list or grid, window size and the like are not synced. Each device keeps its own.
- **Sync now** asks the other devices right away. **Stop syncing** takes this computer out. Everything saved on it stays.
- Guest Wi-Fi and some office networks do not let devices see each other. Sync does not work there.

## Reader keys

| Key | What it does |
| --- | --- |
| Right and Left arrow | Next and previous page (swapped in right to left mode) |
| Space, Page Down | Next page, or scroll down one screen in scroll mode |
| Shift+Space, Page Up | Previous page, or scroll up one screen |
| Up and Down arrow | Scroll a little. In page mode they turn the page |
| Home and End | First and last page |
| + and - | Zoom in and out. 0 goes back to normal |
| G | Go to a page: type the number and press Enter |
| F, F11 or Alt+Enter | Full screen |
| M | Show or hide the bars |
| Esc | Close the reader |

With the mouse: click the middle of the page to show the bars with the page slider, the reading direction and zoom. In page mode click the right or left side to turn the page, or use the wheel. Hold Ctrl and turn the wheel to zoom. Double-click to zoom in on a spot, then drag to move around.

## Other keys

- **F11** or **Alt+Enter**: full screen, on every screen.
- **Esc** or **Alt+Left** or the back button on your mouse: go back.
- **Ctrl+F**: jump to the search box.
- **F5**: load the list again.
- **Enter** on a gallery page: start reading, or continue where you stopped.

## Your data

Everything stays on your computer, unless you turn on sync. Then it also goes to your own other devices, and nowhere else. There are no accounts and no tracking.

- Favourites, history, tags and settings are in `%APPDATA%\Yomu`.
- Pictures you looked at are kept for a while in a temporary cache in `%LOCALAPPDATA%\Yomu\cache` (at most 300 MB). You can empty it in Settings.

To start fresh, delete those two folders.

## Build it yourself

You need JDK 17. Nothing else: the build fetches what it needs.

```
gradlew createDistributable
```

The app ends up in `build\compose\binaries\main\app\Yomu`. Run `Yomu.exe` in there.

On Windows you can also run `build.bat`. It builds the app and makes `dist\Yomu-PC-windows.zip`. It expects the JDK in a `dev-tools` folder in your user folder, so change the path in it if yours is somewhere else.

To start the app straight from the source code:

```
gradlew run
```

To check that the site readers still work:

```
gradlew checkSites
```

To walk through the whole app against a real site without opening a window:

```
gradlew checkApp
```

Both talk to the real sites, so they need internet. They print numbers only.

To check sync, with pretend devices on this computer only:

```
gradlew test --tests app.yomu.SyncTest
gradlew checkSync
```

The first tests the sync rules and the talking between devices. The second clicks through the Sync part of Settings with a second copy of the app as the other device. Neither uses the network outside this computer.

## Good to know

- Yomu is not connected to any of these sites. If a site changes its pages, that part of the app can stop working until it is updated.
- There is no login, so content that needs an account is not available.
- Newer Luscious albums use AVIF pictures. This version cannot show those yet, so such pages say so instead of loading. The other 26 sites are not affected.
- Animated pictures show their first frame only.
- All content belongs to its owners. Yomu only displays what the sites already show.

## How it is made

Kotlin with Compose for Desktop. The site readers and the sync code in `src/main/kotlin/app/yomu/data` are the same code as in the Android app.
