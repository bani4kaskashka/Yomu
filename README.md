<p align="center">
  <img src="icon.svg" width="112" alt="Yomu icon">
</p>

<h1 align="center">Yomu</h1>

<p align="center">A simple Android app for reading comics from adult gallery sites, without fighting their mobile pages.</p>

> **18+ only.** Yomu shows explicit content from other websites. Use it only if you are an adult and this content is legal where you live.

## What it does

Yomu is a reader. It loads galleries straight from the sites and shows them in one clean app. It does not download or save comics to your phone.

It can read 27 sites.

Doujinshi and manga galleries:

- E-Hentai
- nhentai
- IMHentai
- HentaiFox
- AsmHentai
- Pururin
- 3Hentai
- HentaiForce
- HentaiPaw
- 9Hentai
- nhentai.xxx
- Doujin.sexy
- Doujins
- Luscious
- MyHentaiGallery

Series with chapters:

- Hentai2Read
- HentaiHere
- MangaDex

Western comics:

- 8muses
- Erofus
- ComicPorn
- Multporn
- HD Porn Comics
- AllPornComic
- ILikeComix
- XYZ Comics
- Egg Porn Comics

## Features

- **Search** with one search box, and switch site with one tap.
- **Sort** by newest, popular or top lists (what you can pick depends on the site).
- **Filter** by tags, type, language, rating and number of pages.
- **Tags**: tap a tag to browse it. Hold a tag to save it or block it. Blocked tags are hidden from results.
- **Reader**: scroll down like a webtoon, or flip pages left to right or right to left.
- **Zoom**: pinch or double tap.
- **Jump** to any page with the slider or the page thumbnails.
- **Library**: favourites and reading history. It remembers the page you stopped on.
- **Artist pages** on 8muses and Erofus: tap the artist name on a comic to see everything they made. Tap the heart there to keep the artist in your favourites.
- **Sync**: keep favourites, history and tags the same on all your devices, over your own Wi-Fi. No account needed.
- **Privacy**: an option to hide the app in the recent apps view.

Not every site supports every filter. The app only shows the filters and sort choices that the site you picked really has. Some sites only have search, one tag at a time, and sorting.

Tap the site name to open the site list. All sites are shown in groups on one screen. Tap **Edit** there to hide the sites you do not use, or to bring them back.

## Install

1. Download [`Yomu.apk`](https://github.com/bani4kaskashka/Yomu/releases/latest/download/Yomu.apk) on your Android phone. Older versions are on the [Releases](https://github.com/bani4kaskashka/Yomu/releases) page.
2. Open the file. If Android asks, allow installing apps from this source.
3. Open Yomu.

Needs Android 8.0 or newer.

## How to use

- **Browse** tab: search, pick a site, sort and filter.
- Tap a gallery to see its details, tags and pages. Tap **Read** to start.
- In the reader, tap the middle of the screen to show the page slider and the reading direction menu. In page mode, tap the left or right side to turn the page.
- **Library** tab: your favourites and history.
- **Settings** tab: reading direction, preferred language, which sites to show, sync, blocked tags and saved tags.

## Sync your devices

Sync keeps your favourites, reading history, saved tags, blocked tags, hidden sites and preferred language the same on every device that runs Yomu 1.4 or newer. Remove something on one device and it is removed on the others too.

To connect two devices:

1. Put both on the same Wi-Fi and open Yomu on both.
2. On one device go to **Settings**, then **Sync**, and tap **Show a code**.
3. On the other device go to the same place. Tap **Scan a code** and point the camera at the picture, or tap **Enter a code** and type the 8 characters.

That is all. From then on the devices find each other by themselves whenever Yomu is open on both and they are on the same Wi-Fi. To add a third device, show a code on any device that already syncs.

Good to know about sync:

- For now this is between Android devices. The Windows version gets sync next.
- It only works while Yomu is open on both devices. Nothing happens in the background.
- If connecting fails, try again. Phones on Wi-Fi sometimes miss the first try.
- It works on your own network. Guest Wi-Fi and some public networks stop devices from seeing each other.
- Scanning asks for the camera. Typing the code does not need it.
- **Stop syncing** in Settings takes one device out. What is saved on it stays.

## Your data

Your favourites, history and tags are stored in the app on your device. If you turn on sync, they also go to your other devices, straight over your own Wi-Fi and encrypted. They never go to a server. There are no accounts and no tracking. Images are kept in a temporary cache that you can clear in Settings.

## Build it yourself

You need JDK 17 and the Android SDK (platform 35).

```
gradlew assembleRelease
```

The APK ends up in `app/build/outputs/apk/release/`.

On Windows you can also run `build.bat`. It expects the JDK and Android SDK in a `dev-tools` folder in your user folder, so change the paths in it if yours are somewhere else.

To check that the site readers still work, run:

```
gradlew :app:testDebugUnitTest
```

This talks to the real sites, so it needs internet. To check only sync, which needs no internet, run:

```
gradlew :app:testDebugUnitTest --tests "app.yomu.SyncTest"
```

## Good to know

- Yomu is not connected to any of these sites. If a site changes its pages, that part of the app can stop working until it is updated.
- There is no login, so content that needs an account is not available.
- Newer Luscious albums use AVIF pictures. Those need Android 12 or newer to show.
- All content belongs to its owners. Yomu only displays what the sites already show.
