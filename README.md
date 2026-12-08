# SnowSlope-DEV

Ski and snowboard app for Android, with a companion SuuntoPlus app for the Suunto Vertical 2.
The phone does all the work (maps, conditions, routing, friends, chat); the watch shows the result during a ski activity.

**Download:** [SnowSlope-DEV.apk](https://github.com/damtrx/ski-conditions/releases/download/latest/SnowSlope-DEV.apk) (built from `main` on every push; the app also updates itself).

Status: development build, version 0.3.x. Tested mostly in Bulgaria (Bansko, Borovets, Pamporovo).

## Phone app

**Map and resorts**
- Piste map from OpenSkiMap/OpenStreetMap: lifts by type, runs by difficulty, your position with heading cone.
- About 3,700 European resorts bundled; the rest of the world (about 2,000) is downloaded on first open.
- Resort picker (nearest first, search all, favourites), resort website and webcams.
- Where you are: the run or lift you're on, shown in the top card and sent to the watch.
- Optional 3D terrain view (Mapbox) and a weather layer (wind, gusts, temperature, snow, rain, cloud) with a 72-hour slider.
- Map screen is portrait only; the other screens rotate.

**Conditions and forecast**
- Lifts and slopes open: official resort site where supported (Bansko), then LiftRadar, Liftie and skiresort.info. Unknown status stays grey, never guessed.
- Snow depth, new snow, temperatures top and base, wind.
- Graphs: hourly for 14 days, snow with freezing level, temperature top and base, wind and gusts. Pinch to zoom, tap or slide for the values at that time, double-tap to zoom out. Charts stay in sync.
- 14-day table (top, middle, base; morning, afternoon, night) and a home-screen widget.

**Routes and navigation**
- Route to any lift, run, friend or meeting point, over pistes and lifts; road, bike or walking route to the resort (OSRM).
- Turn-by-turn navigation on the app's own map: next-turn banner, voice prompts (can be muted), follow camera, re-route when you leave the route, ETA.

**Friends, groups and chat** (Firebase)
- Sign in anonymously or with Google; name, photo and status bubble on your dot.
- Find friends by name; private chats work like message requests (accept or decline).
- Remove a friend (hidden from map, watch and search); undo in ☰ › Removed friends.
- Groups with invite links. The creator is the moderator and can add co-moderators, add or remove people, rename, make the group invite-only and reset the link. Members see who's in the group and who is on the slopes.
- Meeting point: moderators long-press the map. The group gets a chat message and a notification; tapping it routes you there.
- Push notifications for messages and for being added, removed or the group being deleted. Mute per group, hide yourself from a group's map.
- Read receipts (long-press your message).

**App**
- ☰ menu: map style, 3D map, Suunto watch link on/off and its log, status bubble, removed friends, check for updates, Exit.
- Back closes navigation or the log first; pressing back twice asks to exit.
- All prompts and menus are bottom sheets in the app's dark style.

## Watch app (`watch-app/`)

SuuntoPlus `device` app, phone-only (version 3.0). All SuuntoPlus apps share about 133 KB of JavaScript memory, so the watch keeps no maps or resort data. It only shows what the phone sends over Bluetooth.

- Page 1: where you are, the route's next step with distance and direction, or the meeting point. A new chat message replaces the line for 60 s.
- Page 2: friend ring, with each friend as a dot at their clock direction and a red N for north.
- Down button or a tap switches pages. The watch's own compass turns the directions.

Install: copy `watch-app/` to the SuuntoPlus Editor workspace, then build and choose Deploy to Watch. On the watch: ski mode › customise › SuuntoPlus › Ski Conditions. Turn on the watch link in the phone app's ☰ menu.

### Bluetooth link
The phone is the peripheral. Service `6b1f0001-5ce5-4c0a-8d2e-a1b2c3d4e5f6`, notify `…0002` (phone → watch), write `…0003` (watch → phone). Packets are at most 20 bytes; the first byte is the type. 255 or 65535 means unknown.

| Type | Name | Content |
|---|---|---|
| 5 | NAV | state (0 none, 1 going, 2 there), distance m (u16), bearing/2, steps left, kind (0 run, 1 lift, 2 road), next step name |
| 6 | TARGET | target name |
| 7 | MESSAGE | `NAME: text` |
| 8 | FRIEND | index, count, distance (u16), bearing/2, age min, name |
| 9 | POSITION | lat, lon (int32 × 1e7) |
| 10 | COURSE | nearest friend's heading/2 (255 = unknown) |
| 11 | WHERE | `NAME\|KIND` of the run or lift you're on |
| 12 | MEET | distance (u16, 65535 = none), bearing/2, group name |

The watch sets output `con` once connected; the watch's device search needs it. The phone sends a 1-byte keep-alive (type 0) every 5 s.

## Repository

| Folder | What |
|---|---|
| `android-bridge/` | Android app (Kotlin, package `app.snowslopedev`, osmdroid, Mapbox, Firebase) |
| `watch-app/` | SuuntoPlus watch app (`main.js`, `t.html`, `ext1.js`/`ext2.js` connect helpers) |
| `firebase/` | Firestore rules, Cloud Functions (push notifications, europe-west1), hosting for invite links (`/j/<code>`) |
| `tools/` | OpenSkiMap extractor, piste data cache, account clean-up script |

### Build and deploy (GitHub Actions)
- `build.yml` runs on every push. It builds and signs the APK (with the committed debug keystore, so updates install over each other), publishes the `latest` release with `version.json` for the in-app updater, and deploys Firebase hosting, rules and functions.
- `skidata.yml` → `maps.yml` → `build.yml`: refresh resort and piste data from OpenSkiMap (run by hand).
- `cleanup-user.yml`: delete a user's Firebase data. It is a dry run unless `confirm` is `DELETE`.

Repository settings needed:
- Variable `MAPBOX_TOKEN`.
- Secret `FIREBASE_SERVICE_ACCOUNT`, a service-account JSON.

Never commit either value. The repository is public, so workflow logs are public too.

Versioning: `versionName` stays 0.3.x until the app is feature-complete; `versionCode` goes up on every build.

## Data sources
OpenSkiMap / OpenStreetMap (© OpenStreetMap contributors, ODbL), Open-Meteo (forecast, CC BY 4.0), LiftRadar (CC BY 4.0), Liftie, skiresort.info, resort websites, OSRM routing (routing.openstreetmap.de), Mapbox.

## Limits
- Snow depth and wind are model values (Open-Meteo), not resort measurements. Mountain-top wind is smoothed over several km, so real ridge gusts can be stronger.
- Live lift status exists only where a source covers the resort.
- No avalanche bulletin: Bulgaria has no machine-readable source.
- SuuntoPlus apps run only during an activity. Keep at most 3 SuuntoPlus apps in the ski sport mode.
