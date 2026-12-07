# SnowSlope-DEV: ski app for Android + Suunto Vertical 2

Shows the nearest ski resort's conditions as a SuuntoPlus sport-app screen during a ski/snowboard activity.

```
GPS -> SnowSlope-DEV (Android) -> OpenStreetMap (Overpass): nearest landuse=winter_sports area, lifts, downhill runs
                           -> Open-Meteo: temp, wind, weather code, modelled snow depth, snowfall last 24 h (top + base lift station)
                           -> Liftie: live lifts open, where the resort is covered (mostly North America)
        BLE peripheral, service 6b1f0001-5ce5-4c0a-8d2e-a1b2c3d4e5f6, notify char ...0002
        -> watch-app (SuuntoPlus "device" app) -> screen
```

## Watch screen
Resort name; LIFTS open/total; RUNS open/total; snow TOP/BASE cm; NEW 24h cm; temp top/base; wind at top; link state.
Open counts show `--` when no live status source exists for the resort (totals still come from OpenStreetMap).

## BLE packets (<= 20 bytes, repeated every 15 s)
- `1` STATUS: flags, liftsOpen, liftsTotal, runsOpen, runsTotal, snowTop u16, snowBase u16, new24h, tempTop+100, tempBase+100, wind km/h, WMO code, distance u16 (100 m), age min. 255/65535 = unknown.
- `2` NAME: ASCII resort name, max 19 chars (Cyrillic transliterated).

## Install
1. watch-app/: copy to `C:\GIT\SuuntoPlus\ski-conditions`, build + deploy from the SuuntoPlus Editor.
   For the simulator set `SIMULATE = true` in main.js (Bansko sample data).
2. android-bridge/: build the APK (GitHub Actions workflow included, or Android Studio), install, tap Start bridge, allow location + Bluetooth.
3. Watch: ski sport mode > customise > SuuntoPlus > Ski Conditions. Put it first so it shows when the activity starts.

## Limits
- Snow depth is Open-Meteo's model, not the resort's snow report.
- Live lift/run status needs a per-resort source; add a `StatusProvider` in DataSources.kt.
- Phone-as-peripheral with SuuntoPlus is untested; first test = does the watch show "LIVE"/"PHONE OK".
