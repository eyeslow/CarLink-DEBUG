# Reglink head units: steering-wheel buttons

Reglink stereos (the MTK6580 `CMENZX80-U1`, and other units running the same
`com.reglink.services` app) do not deliver their steering-wheel and panel buttons as Android key
events. They send proprietary Reglink key codes inside `com.reglink.services`, which dispatches
them to registered key clients. CarLink registers as one while a projection session runs and turns
each code the driver has mapped to an action into the standard keys CarPlay and Android Auto
already handle. The mapping is the driver's (Settings › Car › Steering-wheel buttons, Reglink
buttons tab, see [Changing the mapping](#changing-the-mapping)); the built-in defaults are the
projection keys below.

The OTA image this was researched from is `CMENZX80-U1_R8010_S2.02` (Android 8.1, MT6580,
`k80_bsp`). The decompiled sources used for the analysis were not committed.

## Detection

`ReglinkHeadUnit.present(context)` checks for the system package `com.reglink.services`. The same
check names "Reglink" in Diagnostics (`detect/HostFacts.kt`). No setting is needed; the adapter
is inactive on every other device.

## How the keys arrive

```
steering wheel / panel
        │ MCU key lines or CAN box
        ▼
com.reglink.services KeyService          (system app, com.reglink.action.DroidCarService)
        │ dispatchKey(): model service → hook → focus client → background clients → GenericKeyHandler
        ▼
CarLink ReglinkHeadUnit                   (background IKeyCallback, only while a session runs)
```

`DroidCarService` is exported with no permission. CarLink binds to it, calls
`IDroidService.getService("Key")`, then `IKeyService.registerCallback(...)` and
`IKeyClient.enableBackground(true)`. The binder layout used (no AIDL classes are needed):

| Call | Descriptor | Transaction |
|---|---|---:|
| `getService("Key")` | `com.reglink.services.IDroidService` | 2 |
| `registerCallback` | `com.reglink.services.IKeyService` | 5 |
| `unregisterCallback` | `com.reglink.services.IKeyService` | 6 |
| `setId` | `com.reglink.services.IKeyClient` | 1 |
| `enableBackground` | `com.reglink.services.IKeyClient` | 4 |
| `keyCallback` | `com.reglink.services.IKeyCallback` | 1 |

`com.reglink.parcel.KeyEvent` is written to the parcel as `code:int`, `action:byte`,
`timestamp:long`, `handleCount:int`, `from:byte`, `holdTime:int`, `modelKey:int`, `stringKey`.

Actions: down `1`, up `3`, hold `5`. A short press has `holdTime == 0`. Next/Previous holds seek;
other long presses are left to the stereo's own handling (mute).

## What CarLink does with them

Each action can be assigned to any Reglink button (see below). The defaults and what each action
does:

| Action | Default Reglink code | CarPlay | Android Auto |
|---|---:|---|---|
| Previous | 65 | `CarPlayMediaButton.PREVIOUS`; held: `REWIND` | `KEYCODE_MEDIA_PREVIOUS`; held: `KEYCODE_MEDIA_REWIND` |
| Next | 66 | `CarPlayMediaButton.NEXT`; held: `FAST_FORWARD` | `KEYCODE_MEDIA_NEXT`; held: `KEYCODE_MEDIA_FAST_FORWARD` |
| Play | 69 | `CarPlayMediaButton.PLAY` | `KEYCODE_MEDIA_PLAY` |
| Pause | 70 | `CarPlayMediaButton.PAUSE` | `KEYCODE_MEDIA_PAUSE` |
| Play / Pause | 72 | `CarPlayMediaButton.PLAY_PAUSE` | `KEYCODE_MEDIA_PLAY_PAUSE` |
| Voice assistant | 21 | `CarPlayHostIntegration.requestSiri()` on a single press | `COMMAND_VOICE` (Assistant) |
| Answer call | 22 | with a call: `CarPlayHostIntegration.answerCall()`; without one: the iPhone's recent calls (`requestUI mobilephone-recents://`) | `KEYCODE_CALL` |
| Hang up | 23 | `CarPlayHostIntegration.endCall()` | `KEYCODE_ENDCALL` |
| Left (knob turns left) | — | knob HID `wheel = -1` | `KEYCODE_SOFT_LEFT` |
| Right (knob turns right) | — | knob HID `wheel = +1` | `KEYCODE_SOFT_RIGHT` |
| Up | — | knob HID `wheel = -1` | `KEYCODE_DPAD_UP` |
| Down | — | knob HID `wheel = +1` | `KEYCODE_DPAD_DOWN` |
| Select / OK | — | knob HID `select` down/up | `KEYCODE_DPAD_CENTER` |
| Back | — | knob HID `back` down/up | `KEYCODE_BACK` |
| Home | — | `CarPlayHostIntegration.requestCarPlayHome()` | `KEYCODE_HOME` |
| CarLink controls | — | broadcast `com.carlink.app.action.SWITCHER_CONTROLS_KEY` (opens/closes the floating panel) | same |

Voice is a plain single press: Siri on CarPlay, the Assistant on Android Auto. There are no hold or
double-press voice gestures. Navigation actions go through CarPlay's knob HID device
(`CarPlayHostIntegration.requestKnob`, the same reports CarPlay's own remote keys send).

By default only the eight projection keys above are mapped. Mode (18), volume (16/17), power,
Source and the stereo's own keys are not mapped or consumed: CarLink's key callback returns
unhandled, so the Reglink head unit keeps its own behavior, including the stock mute on a hold.

## Changing the mapping

On a Reglink head unit Settings › Car › Steering-wheel buttons opens one sheet with two tabs;
other head units see the same sheet without tabs. The **Reglink buttons** tab (the default on
Reglink) lists every action with its current Reglink code, a **Learn** button, **Leave to the
stereo** inside the Learn panel, and **Restore defaults** at the bottom. The **Android keys** tab is
the ordinary steering-wheel sheet: the Android key-event map of a rotary knob, a USB or Bluetooth
remote or a stereo's key broadcasts (`UnifiedSettings.wheelKeys`). Reglink's own codes never arrive
as Android key events, so its buttons are mapped on the Reglink buttons tab.

- **Learn** binds `com.reglink.services` itself as a short-lived key client, so it works with no
  projection session. The first button pressed (steering wheel or panel) becomes that action's
  code; a code belongs to one action, so learning a used code moves it off the other action.
  On a Raise Mazda CAN adapter Learn also registers the CANBox callback, so the voice byte (`0x08`,
  which the script drops) and the phone aliases are learnable too. Learning while a projection is
  running also triggers the live action on that session.
- **Leave to the stereo** removes the action's assignment: pressing that button does nothing in
  CarLink and the head unit's own script handles it again.
- Any code the key service reports can be assigned, including volume (16/17) and Mode (18).
  Once assigned, CarLink consumes that press for the action; Mode is therefore left to the stereo
  only while it stays unmapped.
- The map is stored in `UnifiedSettings.reglinkKeys` (`carlink_unified` preference `reglink_keys`,
  `ACTION=code` entries). Absent (never edited) means the built-in defaults; after the first edit
  the whole map is stored, so an action absent from it is deliberately unassigned. The map is read
  when a session starts, so changes apply from the next connection.
- The table above is built on the same `WheelAction` vocabulary as the generic steering-wheel
  screen, so the labels and the engine deliveries stay in one place.

A Next/Previous hold of 600 ms or more is a seek: CarPlay gets a held `FAST_FORWARD`/`REWIND` media
HID key and the session declares the seek keys; Android Auto gets
`KEYCODE_MEDIA_FAST_FORWARD`/`KEYCODE_MEDIA_REWIND` down/up. A short press still changes one track
(Android Auto's down is deferred to the release so a long press never also skips).

Volume belongs to the stereo while codes 16/17 are unassigned (the default), and CarLink extends
the hold. The box sends the press frame, **one** repeat frame about a second later and then
nothing until the release, and the stock script turns each frame into one normal step (so a
five-second hold moved the volume twice). CarLink leaves codes 16/17 unconsumed, watches the same
raw `0x14`/`0x15` frames, and while the button is held presses the stereo's own 16/17 key through
`IKeyService` again (first after 500 ms, then every 180 ms) until the `0x00` release. Every step is
still the stereo's own: its overlay, step size and audio policy stay in charge. A lost release ends
the repeat after 10 s. If the driver maps code 16 or 17 to an action, CarLink consumes that press
and the hold repeat does not run for it.

The raw volume frames are used only for timing. CarLink does not consume the key the script
already sends, and the box's own repeat frame neither restarts the hold nor adds a second step of
its own.

## Raw CANBox frames: voice, phone and volume

The Raise Mazda script handles most key bytes itself, but drops the steering-wheel voice byte.
CarLink therefore registers a second, read-only `ICANBoxService` callback while a session runs.
For data type `0x12`:

| First data byte | Meaning | Action |
|---:|---|---|
| `0x08` | steering-wheel voice, dropped by `raise_mazda` | Reglink code 21: whatever action the driver mapped there (voice by default: single press, Siri or Assistant) |
| `0x00` | any wheel button released | ends the volume repeat |
| `0x14`, `0x15` | volume up/down, already stepped by the script | timing only while 16/17 are unassigned: a held key is pressed again every 180 ms until `0x00` |
| `0x30`, `0x17` | Phone (this unit sends `0x30`; scripts also map `0x17`) | answer, or the iPhone's recent calls when there is no call |
| `0x31`, `0x18` | Hang up (this unit sends `0x31`; scripts also map `0x18`) | hang up |

Phone and voice presses are deduplicated per press (`ReglinkPressDedup`): if the script already
produced the same internal key, the raw frame does nothing; if the raw path acted first, the
script's DOWN, HOLD and UP for that press are consumed (the UP too, so an action delivered on
release never fires twice). The raw `0x00` release and the script's UP end the press, so a quick
second press is not swallowed; the 500 ms window only covers the other path's events trailing the
delivered press. The raw bytes resolve to their Reglink codes and then through the driver's map, so
remapping code 21, 22 or 23 also changes what the raw voice or phone byte does. Other raw bytes are
left to the script.

The voice button is a single press: Siri on CarPlay, the Assistant on Android Auto. There is no
hold or double-press voice gesture (`requestUI nowplaying://` is no longer used). The commands go
through DiPlay's `CarPlayHostIntegration` (`docs/VENDOR_CHANGES.md`).

The accept key follows the call state DiPlay already follows from iAP2 `CallStateUpdate`
(`CarPlayHostIntegration.callActive()`): with a ringing, dialing or connected call it answers as
before; with no call at all it opens the iPhone's recent calls in CarPlay
(`requestUI mobilephone-recents://`). The two raw phone aliases and the script's internal 22/23 key
share that decision, and the hang-up key is unchanged.

Codes not in the driver's map are left to the stereo. By default that is volume (16/17), Mode (18),
power (15), Source (19), Mute (20), Navi (24), Music (25), Video (26), Radio (28), EQ (31), Settings
(33), Car (40), Apps (41), AC (42), right camera (43), brightness (48/49), the D-pad (60–64), and
the app keys; any of them can be assigned a new action with Learn.

## Red display (Raise Mazda only)

On a Reglink unit whose CANBox is a **Raise Mazda** adapter (`decoder` contains `mazda`, or the
known `CMENZX80` unit, **and** box type `raise`) CarLink also drives the red dot-matrix display.
The protocol and the marquee were proven on the car by `ReglinkCanbusTester`
(`docs/small-display-marquee.md` there): packet type `0x07`, a 15-byte payload padded with `0x20`,
a 12-column single-byte panel, one byte per column, no UTF-8 and no hardware scrolling.

`ReglinkDisplay` binds `DroidCarService` with its own write-only connection while CarLink's UI is
in front or a projection session is active, so it never registers a key client outside a session.
It writes through `ICANBoxService.write` (transaction 4) only after checking the decoder and box
type; no other Reglink box receives a display write.

### What it shows, in priority order

| State | Text |
|---|---|
| CarPlay call ringing | `Incoming call from <name / number / private number>` |
| CarPlay call active | `<name / number / private number>` scrolling in 6 columns, `|`, duration fixed in the last 5 (`MM:SS`, `HhMMm` from 100 min) |
| CarPlay call dialing | `Calling <name / number / private number>` |
| Session connecting | `Connecting with <device name>` |
| Session just connected (5 s) | `Connected with <device name>` |
| Connected, media playing | `Title - Artist`, only Title or only Artist |
| Connected, no media / paused | `<device name>` |
| CarLink UI in front (no connection attempt/banner) | `CarLink Home` |

The state text only appears while CarLink is actually in front (its Home or a projection screen
is the resumed activity), and the display must not overwrite the radio frequency while a stereo
app is in front. "CarLink Home" wins over a paused connected session; `Connecting with …` and
the 5-second `Connected with …` banner win over Home while a connection starts there.

Everything longer than its window scrolls as a software marquee: 300 ms per column, width 12
(6 for the call contact), gap 4 spaces. The first window is written immediately and held for
four frames (1200 ms) at the start of every cycle, including the active-call contact; after the
hold, each next window is written every 300 ms, only after the previous write returns. A short
line stays static but is re-asserted every 300 ms, so the stock
script's `WELCOME` rewrite is corrected within about a third of a second. Text is encoded as ASCII with the
tested transliteration (`Ä → AE`, `Ö → OE`, `Ü → UE`, `ä → ae`, `ö → oe`, `ü → ue`, `ß → ss`, `ẞ → SS`, other Latin accents stripped,
unknown glyphs `?`, `\` → `/` because the panel shows `¥`), capped at 512 cells. The display is not
written while the screen is off or CarLink is not in front (Home or projection activity resumed);
when CarLink leaves the front and no session runs, the ticker stops and the stereo's stock script
owns the display again.

Media comes from CarLink's own engines, not from MediaHub: CarPlay's retained iAP2 now-playing
state (`CarPlayHostIntegration.nowPlaying()`), Android Auto's phone metadata forwarded from the
`:aa` process by `AaProtocol.KIND_MEDIA` and held in `ReglinkNowPlaying`. Calls come from
CarPlay's `CarPlayCallState` (`CarPlayHostIntegration.callCard()`). Android Auto calls run over
the stereo's own Bluetooth hands-free link; DiAuto carries no caller or call-duration data, so the
call screens are CarPlay-only and Android Auto shows media/device/status instead.

Diagnostics lines start with `Reglink display:` (started, not a Raise Mazda CANBox, write failed,
service lost). Unit tests cover the state priority, text encoding, marquee arithmetic, duration
formatting and payload padding (`ReglinkDisplayModelTest`).

## Headlights / day-night

Reglink's `DisplayController` gets the car's illumination (ILL) state from `ICarService` and
publishes it as the shared variable `day_mode` (`true` = day, `false` = night, i.e. headlights or
parking lights on). It also sends `AUTONAVI_STANDARD_BROADCAST_RECV` with `KEY_TYPE=10017` and
`EXTRA_HEADLIGHT_STATE` (1 day, 0 night) on every lamp change. The stereo's own launcher, settings
and CarPlay app follow it.

CarLink reads `day_mode` from the exported provider
`content://com.reglink.services.provider.sharedvar` at start-up and follows the AutoNavi broadcast
after that (`connection/ReglinkLights`):

* main process: `HeadUnitSignals` publishes it to CarPlay's `stereoNight` and to CarLink's own
  Automatic theme (`CarLinkCore.stereoNight`, used by `CarLinkTheme` when the driver chose
  "Follow system");
* `:aa` process: `HostIntegration.carSignalNight`, which DiAuto's CAR_SIGNAL night mode reads, and
  an `ACTION_REQUEST_NIGHT_MODE_UPDATE` so a running session switches immediately.

This applies only to CarLink's Automatic day/night; a manual Day or Night choice still wins.
`docs/VENDOR_CHANGES.md` records the small DiAuto hook.

## Engine delivery

* **CarPlay.** `CarPlayHostIntegration` has three small `// CarLink` wrappers over the running
  session's `CarPlayController`: `sendMediaButton(action)`, `answerCall()` and `endCall()`. They
  send one CarPlay media HID press and the telephony hook switch/drop. This works even when the
  CarPlay window is not in front and does not depend on BYD's call card. Voice uses the existing
  `requestSiri()` wrapper.
* **Android Auto.** The main process sends `AaProtocol.COMMAND_KEY` (explicit broadcast) with the
  Android key code and press/release; `AaCommandReceiver` in `:aa` hands it to
  `CommManager.send(keyCode, down)`. Key commands are handled at once in `onReceive`, not on the
  session command queue a USB start can block. Voice uses the existing `COMMAND_VOICE`.

## Testing

The firmware's `KeyService.dump` fires keys by name, which tests the integration without the car:

```sh
adb shell dumpsys reglink.droid Key Key_Next
adb shell dumpsys reglink.droid Key Key_Prev
adb shell dumpsys reglink.droid Key Key_Play
adb shell dumpsys reglink.droid Key Key_Phone
adb shell dumpsys reglink.droid Key Key_Phone_Hangup
# press and release separately
adb shell dumpsys reglink.droid Key Key_Next 1
adb shell dumpsys reglink.droid Key Key_Next 0
```

The dump fires with `from=3` (panel), enough for the callback and engine paths. It does not test the
physical ADC/CAN learning; that is Settings › Car › Steering-wheel buttons on the stereo.

## Files

* `carlink-core/.../connection/ReglinkHeadUnit.kt` — binder client, key routing
* `carlink-core/.../connection/ReglinkKeys.kt` — code → `WheelAction` resolution (unit tested)
* `carlink-core/.../connection/ReglinkPressDedup.kt` — one press reported by the script and raw CAN (unit tested)
* `carlink-core/.../connection/ReglinkKeyClient.kt` — the Reglink binder wire shared by session and Learn
* `carlink-core/.../connection/ReglinkKeyLearning.kt` — the short-lived Learn listener
* `carlink-core/.../settings/ReglinkKeyMap.kt` — the driver's Reglink map (unit tested)
* `carlink-core/.../connection/ReglinkCanKeys.kt` — raw `0x12` voice/phone/volume bytes (unit tested)
* `carlink-core/.../connection/ReglinkVolumeHold.kt` — a held volume key's state (unit tested)
* `carlink-core/.../connection/ReglinkDisplay.kt` — Raise Mazda red-display binding and ticker
* `carlink-core/.../connection/ReglinkDisplayModel.kt` — display states, ASCII encoding, marquee, call split (unit tested)
* `carlink-core/.../connection/ReglinkNowPlaying.kt` — Android Auto now-playing holder filled by `AndroidAutoAdapter`
* `carlink-core/.../connection/ReglinkLights.kt` — `day_mode`/headlight reader (unit tested)
* `carlink-core/.../connection/DeviceEnvironment.kt` — engages it with a session
* `carlink-core/.../connection/aa/AaProtocol.kt`, `AaCommandReceiver.kt` — the `:aa` key command
* `vendor/diplay/.../CarPlayHostIntegration.kt` — the CarPlay wrappers, including `nowPlaying()` and `callCard()` (`docs/VENDOR_CHANGES.md`)

## Limits

Static analysis only; the adapter has not been tested on this Reglink unit. A normal app's bind to
the exported system service should work, but if the firmware's SELinux policy refuses it, the same
component works when CarLink is installed as a system/privileged app. Next/Previous holds seek, the
voice button is a plain single press (Siri or the Assistant), the phone key opens recents or
answers, and volume, power and the Mode key stay with the stereo by default; buttons mapped in
Settings › Car › Steering-wheel buttons (Reglink buttons tab) can be any action. Learning with no
projection session, the volume repeat's speed and the recents deep link all need one on-car
check. The red display's write path (a second CANBox
binder without a CANBox callback registration), the 300 ms scroll cadence with its 1200 ms start
hold, the
`Connected with …` banner, the active-call split and the AA metadata broadcast all need an on-car
check on the CMENZX80 unit.
