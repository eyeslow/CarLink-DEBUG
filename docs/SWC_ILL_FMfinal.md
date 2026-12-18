# SWC_ILL_FMfinal branch notes

This branch adds working steering-wheel controls and the red dot-matrix display for Reglink
stereos, and the CarPlay/Android Auto hooks those features need. Other head units keep their
existing behaviour; every new path is gated to the Reglink unit or to a running projection session.

The detailed implementation reference is [REGLINK_SWC.md](REGLINK_SWC.md). The engine-side hooks
are listed in [VENDOR_CHANGES.md](VENDOR_CHANGES.md).

## Tested unit

The Reglink behaviour is built for head units such as `CMENZX80-U1_R8010_S1.90` (MTK6580) with a
Raise Mazda CAN adapter. The adapter sends proprietary `com.reglink.parcel.KeyEvent` key events
and raw CANBox frames; the stereo's own firmware handles power, source, mute, navigation, app keys
and audio policy.

## Steering-wheel controls

| Button | CarPlay | Android Auto |
|---|---|---|
| Volume up / down | Held presses keep stepping the stereo's own volume key (first repeat after 500 ms, then every 180 ms) until the release frame. The stereo still controls its overlay and step size. | Same |
| Previous / Next | One track on press; hold for rewind / fast-forward | One track on press; hold for rewind / fast-forward |
| Play / Pause / Play-pause | CarPlay media HID keys | Android Auto media keys |
| Voice / Siri, tap | CarPlay Home screen | Android Auto Assistant |
| Voice / Siri, hold | Siri | Android Auto Assistant |
| Voice / Siri, double press | CarPlay now-playing screen (`requestUI nowplaying://`) | Android Auto Assistant |
| Answer call | With a ringing, dialing or connected call: answer. Without a call: open the iPhone's recent calls (`requestUI mobilephone-recents://`). | `KEYCODE_CALL` |
| Hang up | End the call | `KEYCODE_ENDCALL` |
| Mode, short press | Projection → CarLink Home → the stereo's FM Radio → projection | Same |
| Mode, double press | Show or hide the floating CarLink button | Same |

The raw Raise Mazda frames use data type `0x12`:

- `0x08` is the steering-wheel voice key, which the stock script drops.
- `0x00` is the release for a held key; it ends the voice hold and the volume repeat.
- `0x14` / `0x15` are volume up/down. CarLink does not consume them; it watches them only to time
  the hold while the stereo's script performs the normal step.
- `0x30` / `0x31` and `0x17` / `0x18` are both accepted phone answer/hang-up pairs.
- Voice and phone presses use a 2-second two-way dedup between the script's internal key and the
  raw frame, so the two paths never act twice. Releases are not deduped.

The CarPlay voice tap waits through a 400 ms double-press window before opening Home. A hold of
600 ms opens Siri instead. Android Auto uses one Assistant command per press and has no
hold/double gestures.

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
| Steering-wheel routing | `carlink-core/.../connection/ReglinkHeadUnit.kt`, `ReglinkKeys.kt`, `ReglinkCanKeys.kt`, `ReglinkVolumeHold.kt` |
| Display | `carlink-core/.../connection/ReglinkDisplay.kt`, `ReglinkDisplayModel.kt`, `ReglinkNowPlaying.kt` |
| Core wiring | `carlink-core/.../connection/CarLinkCore.kt`, `Connection.kt`, `AndroidAutoAdapter.kt`, `aa/AaEngineHooks.kt`, `aa/AaProtocol.kt` |
| Activity visibility | `app/.../switcher/ProjectionVisibility.kt`, `app/.../ui/HomeActivity.kt` |
| CarPlay hooks | `vendor/diplay/.../CarPlayHostIntegration.kt`, `shared/.../airplay/AirPlaySession.kt`, `shared/.../orchestration/CarPlayController.kt` |
| Android Auto metadata hooks | `vendor/diauto/.../HostIntegration.kt`, `aap/AapService.kt` |

## Status and limits

- On-car checks confirmed steering-wheel volume hold, the Siri tap/hold/double gestures, phone
  accept/hang-up and recent calls, both phone byte pairs, and the Reglink red display on the
  Reglink unit.
- Android Auto calls are not shown on the red display because DiAuto has no caller/duration
  state for the stereo's Bluetooth hands-free path.
- The display model, state priority, transliteration, marquee arithmetic, call split and payload
  padding are covered by unit tests. The exact 300 ms scroll cadence with its 1200 ms start hold and the `Connected with …`
  banner still need explicit on-car confirmation; see [REGLINK_SWC.md](REGLINK_SWC.md) for the
  detailed protocol notes.
- Android Auto now-playing metadata is sent only while `:aa` is connected and is cleared when the
  session stops.
