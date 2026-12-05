<div align="center">

# 🎙️ MemeMic

**A soundboard that plays memes straight into your game's microphone.**
Your teammates hear the meme loud and clear, mixed with your voice. Nothing comes out of your speaker, so the game can't echo-cancel it away.

![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white)
![Shizuku](https://img.shields.io/badge/needs-Shizuku-FF6A3D)
![No root](https://img.shields.io/badge/root-not%20needed-2ED47A)
[![Build](https://github.com/XTelegram/MemeMic/actions/workflows/build.yml/badge.svg)](https://github.com/XTelegram/MemeMic/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/XTelegram/MemeMic?color=FF2E7E)](https://github.com/XTelegram/MemeMic/releases/latest)

**[📥 Download the latest APK](https://github.com/XTelegram/MemeMic/releases/latest)**

<img src="docs/screenshots/library.png" width="250" alt="Meme library"> &nbsp;
<img src="docs/screenshots/get-memes.png" width="250" alt="Get memes"> &nbsp;
<img src="docs/screenshots/manage.png" width="250" alt="Manage memes">

</div>

---

## 🎮 See it in action

<p align="center">
  <img src="docs/screenshots/ingame-panel.png" width="760" alt="MemeMic's meme list open over Free Fire MAX"><br>
  <sub>Tap the bubble: a compact, scrollable meme list opens over the game. Tap a meme and your squad hears it.</sub>
</p>

<p align="center">
  <img src="docs/screenshots/ingame-bubble.png" width="760" alt="MemeMic's floating bubble over Free Fire MAX"><br>
  <sub>Closed, it's just a small bubble you can drag anywhere. Hold it to stop all memes.</sub>
</p>

## 🕹️ Works with

MemeMic works with **any Android app that uses the microphone**. Pick it under *Sending to* and press Start.

| Games | Voice / chat apps |
|---|---|
| **Free Fire** & **Free Fire MAX** ✅ *tested* | Discord |
| **PUBG Mobile** & **BGMI** (Battlegrounds Mobile India) | WhatsApp calls |
| **Call of Duty: Mobile** (CODM) | Telegram voice chats |
| **Mobile Legends: Bang Bang** | Instagram / Messenger calls |
| **Roblox**, **Among Us**, **Minecraft**, **Stumble Guys** | Google Meet, Zoom |
| Any game with in-game voice chat | Any app that records the mic |

> ✅ = tested so far. The others use Android's standard microphone APIs, so they should work too. If one doesn't, please [open an issue](https://github.com/XTelegram/MemeMic/issues).

## Why?

The usual way to play a sound to your squad is to blast it out of the speaker and hope the mic picks it up. That doesn't work: games run **echo cancellation**, which removes anything coming out of your own speaker, so your teammates hear nothing (or a garbled mess).

MemeMic feeds the meme **directly into the game's microphone input**. The game thinks it's your voice. Clean audio, no speaker, works with headphones.

## ✨ Features

**In game**
- 🫧 **Floating bubble** over any game. Tap it for a compact, scrollable meme list that takes up little of the screen.
- ⭐ **Quick buttons**: your favourite memes (up to 6) sit under the bubble, one tap to fire.
- ▶️ **Live progress**: the playing meme fills up as it plays; tap it again to stop it.
- ✋ **Hold the bubble** to stop every meme at once.
- 🎲 **Random** meme button.
- 🗣️ **Your voice keeps working**: memes are mixed *on top* of your real mic.
- 🔇 **Echo cancellation**: teammates don't hear themselves come back through your mic.
- 🎧 **Memes in your ear**: hear your own memes quietly (adjustable, or off).

**Your meme library**
- ⬇️ **Get memes**: search [myinstants](https://www.myinstants.com), or browse 🔥 Trending, 🏆 Best of all time and 14 categories (India 🇮🇳 or Global 🌍). **▶ Preview before downloading**, tick several, download in one go. Scrolling loads the next page automatically.
- 🔗 **Any link**: a meme web page, a JSON list of links, or a direct `.mp3`.
- 🎙️ **Record your own clips** (silence at the start/end is trimmed for you).
- ＋ **Import** mp3, wav, ogg, m4a, aac, opus or flac from your phone.
- ⭐ **Favourites** go to the top of the in-game list.
- 🔀 **Reorder** (drag), **shuffle**, **rename**, and **bulk delete**.
- 🔊 Every clip is volume-normalised, so quiet and loud memes match.

**Controls**
- Separate volume for **your voice**, **memes**, and **memes in your ear**.
- Choose the target app: Free Fire, BGMI, Discord, WhatsApp… anything that uses the mic.
- Panel size: Small / Medium / Large.

## 🧠 How it works

```
 your real mic ─┐
                ├─► MemeMic mixer ─► Android AudioPolicy "injector" ─► game's microphone input
 meme clips ────┘    (runs as the shell user via Shizuku)
```

Android lets an app with the `MODIFY_AUDIO_ROUTING` permission register an **AudioPolicy** that replaces what a specific app records. Normal apps can't get that permission, but the **shell user** (the one ADB uses) already has it. [Shizuku](https://shizuku.rikka.app/) lets MemeMic run a small service as the shell user, **without root**.

That service:
1. Registers a policy that targets **only the app you picked** (by its UID). Every other app still gets your normal mic.
2. Records your real mic using the phone's voice-call path, so it gets **echo cancellation and noise suppression**.
3. Mixes your voice and any playing memes, and writes the result into the game's mic stream.

When you press **Stop** (or close MemeMic), the policy is removed and everything goes back to normal.

## 📋 Requirements

| | |
|---|---|
| **Android** | 10 or newer (tested on Android 16) |
| **[Shizuku](https://shizuku.rikka.app/download/)** | installed and running |
| **Root** | not needed |
| **Target app** | any app that records the mic (game voice chat, Discord, WhatsApp calls…) |

## 🚀 Setup

1. **Install Shizuku** and start it:
   - **Android 11+**: in Shizuku, choose *Start via Wireless debugging* (no computer needed), **or**
   - **Any version**: connect to a computer and run
     ```sh
     adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh
     ```
   > Without root, Shizuku has to be started again **after every reboot**.
2. **Install MemeMic**: download the APK from **[Releases](https://github.com/XTelegram/MemeMic/releases/latest)** (or see [Building](#-building)).
3. Open MemeMic and tap **Grant permission** for Shizuku.
4. Allow **Display over other apps** when asked (for the floating bubble).
5. Get some memes: tap **⬇ Download**, preview, tick, download.

## 🎮 Using it in a game

1. In MemeMic, pick the app under **Sending to** (Free Fire MAX by default) and tap **▶ Start**.
2. Open the game and turn **voice chat / the mic on**.
   > If the mic was already on, **turn it off and on once**. MemeMic can only take over a mic that's opened *after* you press Start.
3. MemeMic's status shows **🟢 Live: … hears you · echo-free**.
4. Tap the **bubble** → tap a meme. Tap a playing meme to stop it, or **hold the bubble** to stop all.

| Action | How |
|---|---|
| Open / close the meme list | tap the bubble |
| Move the bubble | drag it |
| Play a meme | tap it (list or quick buttons) |
| Stop one meme | tap it again while it plays |
| Stop everything | hold the bubble |
| Random meme | 🎲 in the list header |

## 🔗 Meme sources

**Get memes** has myinstants built in (search, Trending, Best of all time, and categories such as Memes, Reactions, Viral, Games, Movies, TV, Music, Sound effects, WhatsApp audios, TikTok trends, Sports, Politics, Anime and Pranks).

With **🔗 Link** you can open any:
- **Web page** that links to audio files (`.mp3`, `.wav`, `.ogg`, `.m4a`, `.aac`, `.opus`, `.flac`).
- **Direct audio link**, e.g. `https://example.com/bruh.mp3`.
- **JSON list**: key names are flexible, nested objects work too:
  ```json
  [
    { "name": "Bruh",      "url": "https://example.com/bruh.mp3" },
    { "title": "Vine boom", "mp3": "https://example.com/vine-boom.mp3" }
  ]
  ```

## 🛠️ Troubleshooting

<details>
<summary><b>Status says "Waiting for …"</b></summary>

The target app hasn't opened its mic since you pressed Start. Turn the in-game mic / voice chat **off and on once**.
</details>

<details>
<summary><b>"Shizuku isn't running" after a reboot</b></summary>

Normal without root. Start Shizuku again (Wireless debugging or ADB).
</details>

<details>
<summary><b>Teammates hear themselves (echo)</b></summary>

Keep **Echo cancellation** on. If the status shows a warning that echo cancellation isn't available on your phone, use headphones.
</details>

<details>
<summary><b>The bubble disappears / MemeMic stops in the background</b></summary>

Some phones (OnePlus, Xiaomi, vivo…) kill background apps aggressively. Set MemeMic's battery usage to **Unrestricted** and lock it in recent apps.
</details>

<details>
<summary><b>"This phone's shell user doesn't have MODIFY_AUDIO_ROUTING"</b></summary>

A few heavily modified ROMs remove this permission from the shell user. MemeMic can't inject audio on those phones.
</details>

<details>
<summary><b>Recording a clip says "Press Stop first"</b></summary>

While MemeMic is live it's using the mic for the game. Stop it, record your clip, then start again.
</details>

## 🛡️ Is it safe?

**Yes.** MemeMic is built to be safe and transparent:

- **100% open source.** Every line of code is in this repo. Read it, or build the APK yourself.
- **No root, no system changes.** Shizuku only uses the permissions Android already gives ADB (the "shell" user). Nothing on your phone is modified, and a reboot clears everything.
- **Doesn't touch your games.** MemeMic does **not** modify game files, inject code into games, read game memory, or intercept game traffic. It only uses Android's official **AudioPolicy** API to choose where a game's *microphone audio* comes from.
- **Only the app you pick, only while it's live.** Every other app keeps your normal mic. Press **Stop** (or close MemeMic) and the mic goes back to normal instantly.
- **No tracking.** No ads, no analytics, no accounts, no data collection. Your voice and recordings never leave your phone.
- **Internet only for memes.** MemeMic only goes online to search, preview and download memes from the sources *you* choose.
- **Verified builds.** Release APKs are built by GitHub Actions from this public code, signed with the same key every time, and published with a SHA-256 checksum.

| Permission | Why MemeMic needs it |
|---|---|
| Shizuku | To route the chosen app's mic input (shell-level audio permission) |
| Microphone | To record your own clips (and mix your voice while live) |
| Display over other apps | The floating bubble and meme list over the game |
| Notifications | The "MemeMic is live" notification with a Stop button |
| Internet | Searching, previewing and downloading memes |
| See installed apps | So you can pick which app hears the memes |

> MemeMic doesn't modify any game, but every game has its own rules about third-party apps and voice chat. Use it respectfully. We can't speak for game publishers.

## 🔋 Battery & privacy

- **Battery**: the mixer is plain 48 kHz mixing (no AI processing), and Shizuku itself idles at ~0% CPU. The main cost is the mic being on while MemeMic is live, so press Stop when you're done.
- **Privacy**: there are **no analytics, accounts or tracking**. Audio never leaves your phone. MemeMic only goes online when *you* browse or download memes.
- The mic takeover only affects the app you choose, and only while MemeMic is live.

## 📥 Download

| Where | What | Who |
|---|---|---|
| **[Releases](https://github.com/XTelegram/MemeMic/releases/latest)** | Signed APK for every version | Everyone, no login needed |
| **[Actions](https://github.com/XTelegram/MemeMic/actions/workflows/build.yml)** → latest run → *Artifacts* | Debug APK built from the newest commit | Testers (needs a GitHub login, kept 90 days) |

> Release and debug APKs are signed with different keys, so you can't install one over the other. Uninstall first (your memes are deleted).

## 🏗️ Building

Requirements: **JDK 17+** and the **Android SDK** (platform 36). Gradle is included. Every push is also built automatically by [GitHub Actions](.github/workflows/build.yml); pushing a `v*` tag publishes a release ([release.yml](.github/workflows/release.yml)).

```sh
git clone https://github.com/XTelegram/MemeMic.git
cd MemeMic
echo "sdk.dir=/path/to/Android/Sdk" > local.properties   # or set ANDROID_HOME
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 📁 Project structure

| File | What it does |
|---|---|
| `ShellService.kt` | Runs as the shell user via Shizuku: registers the AudioPolicy, records the mic, mixes and injects |
| `Engine.kt` | App side: Shizuku permission, binding the shell service, play/stop, "memes in your ear" |
| `BoardService.kt` | Foreground service: the floating bubble, the meme list and quick buttons |
| `MainActivity.kt` | Main screen: start/stop, status, mixer settings, library grid, recorder, import |
| `BrowseActivity.kt` | Get memes: search, sections, preview, bulk download |
| `ManageActivity.kt` | Reorder, shuffle, favourites, bulk delete |
| `Downloader.kt` | Finds audio in pages / JSON / links and downloads it |
| `SoundStore.kt` | The library: decodes everything to 48 kHz PCM, normalises, stores order and favourites |
| `Ui.kt` | Shared dark theme and widgets (tiles, rows, meter, mic icon) |
| `Prefs.kt` | Settings |

## ⚠️ Limitations

- **Normal phone calls** go through the modem, not Android's audio system, so they can't be injected. Internet voice (games, Discord, WhatsApp…) works.
- The target app must open its mic **after** you press Start.
- Needs Shizuku to be running (restart it after each reboot unless rooted).

## 🙏 Credits

- **[MicMask](https://github.com/Taocrypt/MicMask)**: the AudioPolicy injection approach comes from studying this excellent open-source voice changer. No code was copied.
- **[Shizuku](https://github.com/RikkaApps/Shizuku)** by RikkaApps: shell-level APIs without root.
- **[myinstants](https://www.myinstants.com)**: meme sounds belong to their original creators and uploaders.

## ⚖️ Disclaimer

Use MemeMic responsibly. Respect the people you play with, the rules of the games and platforms you use, and the rights of whoever made the sounds. MemeMic is not affiliated with or endorsed by Garena (Free Fire), Krafton (PUBG Mobile, BGMI), Activision (Call of Duty: Mobile), Moonton (Mobile Legends), Discord, Meta, myinstants, or any other game or platform mentioned here. All trademarks belong to their respective owners and are used only to describe compatibility.
