# Who owns what

| Part | Owner | Licence |
|---|---|---|
| The app up to 0.6.2 ([channelramble/multiAPPaudio](https://github.com/channelramble/multiAPPaudio)) | channelramble | **None given** (checked 2026-12-26), so all rights reserved |
| Changes since 0.6.2 | Tom Bell | Not chosen yet |
| Icons listed below | Google / The Android Open Source Project | [Apache 2.0](licenses/Apache-2.0.txt) |
| Gradle wrapper | The Gradle authors | [Apache 2.0](licenses/Apache-2.0.txt) |

The app itself includes no libraries. JUnit is used by the tests only.

## Icons

From Android's SystemUI (`frameworks/base/packages/SystemUI/res/drawable`), renamed, with size and
colour attributes changed: `ic_alarm`, `ic_alarm_off`, `ic_note`, `ic_note_off`, `ic_note_bt`,
`ic_note_bt_off`, `ic_phone_ring`, `ic_phone_ring_off`, `ic_ring`, `ic_ring_off`.

From Google's [Material Icons](https://github.com/google/material-design-icons), converted to Android
vector drawables: `ic_apps`, `ic_call`, `ic_tune`, `ic_vibrate`.

The side panel's sizes and moving wave are measured from Android's own and drawn by this app's code.

## What this fork may do

GitHub's terms let users fork a public repository on GitHub, which is how this one is published. The
original has no licence, so they don't clearly allow more than that. Before releasing APKs or
inviting others to reuse the code:

1. **channelramble has to agree**, by adding an open-source licence to the original or by giving written
   permission.
2. **Choose a licence** for the changes that fits the original's.
3. **Give it its own app ID.** It still uses `io.github.channelramble.multiappaudio`, so it can't be
   installed beside the original and looks like it comes from its author. Changing it means
   installing it as a new app and running the setup again.
4. **Try it on another Pixel**, ideally a smaller one on Android 14 to 16.

This app is not made or endorsed by Google. Android and Pixel are trademarks of Google LLC.
