# Changelog

All notable changes to CS3 Extension Builder will be documented in this file.

## [Unreleased]

## [2.0.29] - 2026-12-24


### Extensions
- **Works on many more kinds of sites.** Tested on 30 made-up sites now (15 before), with ads, pop-ups and visits in any order mixed in: home, search, details, episodes and links work on all of them
- New: sites that keep their data inside the page (Next, Nuxt, Laravel), sites that ask for a key or a page code first, download sites with in-between pages, players built by a script, "load more" lists, Algolia search, live TV
- Episodes and seasons are recognised in many more languages
- Ads, trailers, pop-up pages, menus, comments and search suggestions are no longer mistaken for the real thing
- The name of a site no longer confuses it (sites with "download", "app" or "season" in their name lost their sections or got wrong episodes)
- Two sites in one log: the one you browsed last is used
- No more "Next" or search page as a home section, and no two rows with the same name

### Browser
- Sites with a bad certificate ask you instead of staying blank; pages with a password prompt and upload buttons work
- All your tabs come back after a switch to dark mode or after Android closed the app
- "Page not available" screens are no longer saved as the site
- Pages you leave quickly are saved with their results
- Android 8: the address bar follows you again and the keyboard no longer pops up by itself
- Links that want to open another app go to the web page instead, when the link names one

### Everything else
- HAR files from Chrome and proxy apps give the same extension as the app's own captures (checked with simulated files of 30 sites)
- Very long sessions keep your home, search and title pages; pictures, scripts and repeats go first
- "Grab scripts" no longer pushes the captured answers out of a session
- The generated code stays when the screen changes
- Damaged capture files no longer crash the app
- Landscape, large text and phones with a camera hole: nothing is cut off or hidden
- The Play step is no longer ticked by an ad, and the app monitor skips made-up server names

## [2.0.28] - 2026-12-23


### Extensions
- **Much better extensions.** Tested on 15 made-up sites of different kinds: home, search, details, episodes and links work on all of them
- Works with more sites: APIs on another domain, POST-only and GraphQL APIs, TMDB sites, short-drama sites, and players that open in steps (episodes, servers, link)
- Real season numbers, several home sections, correct second pages, and searches with more than one word
- Every video link is checked: best working quality, real quality label, no duplicates, subtitles included
- Missing plot, cast and rating are filled in from IMDb or AniList, with English subtitles
- Fixed extensions that did not compile, and normal videos that were sent through a proxy for no reason

### Browser
- Element picker works when you tap with a finger
- A page that crashes no longer closes the whole app
- Single-page sites: the address bar and the saved pages follow you
- The ad blocker no longer hides good players or breaks pages that open a window
- Downloads go to the normal Downloads folder; pages stop playing sound in the background
- More is captured: search forms, embedded players, playlists and JSON sent under a wrong label, live event streams

### Everything else
- Your last session is kept even when Android closes the app, and big sessions are no longer lost
- App monitor stops at once, keeps its server list after Stop, and no longer blocks IPv6
- Large HAR files open; packet captures show full requests with their answers
- Player tries other formats and says why a video does not play
- Edit & resend sends large bodies completely

## [2.0.27] - 2026-12-21

### Changed
- See commit log for details

## [2.0.26] - 2026-12-21

### Changed
- See commit log for details

## [2.0.25] - 2026-12-21

### Changed
- See commit log for details

## [2.0.24] - 2026-12-21

### Changed
- See commit log for details

## [2.0.23] - 2026-12-21

### Changed
- See commit log for details

## [2.0.22] - 2026-12-21


### Changed
- **Update notes that say what changed**: the release body is built from the changelog summary written here (moved into the new version by the release workflow) and a commit list grouped into Features / Fixes / Improvements / Documentation instead of raw one-liners. The in-app update popup shows the same cleaned text.

## [2.0.21] - 2026-12-21

### Changed
- **More room to browse**: the Browser tab hides the app toolbar (the URL bar is its own top bar) and the status-bar inset moves to the content, so the page gets the full height.
- **Slimmer chrome**: 36dp URL controls, 30dp capture-status and element-picker bars, 24dp buttons, smaller text and a compact bottom navigation.

## [2.0.20] - 2026-12-21

### Changed
- See commit log for details

## [2.0.19] - 2026-12-19

### Changed
- See commit log for details

## [2.0.18] - 2026-12-19

### Changed
- See commit log for details

### Added
- **Every generated extension gets a settings screen**: a `<Name>Settings.kt` with a Cloudflare bypass switch, a *Test the site connection* button and a debug log (requests, answers and errors) that can be read or cleared - wired to the extension's gear icon.
- **Debug logging in the provider**: when the debug log is on, every GET / POST is written with its status code and size, and the Cloudflare interceptor follows the settings switch.

### Fixed
- **Signed headers are no longer baked into the code**: a captured header that is made per request (a signature, a session token, a timestamp) is written as a comment instead of a constant that works once and then silently fails.
- **Home-feed style APIs no longer produce a nonsense list path**: JSON keys that are really an address (`/anime/top-watched?range=month`) are not followed.
- **The search endpoint is no longer picked as a title's detail page.**
- **Episode ids that end in `id` are recognised** (`routeId`), so arrays that name their id that way are no longer skipped.

## [2.0.17] - 2026-12-19

### Changed
- See commit log for details

### Added
- **API-flow generator**: when the detail answer carries no episodes, the module now fetches them from the separate episode endpoint; a captured embed player chain (episode embed page -> player id -> source JSON) generates the resolution code with subtitles; wrapper arrays like `{"data":[{...}]}` are followed for detail objects
- **Catalogue paging**: when the captured API ignores page parameters, the provider pages the full list client-side instead of inventing a `?page=` parameter

### Fixed
- **Giant JSON responses**: bodies cut off at the capture cap are repaired (complete prefix + closed containers) instead of being dropped, so huge catalogues can still be analysed
- **List detection**: episode/playlist arrays and endpoints are no longer mistaken for the catalogue, and repeated requests of the catalogue endpoint are no longer treated as detail pages

## [2.0.16] - 2026-12-19

### Changed
- See commit log for details

## [2.0.15] - 2026-11-18

### Changed
- See commit log for details

### Fixed
- **Sign-in pages still stuck / cut off** (e.g. player.arcod.xyz: "I accept the Terms of Use" and the buttons below it unreachable). The scroll fix used to run for only ~5 seconds after load, so a login card rendered later stayed locked. It now stays active for the whole page (re-checks as the page changes), also unlocks html/body when the content is taller than the screen, and resets `touch-action` locks on any container

### Added
- ⋮ → **Force scroll (page stuck / cut off)**: aggressive fallback for stubborn pages — drops fixed heights on html/body and ignores page scripts that cancel touch/wheel scrolling

## [2.0.14] - 2026-11-18

### Changed
- See commit log for details

### Fixed
- **Pages that could not be scrolled** (e.g. a sign-in page whose "I accept the Terms" checkbox and button sat below the visible area). Pages that lock themselves with `overflow:hidden` are now un-clipped automatically after load, only where content really is cut off; the WebView also keeps ownership of vertical drags. Toggle: ⋮ → "Make clipped pages scrollable"

### Added
- **DRM playback in the browser**: Widevine/EME requests for the protected-media identifier are now granted, so encrypted streams can open a key session (hardware acceleration is declared explicitly for the main activity). Playback quality depends on the device's Widevine level
- **WebAssembly**: `.wasm` modules are loaded by the WebView untouched (streaming compile and caching), and are no longer buffered by the capture hook

## [2.0.13] - 2026-11-08

### Changed
- See commit log for details

## [2.0.12] - 2026-11-03

### Changed
- See commit log for details

### Added
- **App Monitor** (Apps tab → pick an app → Monitor): a local VPN that only the chosen app is placed in and that routes only its DNS. Lists every server the app talks to — sorted API → video CDN → login/config → ads — with no certificate and without touching any other app. Servers also land in Logs; tap one to open it in the browser
- **Element picker** (browser ⋮ → Pick element): tap anything on a page to get a CSS selector that matches it and its look-alikes, with a live match count, Parent/Child, and one-tap "use as Card / Card title / Poster / Episodes / Page title / Plot / Genres". The generator uses your picks instead of its guesses
- **Capture checklist** in the capture bar (Home · Search · Title · Play) — tap it to see what is still missing before you generate
- **Stream badge**: a ▶ N button appears as soon as playable media is captured
- **JS console** with reverse-engineering snippets (video sources, iframes, storage, inline JSON, player globals…)
- **User-agent presets**: Mobile, Desktop, iPhone, Android TV, Custom
- **Edit & resend** on any request in Logs: change URL, headers or body and replay it; the reply is logged

## [2.0.11] - 2026-11-01

### Changed
- See commit log for details

## [2.0.10] - 2026-11-01

### Changed
- See commit log for details

## [2.0.9] - 2026-11-01

### Changed
- See commit log for details

## [2.0.8] - 2026-10-31

### Changed
- See commit log for details

## [2.0.7] - 2026-10-31

### Changed
- See commit log for details

## [2.0.6] - 2026-10-31

### Changed
- See commit log for details

## [2.0.5] - 2026-10-31

### Changed
- See commit log for details

## [2.0.4] - 2026-10-24

### Changed
- See commit log for details

### Added
- Import **.pcap / .pcapng** captures (PCAPdroid, tcpdump, Wireshark): parses IPv4/IPv6, TCP/UDP, extracts HTTPS hostnames from the TLS ClientHello (SNI), full plaintext HTTP requests/responses and DNS lookups into Logs. Lets you capture an app with **no certificate** (PCAPdroid, decryption off, per-app — banking apps untouched) and still learn its endpoints.
- Apps tab rewritten around the no-system-certificate flow: PCAPdroid first, one-tap capture of a single app (decrypt off or on), clear guidance that the Browser tab gets the response bodies without any certificate

## [2.0.3] - 2026-10-24

### Changed
- See commit log for details

### Changed
- Browser tabs: popups (`window.open`, `target=_blank`) now open as real new tabs while the opener page stays alive with its state, so "watch N ads to unlock" players keep counting. Back closes the popup tab and returns to the page; the tab counter next to the URL bar switches between tabs

## [2.0.2] - 2026-10-24

### Changed
- See commit log for details

### Fixed
- Sites that open ads with `window.open` ("watch N ads to unlock the stream") no longer think a popup blocker is on: popups now open in a closable overlay window, and their traffic is captured too

## [2.0.1] - 2026-10-24

### Changed
- See commit log for details

### Added
- **Deep capture**: the browser now fetches page/API requests itself so every log has the real status code, response headers, Set-Cookie and response body (falls back to the WebView automatically for redirects, video and Cloudflare challenges)
- Capture hook injected at document start into **every frame**, so embedded players/iframes are captured; logs fetch/XHR request + response bodies, response headers, WebSockets and `<video src>`
- Rendered **page HTML snapshots** (DOM) for JS-built sites, plus cookies on every request
- **Apps tab**: capture another app's traffic with Reqable / HttpCanary / PCAPdroid (one-tap PCAPdroid capture filtered to the app) and **import HAR** files into Logs
- Log viewer: search, filters (API / Streams / Pages / Main site / Errors), hide noise, size & timing, live count badge, detail sheet with copy URL / cURL / response
- Exports: Claude-ready log, HAR, session JSON; "→ Claude" sends the log + generated module + prompt
- Browser: ⋮ menu (deep capture, page snapshots, ad/popup blocking, desktop mode, pause, recent sites, cookies viewer, clear site data), fullscreen video, progress bar, recent-sites start page
- Session is saved and restored if the app is killed

### Changed
- **Code generator rewritten**: detects card/title/poster selectors from captured HTML, search (GET, form POST, JSON POST, path style), JSON response shapes → typed data classes, detail & episode selectors, home sections, pagination, DooPlay sites, server buttons, known embed hosts, and the Referer/Origin each stream needs
- Generates a complete plugin module (Provider, Plugin, build.gradle.kts, manifest, models, analysis notes) using `newExtractorLink`; shareable as a .zip
- Minimum Android version is now 8.0 (API 26)

### Fixed
- Generated JSON search code referenced an undefined variable
- Fragments duplicated / blank after the app was recreated; Logs toolbar menu showing on every tab

## [1.0.1] - 2026-10-19

### Changed
- See commit log for details

## [1.0.0] - 2026-10-14

### Added
- WebView browser with full HTTP traffic interception (OkHttp + JS injection)
- Captures request/response headers, cookies, bodies (up to 50KB) for every network call
- JavaScript fetch and XHR monkey-patching for complete traffic coverage
- Real-time network log viewer with color-coded method and status badges
- Automatic CloudStream 3 (CS3) extension code generation from captured traffic
- Pattern detection for search endpoints, streaming URLs (.m3u8, .mp4, etc.), and JSON APIs
- Generated Kotlin code includes defaultHeaders, search(), getMainPage(), load(), loadLinks()
- Share generated `.kt` file via Android share sheet
- Share code + log summary directly with Claude (pre-formatted prompt)
- GitHub Actions CI: debug APK built on every push
