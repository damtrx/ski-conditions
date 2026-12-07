# WatchLink protocol v1

```
 data sources                        ESP32 (WatchLink firmware)                 Suunto watch
 ------------                        --------------------------                 ------------
 Open-Meteo (WiFi)  ─┐                                                          WatchLink app
 JSON feed URL      ─┼─> profiles: DEMO WIND SKI FEED LIVE ─> screen ─ notify ─> (generic screen)
 phone / any BLE    ─┘   (render title + 6 slots + alert)            <─ write ── GPS, HR, buttons
```

BLE service `7a1e0001-3f2b-4c8a-9d6e-5b4a3c2d1e0f`, advertised as `WatchLink-XXXX`, no pairing.

| Char | UUID | Props | Direction |
|---|---|---|---|
| TX | `7a1e0002-…` | notify, read | ESP32 → watch (and any subscriber) |
| RX | `7a1e0003-…` | write, write w/o response | watch / phone / anything → ESP32 |

Every frame is one ASCII line: `<type>:<payload>`. Max 60 bytes from the ESP32 (Vertical 2 uses MTU 127),
max 20 bytes from the watch (SuuntoPlus `writeChar` limit). Use plain ASCII; upper case reads best on the watch.

## ESP32 → watch (screen)
| Frame | Meaning |
|---|---|
| `T:WIND` | screen title |
| `P:1/2` | page 1 of 2 |
| `0:WIND\|18\|KN` | slot 0 (big value): label, value, unit |
| `1:` … `4:` | the 4 tiles, same format |
| `5:LABEL\|TEXT\|` | status line at the bottom |
| `A:GUSTS 28 KN` | alert bar; `A:` clears it |

Only changed frames are sent; the whole screen is resent every 60 s and when the watch says `B:hello`.
A value made of digits and `. - : / +` uses the big digit font, anything else the text font.

## Watch → ESP32
| Frame | Meaning |
|---|---|
| `G:4201234,2345678` | position, degrees × 1e5 (every 15 s) |
| `E:1850` | altitude m |
| `H:142` | heart rate bpm |
| `B:down` / `B:up` | Down = next page, Up = next mode |
| `B:hello` | app started, send everything |

## Anything → ESP32 (phone app, nRF Connect, serial at 115200)
| Frame | Meaning |
|---|---|
| `M:WIND` or `M:1` | switch mode (DEMO, WIND, SKI, FEED, LIVE) |
| `N:` | next page |
| `C:ssid=MyHotspot` `C:pass=…` `C:feed=https://…` `C:feedsec=30` `C:lat=41.83` `C:lon=23.48` `C:gust=25` | settings, kept in flash |
| `T:…` `0:…`–`5:…` `A:…` | data for the LIVE mode (e.g. a phone app pushing car/OBD data) |

## FEED mode JSON (any URL, http or https)
```json
{"title": "RACE", "pages": [
  {"title": "LAP", "slots": [["LAP", "1:42.3", ""], ["BEST", "1:41.0", ""], ["POS", "3", ""], ["GAP", "+0.8", "S"], ["FUEL", "41", "L"], ["", "LAP 12/30", ""]], "alert": "BOX THIS LAP"}
]}
```
A single page object (`{"title":…,"slots":[…],"alert":…}`) works too.

## Adding a new source
Write a `render<Name>(page, screen)` function in `firmware/src/main.cpp` that fills `sc.title`, slots 0–5 and
`sc.alert` and returns the page count, then add it to `profiles[]`. The watch app never changes.
