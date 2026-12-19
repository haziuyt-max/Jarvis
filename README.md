# J.A.R.V.I.S. for Android (by SolveLab)

A voice-controlled AI agent for your Android phone. You say **"Jarvis"** and give a command in English or Roman Urdu. Jarvis then works out what to do with Google Gemini, controls your phone step by step and answers you by voice.

## What it can do
- Open any app; tap, type and scroll inside apps (it reads your screen to decide what to tap)
- Go back, go home, open recent apps, notifications or quick settings, take a screenshot, lock the screen
- Call contacts and send WhatsApp messages or SMS (by default it asks you before sending)
- Set alarms and timers, turn the torch on or off, control volume and music (play, pause, next)
- Search Google or YouTube, open Settings pages (Wi-Fi, Bluetooth, battery…)
- Read out what's on your screen, answer questions, chat, and remember the recent conversation

**What it can't do (Android blocks these):** unlock a PIN-locked phone, use some banking or secure screens, or enter passwords, OTPs or payments. Jarvis will always ask you to do those yourself.

---

## Step 1: Get a free Gemini API key
1. Go to **aistudio.google.com** and sign in with Google.
2. Click **Get API key → Create API key** and copy it.
3. Don't share it with anyone or paste it in chats. You'll paste it only inside the Jarvis app.

## Step 2: Build the APK (pick ONE way)

### Way A: No computer needed (GitHub builds it for you)
1. Create a free account at **github.com** (you can do this on your phone).
2. Create a **new repository** called `jarvis`. Set it to **Private**.
3. Upload all the files from this project, keeping the folders the same. The easiest way is from a computer browser: open the repo, choose **Add file → Upload files**, and drag in the whole unzipped `Jarvis` folder's contents. The `.github` folder must be included. If it gets skipped (some computers hide folders that start with a dot), choose **Add file → Create new file**, name it `.github/workflows/build-apk.yml`, and paste in the contents of that file from this project.
4. Open the **Actions** tab. A build called "Build Jarvis APK" starts automatically (about 5–8 minutes).
5. When it shows a green tick, open **Releases** on the repo's main page and download **Jarvis.apk** on your phone.

### Way B: Android Studio (laptop or PC)
1. Install **Android Studio** (free) from developer.android.com/studio.
2. Unzip this project and choose **File → Open** on the `Jarvis` folder. Wait for Gradle sync to finish.
3. Connect your phone with USB debugging on, then press **▶ Run**. Or use **Build → Build APK(s)** and copy the APK to your phone.

## Step 3: Install and set up on your phone
1. Open **Jarvis.apk**. Android will ask you to allow "Install unknown apps" for your browser or file manager. Allow it, then install.
   (Play Protect may warn because the app isn't from the Play Store. That's normal for your own app: choose "Install anyway".)
2. Open **Jarvis** and do the setup steps in order:
   - **1. Allow permissions**: microphone, contacts, calls, notifications.
   - **2. Turn on phone control**: in Accessibility find **Jarvis phone control** and switch it on. On Android 13 and newer, if it's greyed out, go to *Settings → Apps → Jarvis → ⋮ (top right) → Allow restricted settings*, then try again.
   - **3. Download the wake word** (40 MB, one time only).
   - **4. Battery**: set Jarvis battery usage to **Unrestricted** so the phone doesn't kill it. This matters a lot on Infinix, Tecno, Xiaomi, Oppo, Vivo and Samsung.
3. In **Settings**, paste your Gemini API key, enter your name, and tap **Save settings**.
4. Tap **Start Jarvis**. You'll see a "Jarvis is online" notification.

## Step 4: Talk to it
Say **"Jarvis"**, wait for the beep, then speak. For example:
- "Open YouTube and play Atif Aslam songs"
- "WhatsApp Ali that I'm on my way"
- "Call Ammi"
- "Torch on" / "Volume 30 percent" / "Next song"
- "Set an alarm for 6:30 am"
- "What's on my screen?" / "Read my latest notification"
- "Open Settings and turn on Bluetooth"

You can also tap **Talk** in the notification, or type a command in the app to test.

## Tips and troubleshooting
- **It doesn't hear "Jarvis"**: say it clearly and a bit slowly, in a quiet room. The notification's **Talk** button always works.
- **It mishears your command**: change the language in Settings to `en-US`, `en-GB` or `ur-PK` (Urdu).
- **"Gemini error 404"** (model not found): in Settings, set the model to a current one, for example `gemini-flash-latest`.
- **"Gemini error 429"**: you've hit the free limit. Wait a minute or check your quota in AI Studio.
- **Can't tap inside apps**: phone control (Accessibility) is off. Android sometimes turns it off after an update.
- Listening for the wake word uses some battery. Turn off the wake word in Settings if you want, and use the **Talk** button instead.

## How it works (for developers)
- `WakeWord.kt`: offline "Jarvis" detection with Vosk
- `JarvisService.kt`: always-on service: listens, runs the agent loop, speaks replies
- `Brain.kt`: Gemini API calls; replies come back as JSON `{say, actions[], done, listen}`
- `Actions.kt`: runs each action (apps, calls, WhatsApp, torch, volume, alarms…)
- `JarvisAccessibility.kt`: reads the screen and taps, types, scrolls and does global actions
- `MainActivity.kt`: setup and settings screen
