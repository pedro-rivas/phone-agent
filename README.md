# Phone Agent

An Android app that uses Claude to operate your phone. You type or say what you want ("turn on dark
mode", "set a timer for 10 minutes", "abre YouTube y busca…"), and an agent reads the screen through
an accessibility service and taps, types and scrolls until the task is done.

Built for personal use and sideloading. It is not on the Play Store.

<p align="center">
  <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/demo.gif" width="300" alt="Demo: from the home screen, the bubble opens a task box; Claude turns on dark mode in Settings, says it out loud, and the run shows up in the history with its cost">
</p>

<p align="center"><em>"Turn on dark mode and tell me out loud when it is done", from the floating bubble (1.5× speed).
<a href="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/demo.mp4">Full-speed MP4</a></em></p>

| Ask from anywhere | Claude at work | Done |
|:---:|:---:|:---:|
| <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/bubble-panel.png" width="240" alt="The bubble's task box over the home screen"> | <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/working.png" width="240" alt="A glowing frame and live step card while Claude sets a timer"> | <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/done.png" width="240" alt="Dark theme switched on with a Done card"> |
| **Home** | **Run history** | **Steps, tokens and cost** |
| <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/home.png" width="240" alt="Phone Agent's home screen"> | <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/history.png" width="240" alt="Recent runs with steps, tokens and cost"> | <img src="https://raw.githubusercontent.com/pedro-rivas/phone-agent/assets/media/run-details.png" width="240" alt="A run's cost breakdown, steps, Claude's notes and what it said out loud"> |

## What it does

- **Runs tasks from anywhere.** A floating bubble opens a task box over any app. To hide the bubble,
  drag it onto the ✕ at the bottom of the screen. Opening the app brings it back.
- **Shows when it's working.** A glowing frame surrounds the screen while the agent acts, and your
  touches are blocked so you can't tap something by accident. You can stop the task or take over at
  any time.
- **Asks before risky actions.** Sending messages, paying or buying, deleting, and installing apps
  need your approval. Likes, subscribes, comments and replies that the task asked for go ahead
  without asking (you can turn this off in settings).
- **Voice in and out.**
  - Speak your task in English or Spanish: a 🌐 chip switches between Auto, Español and English.
  - When the task says "tell me…" or "avísame…", the agent answers out loud with the phone's
    text-to-speech.
- **Keeps a history of runs.** For each of the last 50 tasks you can see:
  - Claude's messages, each step it took, and your approvals and answers.
  - The tokens used and an estimated cost.

## How it works

```
 your task ──▶ AgentLoop ──▶ Claude (Anthropic Java SDK, tool use)
                  ▲                     │ tool calls
                  │ screen as text      ▼
          A11yDeviceController ◀── AgentTools ──▶ overlay: confirm / ask / speak
          (AccessibilityService)
```

- **`service/AgentAccessibilityService`** is the long-lived component. It owns the overlay and runs
  tasks.
- **`device/`** turns the accessibility tree into a compact text snapshot that Claude can read, and
  performs gestures.
- **`agent/`** holds the tool loop, the tool definitions and the system prompt. The tools are
  `open_app`, `list_apps`, `tap`, `long_press`, `type_text`, `set_value`, `scroll`, `swipe`,
  `tap_xy`, `press_key`, `wait`, `read_screen`, `take_screenshot`, `ask_user`, `speak`,
  `confirm_action` and `done`.
- **`overlay/`** draws the bubble, the task panel, the frame and the dialogs.
- **`ui/`** is the Compose app: setup, settings, and run history.
- **`data/`** stores settings, the run history (`runs.json`) and the cost estimates.

The default model is **Claude Haiku 5.5** with **high** effort. You can change both in the app.

## Requirements

- Android 11 (API 30) or newer. Built against API 37, targets API 36.
- JDK 17 and the Android SDK.
- An Anthropic API key.

## Build and install

```bash
./gradlew assembleDebug        # or assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Release builds are signed with the debug key so you can sideload them. On a phone with a work
profile or several users, add `--user 0` to `adb install`.

## Set up on the phone

1. Open **Phone Agent** and paste your Anthropic API key. It is stored only on the device.
2. Turn on the accessibility service. Because the app is sideloaded, Android first asks you to allow
   restricted settings: the app opens **App info**, where you tap ⋮ › *Allow restricted settings*,
   and then takes you to its accessibility page.
3. Allow microphone access the first time you tap the mic. The bubble and the frame are
   accessibility overlays, so the app doesn't need the "display over other apps" permission.

For development, debug builds can read the key from `local.properties` (never committed):

```properties
anthropic.apiKey=sk-ant-...
```

## Tests and eval

```bash
./gradlew testDebugUnitTest
```

`eval/` contains an accuracy eval of 41 real tasks: settings, Clock, Contacts, Chrome, YouTube and
more. It runs them on an emulator and checks the device's actual state afterwards, not what the agent
says it did. See [eval/README.md](eval/README.md).

## Privacy and cost

- **Data:** screen contents and screenshots are sent to the Anthropic API while a task runs. Nothing
  else leaves the phone.
- **Cost:** shown in the app as an estimate from Anthropic's published prices. Your Anthropic bill
  is the real number.
