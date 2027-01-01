# LiquidTV

A home-screen launcher for Android TV / Google TV (Android 8+, built and tested on a 1 GB RAM Android 14 TV).

- **For You / Live TV / Apps** home, with Trending inside For You, and Play that opens the show inside Netflix, Prime Video, JioHotstar or SonyLIV
- **Jarvis & Friday**: two background helpers that look after the TV (Wi-Fi reconnect, internet health, storage, apps
  that hang or close by themselves), follow rules you speak ("keep the volume low after 10 at night"), ask before
  they restart an app, and report in plain Hindi what they really did
- **Ad blocking** through the TV's Private DNS (HaGeZi lists via ControlD's free resolvers)
- **Skips YouTube ads** the moment YouTube turns their Skip button on (ads without one play on). LiquidTV joins the
  YouTube app on the same TV like a phone used as its remote; switch it off in **Status → Ad blocking**
- **Picture & sound modes** popup on the remote's ☰ button, automatic picture mode per app and per Live TV channel,
  softer light in the evening and less bass at night
- **Gemini assistant** (bring your own API key), clock, sleep timer, screensaver

## Install

1. Download `LiquidTV-<version>.apk` from [Releases](../../releases/latest).
2. Copy it to the TV (USB stick, a file-sharing app such as LocalSend / Send Files to TV, or `adb install`).
3. Allow installing from unknown sources for the app you open it with, then install it.
4. Press **HOME** on the remote and choose **LiquidTV** as the home app (always).
5. When LiquidTV asks, allow location (weather), microphone (voice) and notifications.

That gives the launcher, content rows, Play, apps and the assistant.

## Updates

From 1.7.7 on, LiquidTV looks for a newer release on this page while its home screen is open. When there is one, it says
so for a moment and keeps a dot on **Status**; **Status → Update LiquidTV** downloads it, and Android asks before it installs.
Older versions have to be updated by hand once, as in *Install*.

Only files signed with the developer's key are accepted: LiquidTV checks the key before it opens the installer, and Android checks
it again. To check a file yourself, `apksigner verify --print-certs LiquidTV-<version>.apk` has to show this SHA-256:

`932505869c7bf6588ab177546446f476768f6938874c0ec34522b895ac2f7f5f`

## Full setup (same as the developer's TV)

Ad blocking, the remote's ☰ picture popup, Jarvis & Friday's fixes and "what's playing" need a few
permissions that Android TV normally only lets a computer grant, once, over ADB.

### On the TV itself, no computer (Android 11 and newer)

LiquidTV opens **Set up this TV** the first time it starts (later: **Status → Set up this TV**).
Press OK on each row, top to bottom:

1. **Home app**, then **Weather, voice and alerts** (location, microphone, notifications).
2. **Remote helper**: turn on LiquidTV under Accessibility. LiquidTV needs it to read the pairing code in the next step.
3. **Full control**: turn on Developer options if asked (**About → Build**, press OK 7 times), then
   **Developer options → Wireless debugging → On → Pair device with pairing code**. Leave that dialog open:
   LiquidTV reads the code, pairs with its own TV, gives itself the permissions below, switches
   Wireless debugging off again and comes back by itself. It reads the screen only during these 10 minutes,
   after you pressed Full control.
4. **Ad blocking** (*Standard*, the HaGeZi Pro++ list), and optionally your own **Gemini** key.

If a TV refuses, or it runs Android 10 or older, use a computer once instead:

### With a computer

On the TV: **Settings → Device Preferences → About → Build** (press OK 7 times) to turn on Developer options,
then **Developer options → USB debugging / Wireless debugging → On**. On a computer with
[platform-tools](https://developer.android.com/tools/releases/platform-tools):

```bash
adb connect <TV-IP>:<port>          # or: adb pair <TV-IP>:<pair-port> for wireless debugging
adb shell pm grant com.liquidtv.launcher android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.liquidtv.launcher SYSTEM_ALERT_WINDOW allow
adb shell appops set com.liquidtv.launcher WRITE_SETTINGS allow
adb shell settings put secure enabled_accessibility_services com.liquidtv.launcher/com.liquidtv.launcher.RemoteButtonService
adb shell settings put secure accessibility_enabled 1
adb shell cmd notification allow_listener com.liquidtv.launcher/com.liquidtv.launcher.MediaWatchService
```

Then restart LiquidTV (press HOME). With `WRITE_SECURE_SETTINGS` it keeps the remote helper and the
"what's playing" listener switched on by itself after updates and reboots.

**Ad blocking** is off until you choose it: open **Status → Ad blocking** in LiquidTV and pick *Standard* (HaGeZi Pro++, recommended),
*Strict* (HaGeZi Ultimate) or *AdGuard*.

**Gemini assistant:** open Gemini on the top bar and add your own key with the 🔑 Key button
(free key from [Google AI Studio](https://aistudio.google.com/apikey)). No key ships with the app;
yours is stored encrypted on the TV (Android Keystore).

## What leaves the TV

LiquidTV has no server of its own and collects nothing. It does ask other services, and they see what they are asked:

- **Google Gemini**, only with your key: your questions and the last few answers, your city, the names of your apps, your
  subscriptions, watchlist and viewing taste, the facts you let it remember, and Jarvis & Friday's notes on how the TV is doing.
  With a free key, Google may use this to improve its products and
  [people may read it](https://ai.google.dev/gemini-api/terms), so tell it nothing private.
- **Voice**: the TV's own speech service (usually Google's) turns speech into text.
- **Weather**: Open-Meteo gets the TV's location rounded to about 10 km. Without a location, ipwho.is or wttr.in go by your
  internet address.
- **Shows, pictures and answers**: JustWatch, TVMaze, iTunes, Wikipedia, YouTube, Google News, DuckDuckGo and Brave get the
  titles or questions that are looked up; channel logos come from the channels' own sites.
- **Ad blocking**, when it is on: ControlD or AdGuard sees the names of the sites the whole TV opens.

## Jarvis & Friday: rules and stuck apps

- **Your rules:** press the mic and say what you want in Hindi or Hinglish (with a Gemini key other wordings
  work too): quieter after 10 at night, a reminder every morning, switch off or open an app at a set time. "मेरे नियम बताओ" lists them, and
  **Status → Jarvis & Friday** shows them.
- **Stuck apps:** when an app hangs while loading, a small card asks whether to restart it. Android 14 doesn't let one
  app close another, so on your yes LiquidTV opens that app's page in the TV's Settings, presses **Force stop** through
  the remote helper and opens the app again. It never does this without asking, and stops if you press a key.
- Without a Gemini key both keep working with their built-in rules.

## Notes

- Picture/sound modes and the Inputs panel use TV-maker settings; on other TV brands some of these may do nothing.
- LiquidTV leaves the TV's own system updates alone. Up to 1.7.8 it switched them off once it had full control; updating to
  1.7.9 switches them on again, once. To keep them off, use **Developer options → Automatic system updates**.
- Signed with a development (debug) certificate. Updating keeps your settings; a reinstall resets them.
- `tools/tvpicture` is an optional computer-side tool to read and tune the picture over ADB (see its README).

## Build

JDK 17, the Android SDK and Gradle 8.9: `gradle assembleRelease`, output in
`app/build/outputs/apk/release/`.
