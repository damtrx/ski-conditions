# WatchLink: ESP32 → Suunto bridge

An ESP32 sits between data sources and the watch. The watch app is a generic screen; the ESP32 decides what it shows.
Protocol: [PROTOCOL.md](PROTOCOL.md).

## Hardware
Any ESP32 with Bluetooth LE: classic ESP32 (WROOM/DevKit), ESP32-C3 (e.g. C3 SuperMini) or ESP32-S3.
**ESP32-S2 boards (e.g. S2 mini) have no Bluetooth and can't be used.**

## 1. Flash the ESP32
Download `watchlink-<board>.bin` from the release **watchlink-latest**
(`esp32dev` = classic ESP32, `esp32c3`, `esp32s3`), open https://espressif.github.io/esptool-js/ in Chrome,
Connect, flash address `0x0`, Program. Or with PlatformIO: `cd firmware && pio run -e esp32dev -t upload`.

## 2. Set it up
Join the WiFi `WatchLink-setup-XXXX` from your phone, open http://192.168.4.1, enter your phone's hotspot
name and password and pick a mode. (Or send `C:ssid=…` lines over serial / nRF Connect.)
DEMO mode works with no WiFi at all: use it for the first watch test.

## 3. Watch app
Copy `watch-app/` to `C:\GIT\SuuntoPlus\watchlink`, build + deploy from the SuuntoPlus Editor.
`SIMULATE = true` in main.js shows fake wind data in the simulator.
On the watch: sport mode > customise > SuuntoPlus > WatchLink, start the exercise near the powered ESP32.
Down = next page, Up = next mode. The dot next to the title is green when linked.

## Modes
- **DEMO**: uptime, links, frames, watch GPS/HR echo. Tests the link.
- **WIND** (kite): Open-Meteo wind/gust/direction in knots at the watch's position, next hours, gust alert.
- **SKI**: Open-Meteo snow depth, new snow 24 h, temp, wind at the watch's position and altitude.
- **FEED**: any JSON URL (race timing, your own server, Home Assistant…).
- **LIVE**: whatever a phone app writes over BLE (e.g. car OBD data).
