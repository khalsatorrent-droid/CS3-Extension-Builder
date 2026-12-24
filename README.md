<div align="center">

# 🧩 CS3 Extension Builder

### Browse a site. Press play. Get a CloudStream extension starter kit. 🍿

[![Download](https://img.shields.io/github/v/release/khalsatorrent-droid/CS3-Extension-Builder?label=%E2%AC%87%EF%B8%8F%20Download%20APK&style=for-the-badge&color=brightgreen)](https://github.com/khalsatorrent-droid/CS3-Extension-Builder/releases/latest)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-blue?style=for-the-badge&logo=android&logoColor=white)

</div>

---

## 🤔 What is this?

[CloudStream](https://github.com/recloudstream/cloudstream) 📺 is a video app that plays nothing by itself. It needs **extensions**: small add-ons that teach it how to use a website.

Writing one normally means hours of detective work. 🕵️ **This app does the detective work for you.**

Think of it as a friend with a notebook 📓 looking over your shoulder. You use a website as usual, they note down how it works, then they write the first draft of the extension.

> 🧠 **You don't need to code to use this app.** The draft it writes may still need finishing, though. [Step 4](#step-4) shows how to get help with that.

---

## 📲 Install it

1. ⬇️ Open the **[latest release](https://github.com/khalsatorrent-droid/CS3-Extension-Builder/releases/latest)** on your Android phone.
2. 📦 Under **Assets**, tap the file ending in **`.apk`**.
3. 👆 Open the downloaded file. If Android asks, allow installs from your browser.
4. 🎉 Tap **Install**. Done!

🔄 The app tells you when a new version is out. You can also check with **⋮ → Check for updates**.

---

## 🚀 Make your first extension

### 🌐 Step 1: Show it the website

In the **Browser** tab, type the site's address and press **Go** on your keyboard. Then do these four things:

| | Do this | Why |
|:-:|---|---|
| 🏠 | **Open the home page** | So it learns what's on the menu |
| 🔍 | **Search for any title** | So it learns how search works |
| 🎬 | **Open a movie or show** (and an episode, if it has them) | So it learns where the details are |
| ▶️ | **Press play** and let the video really start | So it learns where the video comes from |

The bar under the address box ticks off **Home · Search · Title · Play** as you go. ✅

> 💡 **Golden rule:** it only knows what you show it. Skip "play", and it can't learn how to play!

### ✨ Step 2: Press the magic button

Go to the **Logs** tab and tap **Generate**. 🪄

All those rows are the notes it took. You don't have to read them.

### 👀 Step 3: See how it went

The **Code** tab opens with your new extension. Look at **Analysis** first: it says in words what was found and what's missing.

Something missing? Go back to the Browser, do that step, then tap **Regenerate**. 🔁

<a id="step-4"></a>
### 🏁 Step 4: Finish it and use it

What you have now is a **recipe 📝, not the cooked dish 🍲**. It must be checked and *built* into a `.cs3` file before CloudStream can use it. Pick your path:

- 🤖 **I don't code:** tap **→ Claude**. It shares your notes, the code and a ready-made message asking the AI to fix it up. The message is also copied, so you can paste it if needed. The result still has to be built, so follow the next path or ask a techie friend.
- 👩‍💻 **I code, or have a friend who does:** tap **Share .zip**. Copy the folder inside it into a project made from CloudStream's [plugin template](https://github.com/recloudstream/TestPlugins), then run `./gradlew YourExtensionName:make`.

> 🔐 **Before you share:** the notes can contain login cookies, which work a bit like a spare key to your account. Capture without signing in if you can, and only share with people and services you trust.

---

## 📱 Want to peek at an app instead?

1. Open the **Apps** tab and pick an app.
2. Tap **Monitor**. Android asks to allow a VPN connection the first time. Say yes.
3. Use the app: search, open something, press play. ▶️
4. Come back to see **every server it talked to**. 🗺️

🏦 **Your banking apps are left alone.** Only the app you picked is watched, and no certificate is installed.

📮 This shows *who* the app talks to, not *what* they say, like reading the address on an envelope without opening it. So it gives you clues, not a finished extension. Next, tap a server and choose **Open in Browser** to explore it.

---

## 🗺️ The four tabs

| Tab | In plain words |
|---|---|
| 🌐 **Browser** | Visit a website while the app takes notes |
| 📱 **Apps** | See which servers another app talks to |
| 📓 **Logs** | All the notes, plus the **Generate** button |
| 🧩 **Code** | Your extension, ready to share |

---

## 🆘 Something's not working?

| Problem | Try this |
|---|---|
| 😵 The site looks broken | Browser **⋮** → turn off **Deep capture**, then reload |
| 📜 The page won't scroll | Browser **⋮** → **Force scroll** |
| 🚫 A button does nothing | Browser **⋮** → turn off **Block ads & popups** |
| ⬜ **Play** won't get its tick | Let the video run for a few seconds, or try another server on the site |
| 🔒 "Certificate problem" pops up | The site's security is out of date. Tap **Open anyway** only if you know the site, and don't type passwords there |
| 👻 Monitor shows no servers | In Android settings, set **Private DNS** to *Off* or *Automatic*, then try again |
| 🧹 Notes are a mess | **⋮ → Clear Logs** and start fresh |
| 🤷 The extension doesn't work | Some sites scramble their video links. Use **→ Claude** or ask a developer |

---

## 📖 Tiny dictionary

- **Extension** 🧩: an add-on that teaches CloudStream one website
- **APK** 📦: an Android app's install file
- **Logs** 📓: the notes taken while you browse
- **Capture** 🎣: taking those notes
- **Server** 🏢: a computer that sends an app its pages and videos

---

## 🤓 For developers

<details>
<summary><b>All features</b></summary>

**Browser tab — capture a website**
- **Deep capture** (on by default): page and API requests are fetched by the app on the WebView's behalf, so each log has the real status code, request/response headers, cookies and response body. Redirects, video files and bot challenges (Cloudflare, DDoS-Guard) are handed back to the WebView automatically.
- A capture script is injected at document start into **every frame**, including embedded players, recording fetch/XHR request + response bodies, response headers, WebSockets, posted forms and `<video>` sources.
- **Page snapshots** store the rendered HTML of each page (for JS-built sites).
- **Element picker**: tap any element to get a CSS selector for it and its look-alikes, test it live, and save it as the site's card / title / poster / episodes / plot selector for the generator.
- **Capture checklist** (Home · Search · Title · Play) in the capture bar, a **▶ stream badge**, a **JS console** with reverse-engineering snippets, and **user-agent presets** (mobile, desktop, iPhone, Android TV, custom).
- ⋮ menu also has: deep capture, page snapshots, ad & popup blocking, pause capture, recent sites, cookies, clear site data, find in page. Popups open as tabs; fullscreen video works.

**Apps tab — monitor an app**
Pick an installed app and tap **Monitor**. The app opens inside a local VPN that only it uses and that carries only its DNS lookups, so you get the list of every server it talks to — API, video CDN, login/config, ads — with **no certificate**, and none of your other apps (banking included) are touched. Each server is in Logs too; open the API host in the Browser tab to go further. For full request contents, import a PCAP/HAR from PCAPdroid or Reqable.

**Logs tab**
Search across URLs, headers and bodies; filter by API / Streams / Pages / Main site / Errors; hide images/JS/CSS. Tap a request for everything about it (pretty-printed JSON, cURL, copy response). Export as a Claude-ready text log, HAR, or session JSON — or import HAR/session files.

**Code tab — generated extension**
The generator analyses the capture and builds a full plugin module:
- `XxxProvider.kt`: `mainPage`, `getMainPage`, `search`, `load`, `loadLinks`
- `XxxPlayer.kt`: turns a player page into links and subtitles (CloudStream's own extractors first, then packed scripts, base64, inner iframes)
- `XxxLinks.kt`: opens each HLS playlist once, keeps the best working quality with its real label, never offers a link twice
- `XxxMeta.kt`: fills in missing details from IMDb or AniList (exact title match only) and adds English subtitles
- `XxxSettings.kt`: Cloudflare bypass switch, connection test and debug log behind the gear icon
- `XxxPlugin.kt`, `build.gradle.kts`, `AndroidManifest.xml`, and `CAPTURE_NOTES.md` (what was detected and what to capture next)

There are three kinds of provider, picked from the capture:
- **HTML sites**: card / title / poster / episode selectors, sections and page addresses, seasons, server buttons, DooPlay, and players that are opened in steps (episode list → servers → link).
- **JSON APIs**, also on another domain, POST-only or GraphQL: every captured list becomes a home section; page numbers or offsets, seasons, sources, subtitles, picture-disguised HLS, keys fetched from an earlier answer.
- **Data inside the page** (Next, Nuxt, Inertia, `window.X = {…}`): handled like an API, read from the page itself.
- **TMDB sites**: lists, search and episodes from TMDB, videos from the captured players.

Share it as a **.zip** module, copy individual files, or **→ Claude** to send the log, module and a review prompt together.

</details>

<details>
<summary><b>Build the app yourself</b></summary>

GitHub Actions builds a signed APK on every push to `master` and publishes it under Releases. Pull requests are compiled and run the unit tests, which replay recorded visits to 30 made-up sites through the generator (`app/src/test`), also with ads, pop-ups and a different order of visits mixed in.

The sites themselves are in `tools/testsites` (`python3 tools/testsites/sites.py 8080`). The **Device test** workflow, started by hand under Actions, runs the real app on Android 8 and 14 emulators against them (`app/src/androidTest`, `tools/device`).

Locally: JDK 17, Android SDK 34, then

```bash
./gradlew testDebugUnitTest assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Requires Android 8.0+.

</details>

<details>
<summary><b>Project structure</b></summary>

```
app/src/main/java/com/khalsatorrent/cs3builder/
├── MainActivity.kt              — bottom nav host (Browser, Apps, Logs, Code)
├── model/                       — NetworkLog + LogKind, generated template/files
├── network/
│   ├── LogRepository.kt         — capture store (merge, cap, pause, persist)
│   ├── LoggingWebViewClient.kt  — request interception, DOM snapshots, JS bridge
│   ├── DeepCapture.kt           — OkHttp fetch on the WebView's behalf
│   ├── LogLimits.kt             — what a very long capture gives up first
│   ├── CaptureScripts.kt        — injected fetch/XHR/WebSocket/media hook, ad blocker
│   └── AdBlocker.kt
├── codegen/
│   ├── CaptureSite.kt           — which of several sites in a log is meant
│   ├── SiteAnalyzer.kt          — base URL, search, pages, streams, embeds, APIs
│   ├── HtmlAnalyzer.kt          — jsoup selector detection (cards, detail, episodes)
│   ├── JsonShape.kt             — JSON list/field detection
│   ├── EmbeddedJson.kt          — data inside the page
│   ├── AjaxAnalyzer.kt          — players opened in steps
│   ├── ApiFlowAnalyzer.kt       — JSON APIs: lists, details, episodes, playback
│   ├── Tmdb.kt                  — sites built on TMDB
│   ├── HtmlProviderGenerator.kt, ApiProviderGenerator.kt — provider code
│   ├── HelperTemplates.kt       — Player, Links and Meta helpers of every module
│   └── CS3CodeGenerator.kt      — puts the module together
├── export/                      — Claude log, HAR, cURL export; HAR/session import
├── ui/                          — Browser, Apps, Logs (+ detail sheet), Code
└── utils/                       — share/zip helpers, prefs, code highlighter
```

</details>

---

## 🤝 Play nice

Respect the rules of the sites and apps you capture, and the people who make the things you watch. 💛

---

## 📄 License

This project is free and open source under the **[MIT License](LICENSE)**. In plain words:

| | |
|:-:|---|
| ✅ | **Use it** for anything, personal or commercial |
| ✅ | **Change it** and make it your own |
| ✅ | **Share it**, or even sell your version |
| 📌 | **Keep the copyright and license text** in any copy you share |
| ⚠️ | **No warranty:** it comes as it is, and the author isn't liable if something goes wrong |

> 🧩 This covers the app itself, not the websites, apps or videos you use it with. Those belong to their owners.

<sub>This is just a friendly summary. The [LICENSE](LICENSE) file is what counts.</sub>

<div align="center">

**Copyright © 2026 [khalsatorrent-droid](https://github.com/khalsatorrent-droid)**

</div>
