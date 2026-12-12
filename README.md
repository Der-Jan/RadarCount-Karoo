<p align="center">
  <img src="store/icon.png" width="112" alt="RadarCount icon">
</p>

<h1 align="center">RadarCount for Karoo</h1>

<p align="center">
  Counts the cars that pass you, using your rear radar, on a Hammerhead Karoo.<br>
  Its ride files carry the same radar data as the Garmin app's, ready to upload to <a href="https://www.mybiketraffic.com/rides/import">mybiketraffic.com</a>.
</p>

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/Aryeh95/RadarCount-Karoo?label=download&color=0f7c80" alt="Latest release"></a>
  <a href="../../releases"><img src="https://img.shields.io/github/downloads/Aryeh95/RadarCount-Karoo/total?color=0f7c80" alt="Total downloads"></a>
  <img src="https://img.shields.io/badge/Karoo-2%20%7C%203-0f7c80" alt="Karoo 2 and Karoo 3">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-0f7c80" alt="MIT license"></a>
</p>

<p align="center">
  <img src="store/screenshot-fields.png" width="250" alt="RadarCount data fields on a Karoo ride page">
  &nbsp;
  <img src="store/screenshot-settings-radar-previews.png" width="250" alt="The Radar field with no vehicle, a vehicle approaching, and after a pass">
  &nbsp;
  <img src="store/screenshot-settings-vehicle-speed.png" width="250" alt="Vehicle Speed field, live and holding a passed car's speed">
</p>

## What it does

- **Counts every car that passes you** on a ride, and the rate per hour.
- **Shows each car's speed and distance** as it comes up behind you, and can
  keep a passed car's speed on screen for a few seconds.
- **Writes the same FIT fields as the Garmin
  [My Bike Radar Traffic](https://github.com/kartoone/mybiketraffic) app,**
  so when you upload a ride's FIT file to mybiketraffic.com it maps every
  pass. RadarCount doesn't upload anything itself.
- **Ignores what isn't a pass:** cars that sit behind you, cars that turn off,
  and cross traffic after you turn.

It works on the Karoo 2 and Karoo 3 with any ANT+ rear radar the Karoo pairs
with. No alerts, no sounds, no network access.

On real rides the count stays within a car or two of mybiketraffic.com's:
47 against 48 on a quiet 2½-hour ride, 209 against 213 on a busy one.

## Install

1. Download the latest APK from [Releases](../../releases/latest).
2. Install it with `adb install radarcount-karoo-<version>.apk`, or share it
   to the Hammerhead companion app.
3. Pair your radar on the Karoo as usual, then add RadarCount's fields to a
   ride page.

The Karoo warns that a sideloaded extension is "not verified by Hammerhead";
that is expected. After the first install the Karoo offers new versions
itself, and updates keep your settings and field placements.

RadarCount is on its way into Hammerhead's Extension Library, which will make
step 2 a tap on the Karoo.

### RearVue 820 over Bluetooth LE

1. Put the RearVue 820 in pairing mode. In RadarCount on the Karoo, open
   **Setup → Radar source → Pair RearVue 820**. Allow Bluetooth access and
   confirm the Android pairing prompt if it appears.
2. RadarCount selects the radar after pairing. For an existing Bluetooth
   bond, select **Use RearVue 820**. Open **Status** to check the connection.
3. To use the BLE connection as a Karoo radar sensor, open **Sensors → Add
   Sensor → Extensions** on the Karoo and select **RearVue 820 (BLE)**.
   RadarCount shares its Bluetooth stream with the sensor entry. Disable the
   ANT+ sensor entry if you want to test the normal Karoo sidebar and tones
   over BLE alone. Karoo OS behavior with this extension sensor still needs
   to be verified on a device.
4. Turn on **Show vehicle sizes** to see the nearest vehicle's estimated size
   and the ride's pass counts by size on **Status**.

**Status** shows the RearVue's battery percentage while connected. The
Karoo BLE sensor receives a low-battery status at 30% or below and a critical
status at 10% or below.

When the RearVue is connected, **Light** automatically lists the modes in the
light's current button sequence and marks the active mode once the radar
reports it. Tap a mode to select it over the radar's Bluetooth connection.
RadarCount remembers the mode selected in the app for each RearVue and reapplies
it when that radar reconnects if the mode is still in its button sequence.

The speed fields and FIT recording use the closing speed reported by the radar.
RadarCount adds the rider speed reported by the 820 to calculate road speed.
It uses Karoo rider speed until the 820 sends a rider-speed reading and when
that reading is stale. The size estimate uses the 820's length and width
templates. Bicycle-sized targets can include motorcycles, and a target
without dimensions is listed as unknown. The total includes every counted
pass. Choose **Use Karoo radar** to return to the Karoo feed.

The BLE integration is based on the published wire format and handshake.
[RearVue BLE protocol notes](https://github.com/partymola/bike-radar-docs/blob/main/PROTOCOL.md)

## Data fields

Add any of these to a ride page from the Karoo's field picker, under
**RadarCount**.

| Field | Shows |
|-------|-------|
| **Radar** | Everything in one field. With the road clear: the pass count, large. With a car on the radar: its speed and distance large, with the count beside them. |
| **Vehicles** | Cars that have passed you this ride. |
| **Vehicles per Hour** | Passes per hour of riding, paused time left out. Shows `--` for the first two minutes. |
| **Vehicle Speed** | The nearest car's speed: its road speed, or how fast it is closing on you. |
| **Vehicle Distance** | How far back the nearest car is. |

The fields are drawn to look like the Karoo's own, in its font and sizes, and
follow the field alignment and the device's light or dark theme. Long names
stay on one line, and digits shrink to fit narrow fields. Every field shows
`NO RADAR` in grey while no radar is connected, so that is never confused with
an empty road.

### Speed after a pass

A car's live speed disappears as it draws level with you, because the radar
can no longer see it. The Vehicle Speed and Radar fields can keep the speed
of the car that just passed on screen for 3, 5 or 10 seconds, in grey and
marked `PASSED` so it is never mistaken for a live reading. The next car's
measured speed replaces it at once. Like every speed here, it is a ballpark
figure. With Karoo radar, RadarCount estimates closing speed from the change
in distance. A direct RearVue 820 BLE connection supplies the closing speed.

## Settings

Open the RadarCount app on the Karoo. **Status** shows the radar's state and
the ride's count, with a reset button; **Setup** has the app-wide settings;
**Field** has a card per data field.

<p align="center">
  <img src="store/screenshot-settings-fields.png" width="250" alt="The Field tab, with a card per data field">
  &nbsp;
  <img src="store/screenshot-settings-radar.png" width="250" alt="Settings for the Radar field">
</p>

| Setup tab | Options |
|-----------|---------|
| Units | Karoo profile (default), metric or imperial |
| Field colours | Match the device (default), light or dark |
| Count sensitivity | Strict, Normal (default) or Relaxed: a car counts once it comes within 6, 9 or 12 m of you before it leaves the radar. Normal matches mybiketraffic.com. |
| Reset count when a ride starts | On by default. Off keeps a running total across rides. |

Tap a card on the **Field** tab to see a live preview of that field, drawn at
the size it last had on your ride page, together with its settings:

| Field | Settings |
|-------|----------|
| Radar | Absolute or relative speed; what it shows with the road clear and with a car on the radar; the small count; the header; the captions, or units after the digits; speed after a pass. |
| Vehicle Speed | Absolute or relative speed; the header; speed after a pass. |
| Vehicles, Vehicle Distance, Vehicles per Hour | The header. |

Turning a header off gives the value the whole field.

## Why mybiketraffic.com's count can differ

The site counts any run of radar readings that ends within 10 m as a car.
RadarCount is stricter: a car that sat on your wheel, or another rider
behind you, counts on the site but not on the Karoo. Cars that pass while the
ride is paused count on neither. Side-by-side checks against a head count
favoured the Karoo's number.

The counting rules, the speed estimate and every FIT field are described in
[How RadarCount works](docs/how-it-works.md).

## Privacy

RadarCount has no network access and no accounts. It reads the radar, your
speed and the ride state from the Karoo and writes radar fields into the
ride's FIT file on the device. Nothing leaves the Karoo unless you upload the
ride yourself. The Karoo checks the update manifest on GitHub to offer new
versions; RadarCount itself sends nothing.

## Feedback and support

Bugs, ideas and rides that counted wrong are welcome as
[issues](../../issues). The ride's FIT file plus what you saw on the road
makes the most useful report.

## Build

The Karoo SDK (karoo-ext) is published on GitHub Packages, which needs a
login even for public packages. Any GitHub account works: make a classic
token that can `read:packages` and give Gradle both, as `USERNAME`/`TOKEN`
environment variables or in `~/.gradle/gradle.properties`:

```
gpr.user=<github login>
gpr.key=<token>
```

Then, with JDK 17 and the Android SDK (Android Studio brings both):

```
./gradlew testDebugUnitTest assembleRelease
```

The APK lands in `app/build/outputs/apk/release/` as
`radarcount-karoo-<version>.apk`. Release signing is described in
[How RadarCount works](docs/how-it-works.md#release-signing).

The Extension Library reads
`https://raw.githubusercontent.com/Aryeh95/RadarCount-Karoo/main/manifest.json`,
which a CI check keeps in step with each release.

## Credits and license

Built on the radar and Karoo plumbing of [eiRadar](https://github.com/yrkan/eiradar)
by yrkan, and on the FIT field layout of
[My Bike Radar Traffic](https://github.com/kartoone/mybiketraffic) by Brian Toone.

RadarCount is an independent project, not affiliated with or endorsed by
Hammerhead, SRAM or MyBikeTraffic; their names are used only to describe
compatibility.

MIT license, see [LICENSE](LICENSE).
