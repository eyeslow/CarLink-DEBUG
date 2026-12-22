# SWC_ILL_FMfinal branch notes

This branch adds working steering-wheel controls and the red dot-matrix display for Reglink
stereos, and the CarPlay/Android Auto hooks those features need. On `ReglinkCustomSWC` (based on
this branch) the Reglink button mapping is the driver's own: Settings › Car › Steering-wheel
buttons (Reglink buttons tab) lets any steering-wheel or panel button be learned for any action (see
[REGLINK_SWC.md](REGLINK_SWC.md)).
Other head units keep their existing behaviour; every new path is gated to the Reglink unit or to a
running projection session.

The detailed implementation reference is [REGLINK_SWC.md](REGLINK_SWC.md). The engine-side hooks
are listed in [VENDOR_CHANGES.md](VENDOR_CHANGES.md).

## Tested unit

The Reglink behaviour is built for head units such as `CMENZX80-U1_R8010_S1.90` (MTK6580) with a
Raise Mazda CAN adapter. The adapter sends proprietary `com.reglink.parcel.KeyEvent` key events
and raw CANBox frames; the stereo's own firmware handles power, source, mute, navigation, app keys
and audio policy.

## Steering-wheel controls

The mapping is configurable (Settings › Car › Steering-wheel buttons, Reglink buttons tab): one row
per action, Learn (binds the Reglink key service itself, so no session is needed), Leave to the
stereo and Restore defaults. The Android keys tab next to it keeps the ordinary Android key-event
mapping (a rotary knob, a remote) available on Reglink head units. The default assignment is the
table's code column; Learn works for any code the key service reports, including volume and Mode.
Changes apply from the next connection.

| Action (default code) | CarPlay | Android Auto |
|---|---|---|
| Volume up / down (not mapped by default) | Held presses keep stepping the stereo's own volume key (first repeat after 500 ms, then every 180 ms) until the release frame. The stereo still controls its overlay and step size. Mapping code 16/17 to an action consumes the press and stops that repeat. | Same |
| Previous (65) / Next (66) | One track on press; hold for rewind / fast-forward | One track on press; hold for rewind / fast-forward |
| Play (69) / Pause (70) / Play-pause (72) | CarPlay media HID keys | Android Auto media keys |
| Voice / Siri (21) | Single press opens Siri | Single press opens the Android Auto Assistant |
| Answer call (22) | With a ringing, dialing or connected call: answer. Without a call: open the iPhone's recent calls (`requestUI mobilephone-recents://`). | `KEYCODE_CALL` |
| Hang up (23) | End the call | `KEYCODE_ENDCALL` |
| Left / Right / Up / Down / Select / Back / Home | CarPlay's knob HID (wheel turns, select/back down-up, Home) | `KEYCODE_SOFT_LEFT`/`SOFT_RIGHT`, `DPAD_*`, `BACK`, `HOME` |
| CarLink controls | Opens/closes CarLink's floating panel (single press) | Same |

By default Mode (code 18) is not intercepted, so the Reglink head unit handles Mode itself again,
including the stock mute on a hold. It can be assigned an action in the Reglink buttons tab;
once mapped, CarLink consumes it.

The raw Raise Mazda frames use data type `0x12`:

- `0x08` is the steering-wheel voice key, which the stock script drops. It resolves to Reglink
  code 21 and follows the driver's map (voice by default: one press opens Siri / the Assistant).
- `0x00` is the release for a held key; it ends the volume repeat.
- `0x14` / `0x15` are volume up/down. While codes 16/17 are unassigned CarLink does not consume
  them; it watches them only to time the hold while the stereo's script performs the normal step.
- `0x30` / `0x31` and `0x17` / `0x18` are both accepted phone answer/hang-up pairs; they resolve
  to codes 22/23 and follow the driver's map.
- Voice and phone presses are deduplicated per press between the script's internal key and the raw
  frame, so the two paths never act twice. The raw `0x00` release ends a raw press and the script's
  UP ends a script press, so a quick second press is not swallowed (`ReglinkPressDedup`).

The voice button is a plain single press: Siri on CarPlay, the Assistant on Android Auto. There is
no hold or double-press voice gesture.

## Reglink red dot-matrix display

On a Reglink unit whose CANBox is a Raise Mazda adapter (`decoder` contains `mazda`, or the known
`CMENZX80` unit, and box type `raise`), CarLink drives the red display through the exported
`ICANBoxService` while CarLink is in front or a projection session is active. Other Reglink boxes
and head units receive no display writes.

Display state priority:

| State | Text |
|---|---|
| CarPlay call ringing | `Incoming call from <name / number / private number>` |
| CarPlay call active | Contact/number scrolling in 6 columns, separator, live duration fixed in the last 5 (`MM:SS`, `HhMMm` from 100 min) |
| CarPlay call dialing | `Calling <name / number / private number>` |
| Session connecting | `Connecting with <device name>` |
| Session just connected (5 s) | `Connected with <device name>` |
| Connected, media playing | `Title - Artist` (title only or artist only when one is missing) |
| Connected, no media or paused | `<device name>` |
| CarLink UI in front, no connection attempt/banner | `CarLink Home` |

Long text uses a software marquee at 300 ms per column (12 columns; 6 for an active-call contact),
4 spaces between repeats. The first window is written immediately and held for four frames
(1200 ms) at the start of every cycle, including the active-call contact; after the hold, each next
window is written every 300 ms, only after the previous write returns. Short text stays static
but is re-asserted every 300 ms so the stereo's
`WELCOME` rewrite is corrected. Text is ASCII with the tested transliteration (`Ä → AE`, `Ö → OE`,
`Ü → UE`, `ä → ae`, `ö → oe`, `ü → ue`, `ß → ss`, `ẞ → SS`, other Latin accents stripped, unknown glyphs `?`, `\` → `/`), capped at 512
cells.

Writes stop while the screen is off or CarLink is not in front. When CarLink leaves the front and
no session is running, the ticker stops and the stereo's stock script owns the display again.

Media data comes from CarLink's engines, not from MediaHub:

- CarPlay: retained iAP2 now-playing state via `CarPlayHostIntegration.nowPlaying()`.
- Android Auto: phone metadata forwarded from the `:aa` process by `AaProtocol.KIND_MEDIA` and
  held in `ReglinkNowPlaying`; `AaEngineHooks` deduplicates title/artist/playing changes.
- Calls: CarPlay's `CarPlayCallState` via `CarPlayHostIntegration.callCard()`.

Android Auto calls run over the stereo's own Bluetooth hands-free link. DiAuto does not carry the
caller or call-duration data, so Android Auto shows media, device and connection state instead of
call screens.

## Key files

| Area | Files |
|---|---|
| Steering-wheel routing | `carlink-core/.../connection/ReglinkHeadUnit.kt`, `ReglinkKeys.kt`, `ReglinkCanKeys.kt`, `ReglinkPressDedup.kt`, `ReglinkVolumeHold.kt` |
| Reglink mapping and learning | `carlink-core/.../settings/ReglinkKeyMap.kt`, `settings/UnifiedSettings.kt`, `connection/ReglinkKeyClient.kt`, `connection/ReglinkKeyLearning.kt`, `app/.../ui/settings/WheelKeysSheet.kt` |
| Display | `carlink-core/.../connection/ReglinkDisplay.kt`, `ReglinkDisplayModel.kt`, `ReglinkNowPlaying.kt` |
| Core wiring | `carlink-core/.../connection/CarLinkCore.kt`, `Connection.kt`, `AndroidAutoAdapter.kt`, `aa/AaEngineHooks.kt`, `aa/AaProtocol.kt` |
| Activity visibility | `app/.../switcher/ProjectionVisibility.kt`, `app/.../ui/HomeActivity.kt` |
| CarPlay hooks | `vendor/diplay/.../CarPlayHostIntegration.kt`, `shared/.../airplay/AirPlaySession.kt`, `shared/.../orchestration/CarPlayController.kt` |
| Android Auto metadata hooks | `vendor/diauto/.../HostIntegration.kt`, `aap/AapService.kt` |

## Status and limits

- Earlier on-car checks confirmed the Reglink steering-wheel volume hold, phone accept/hang-up and
  recent calls, both phone byte pairs, and the Reglink red display on the Reglink unit. The
  remappable button sheet, Learn with no projection session, single-press Siri/Assistant routing,
  navigation/Home/Back and the CarPlay knob HID hook have been checked by code and unit tests only,
  not yet on the car.
- Android Auto calls are not shown on the red display because DiAuto has no caller/duration
  state for the stereo's Bluetooth hands-free path.
- The display model, state priority, transliteration, marquee arithmetic, call split and payload
  padding are covered by unit tests. The exact 300 ms scroll cadence with its 1200 ms start hold and the `Connected with …`
  banner still need explicit on-car confirmation; see [REGLINK_SWC.md](REGLINK_SWC.md) for the
  detailed protocol notes.
- Android Auto now-playing metadata is sent only while `:aa` is connected and is cleared when the
  session stops.
