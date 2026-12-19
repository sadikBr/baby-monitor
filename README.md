# 🌙 BabyCam

Turn a spare Android phone (e.g. Galaxy A72) into a baby monitor you can watch **from anywhere**,
privately, with no cloud and no subscription.

- 📹 Live video (with night boost + flashlight) and 🔈 live sound
- 🎙️ Hold-to-talk through the camera phone's speaker
- 🎶 Calming sounds (white/pink/brown noise, ocean, rain, heartbeat, lullabies) + your own music, with a sleep timer
- 😭 **Smart crying detection** with an on-phone AI sound model (YAMNet): tells crying apart from babbling, laughing, talking, music and white noise
- 😴 **Sleep tracking**: asleep / drifting off / awake & quiet / awake & moving, from movement in the cot area plus eye detection (ML Kit), with a 12-hour sleep timeline
- 🔔 Alerts on your phone (via the free **ntfy** app) for crying, waking up, "phone unplugged", "low battery" and "too hot"
- 🔒 8-digit PIN; reachable from outside your home only through your private Tailscale network

## How it works

```
 Camera phone (A72)                         Your phone (anywhere)
 ┌──────────────────────┐   Tailscale VPN   ┌─────────────────────────┐
 │ BabyCam app          │◄─────────────────►│ BabyCam Viewer app      │
 │  camera + mic        │  (private, end-   │  or any web browser     │
 │  web server :8080    │   to-end encrypted)│                         │
 └─────────┬────────────┘                   └─────────────────────────┘
           │ noise alert text only
           ▼
        ntfy.sh  ──────────────► ntfy app notification
```

Video and sound go **directly** between your two phones over Tailscale. The only thing that leaves
your devices is the short alert text sent to ntfy (e.g. "Baby room is noisy").

## 1. Get the app

Every push to this repo builds the app automatically (GitHub → **Actions** tab).
When it's green, open **Releases** (right side of the repo page) on the phone, download
**BabyCam.apk**, open it and allow *Install unknown apps* for your browser.

Install it on:
- the **camera phone** (A72), and
- **your own phone** if it's Android, which gives you the *BabyCam Viewer* app with talk-back.
  On an iPhone, use Safari (everything except talk-back works).

The app adds two icons: **BabyCam Camera** (use it on the A72) and **BabyCam Viewer** (use it on your phone).

## 2. Set up Tailscale (to watch from anywhere)

1. Install **Tailscale** from the Play Store / App Store on **both** phones.
2. Sign in with the **same account** on both and connect.
3. On the camera phone: Tailscale → settings → turn on **Always-on VPN** if offered, and
   Android Settings → Connections → More connection settings → VPN → Tailscale ⚙ → *Always-on VPN*.

## 3. Start the camera (A72)

1. Open **BabyCam Camera** → **Start camera** → allow Camera, Microphone and Notifications.
2. Tap **Allow BabyCam to run in the background**.
3. Note the **Anywhere (Tailscale)** address (`http://100.x.y.z:8080`) and the **PIN**.
4. Samsung battery settings:
   - Settings → Battery → Background usage limits → **Never sleeping apps** → add BabyCam (and Tailscale).
   - Settings → Battery → More battery settings → **Protect battery** → ON (charges to 85% only, which is important for 24/7 charging).
5. Optional: pin the app so nobody can leave it: Settings → Security and privacy → More security settings → **Pin windows**.
6. Place the phone 1–2 m from the cot, cable out of reach. You can switch the screen off.

## 4. Watch from your phone

- **Android:** open **BabyCam Viewer**, enter the Tailscale address and the PIN.
- **iPhone / any browser:** open `http://100.x.y.z:8080/?k=YOURPIN` (with Tailscale connected).
  Tip: on the camera phone, *Copy viewer link* copies this link.

Tap **Listen** for sound (it keeps playing in the background on most phones), **hold** the mic
button to talk, and use **Night** in a dark room (a dim night light helps a lot: phones have no infrared light).

## 5. Cry alerts

1. Install **ntfy** (Play Store / App Store) on your phone.
2. Tap **+**, enter the topic shown in the app (looks like `babycam-xxxxxxxxxxxxxxxx`), subscribe.
3. In BabyCam, tap **Send test alert**.

Adjust **Sensitivity** in the viewer if you get too many or too few alerts. Steady sounds such
as a fan or the white noise BabyCam plays are learned as background and don't trigger alerts.

## How crying and sleep are detected

Everything runs on the camera phone; no audio or video leaves your home.

- **Sound:** twice a second, the last second of audio goes through Google's YAMNet model
  (bundled in the app, Apache-2.0), which recognises 521 kinds of sound, including
  *Baby cry*, *Whimper*, *Babbling*, *Baby laughter*, *Speech* and *Music*. Crying = cry sounds
  in at least 3 of the last 6 checks. "Cry sensitivity" changes how sure the model must be.
- **Movement:** the cot area (draw it in **Sleep → Draw cot area**) is compared frame to frame,
  ignoring sensor noise and overall brightness changes.
- **Eyes:** when a face is visible, ML Kit estimates whether the eyes are open. This needs some
  light; in a pitch-dark room it reports "Face not visible".
- **Sleep:** like a sleep tracker, the baby counts as asleep after a few minutes (3, 5 or 10, your
  choice) without real movement, baby sounds or open eyes. Short twitches don't count as waking.
  "Woke up" means awake for at least 30 s after being asleep.

This is best-effort and not a medical device: always use your own judgement.

## Privacy & security notes

- Keep this repository **private**. It contains the app's signing key, so each build can install over the last one.
- Anyone on your home Wi-Fi who knows the PIN can open the camera. Tap *Make a new PIN* any time.
- After 10 wrong PINs, the address is blocked for 10 minutes.
- The ntfy topic works like a password for alerts. Keep it long and random (the default is).

## Build locally (optional)

Android SDK 34 + JDK 17, then `gradle assembleRelease` → `app/build/outputs/apk/release/app-release.apk`.
