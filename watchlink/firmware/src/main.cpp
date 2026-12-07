/*
 * WatchLink: ESP32 bridge between data sources and a Suunto watch (SuuntoPlus "device" app).
 *
 *   sources (WiFi: Open-Meteo, any JSON feed URL; BLE: phone writes)  ->  ESP32  ->  BLE notify  ->  watch
 *   watch (GPS position, button presses)                              ->  BLE write ->  ESP32
 *
 * BLE service 7a1e0001-3f2b-4c8a-9d6e-5b4a3c2d1e0f
 *   ...0002 TX  notify  ESP32 -> watch (and any other subscriber)
 *   ...0003 RX  write   watch / phone / anything -> ESP32
 * Frames are short ASCII lines, see ../PROTOCOL.md.
 *
 * Serial (115200) accepts the same inbound frames, one per line, e.g.  M:WIND   C:ssid=MyHotspot
 */
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <WebServer.h>
#include <Preferences.h>
#include <ArduinoJson.h>

#define FW_VERSION "0.1"
#define SVC_UUID "7a1e0001-3f2b-4c8a-9d6e-5b4a3c2d1e0f"
#define TX_UUID  "7a1e0002-3f2b-4c8a-9d6e-5b4a3c2d1e0f"
#define RX_UUID  "7a1e0003-3f2b-4c8a-9d6e-5b4a3c2d1e0f"
#define NSLOTS 6
#define MAX_FRAME 60   // the Vertical 2 uses MTU 127; older watches 23 (20-byte frames)

// ---------------------------------------------------------------- screen model
struct Slot { String label, value, unit; };
struct Screen { String title; Slot s[NSLOTS]; String alert; int page = 0, pages = 1; };

// ---------------------------------------------------------------- config
Preferences prefs;
struct Config {
  String ssid, pass, feed;
  int feedSec = 30;
  float lat = NAN, lon = NAN;   // fallback position when the watch has sent none
  int gustKn = 25;              // WIND profile alert threshold
  int prof = 0;
} cfg;

void loadConfig() {
  prefs.begin("watchlink", true);
  cfg.ssid = prefs.getString("ssid", "");
  cfg.pass = prefs.getString("pass", "");
  cfg.feed = prefs.getString("feed", "");
  cfg.feedSec = prefs.getInt("feedsec", 30);
  cfg.lat = prefs.getFloat("lat", NAN);
  cfg.lon = prefs.getFloat("lon", NAN);
  cfg.gustKn = prefs.getInt("gust", 25);
  cfg.prof = prefs.getInt("prof", 0);
  prefs.end();
}

bool setConfig(const String &key, const String &val) {
  prefs.begin("watchlink", false);
  bool ok = true;
  if (key == "ssid") { cfg.ssid = val; prefs.putString("ssid", val); }
  else if (key == "pass") { cfg.pass = val; prefs.putString("pass", val); }
  else if (key == "feed") { cfg.feed = val; prefs.putString("feed", val); }
  else if (key == "feedsec") { cfg.feedSec = max(5, (int)val.toInt()); prefs.putInt("feedsec", cfg.feedSec); }
  else if (key == "lat") { cfg.lat = val.length() ? val.toFloat() : NAN; prefs.putFloat("lat", cfg.lat); }
  else if (key == "lon") { cfg.lon = val.length() ? val.toFloat() : NAN; prefs.putFloat("lon", cfg.lon); }
  else if (key == "gust") { cfg.gustKn = val.toInt(); prefs.putInt("gust", cfg.gustKn); }
  else ok = false;
  prefs.end();
  return ok;
}

// ---------------------------------------------------------------- shared state
struct WatchState {
  bool hasFix = false; float lat = 0, lon = 0; int alt = INT32_MIN; uint32_t fixAt = 0;
  int hr = -1; uint32_t buttons = 0;
} watch;

volatile int bleConns = 0;
uint32_t framesIn = 0, framesOut = 0;
int curPage = 0;
bool resendAll = true;
String statusMsg;

// ---------------------------------------------------------------- helpers
String upper(String s) { s.toUpperCase(); return s; }
String fmt(float v, int dec) { if (isnan(v)) return "--"; return String(v, dec); }
String compass(float deg) {
  static const char *n[] = {"N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"};
  if (isnan(deg)) return "--";
  return n[((int)((deg + 11.25f) / 22.5f)) & 15];
}
String wmo(int c) {
  if (c < 0) return "--";
  if (c == 0) return "CLEAR"; if (c <= 2) return "FEW CLOUDS"; if (c == 3) return "OVERCAST";
  if (c == 45 || c == 48) return "FOG"; if (c >= 51 && c <= 57) return "DRIZZLE";
  if (c >= 61 && c <= 67) return "RAIN"; if (c >= 71 && c <= 77) return "SNOW";
  if (c >= 80 && c <= 82) return "SHOWERS"; if (c == 85 || c == 86) return "SNOW SHOWERS";
  if (c >= 95) return "THUNDER"; return "CODE " + String(c);
}
String ago(uint32_t t) {
  uint32_t s = (millis() - t) / 1000;
  if (s < 60) return String(s) + "S AGO";
  if (s < 3600) return String(s / 60) + "M AGO";
  return String(s / 3600) + "H AGO";
}
void slot(Screen &sc, int i, const String &label, const String &value, const String &unit = "") {
  sc.s[i].label = label; sc.s[i].value = value; sc.s[i].unit = unit;
}
bool position(float &lat, float &lon) {
  if (watch.hasFix) { lat = watch.lat; lon = watch.lon; return true; }
  if (!isnan(cfg.lat) && !isnan(cfg.lon)) { lat = cfg.lat; lon = cfg.lon; return true; }
  return false;
}
float distKm(float a1, float o1, float a2, float o2) {
  float k = cos(a1 * DEG_TO_RAD), dx = (o2 - o1) * k * 111.32f, dy = (a2 - a1) * 111.32f;
  return sqrtf(dx * dx + dy * dy);
}

bool httpGet(const String &url, String &body) {
  if (WiFi.status() != WL_CONNECTED) return false;
  HTTPClient http;
  http.setTimeout(8000);
  WiFiClientSecure tls; WiFiClient plain;
  bool ok;
  if (url.startsWith("https")) { tls.setInsecure(); ok = http.begin(tls, url); }
  else ok = http.begin(plain, url);
  if (!ok) return false;
  int code = http.GET();
  if (code == 200) body = http.getString();
  http.end();
  Serial.printf("GET %s -> %d\n", url.c_str(), code);
  return code == 200;
}

// ---------------------------------------------------------------- weather (Open-Meteo, no key)
struct Weather {
  bool ok = false; uint32_t at = 0, tryAt = 0; float lat = NAN, lon = NAN;
  float temp = NAN, wind = NAN, gust = NAN, dir = NAN, snowDepth = NAN, elev = NAN; int code = -1;
  float hWind[6], hGust[6], hDir[6], hTemp[6]; float snow24 = NAN, snowNext6 = NAN;
} wx;

void fetchWeather() {
  float lat, lon;
  if (!position(lat, lon) || WiFi.status() != WL_CONNECTED) return;
  bool moved = isnan(wx.lat) || distKm(lat, lon, wx.lat, wx.lon) > 3;
  bool stale = !wx.ok || millis() - wx.at > 10 * 60000UL;
  if (!(moved || stale) || millis() - wx.tryAt < 60000UL) return;
  wx.tryAt = millis();
  String url = "https://api.open-meteo.com/v1/forecast?latitude=" + String(lat, 4) + "&longitude=" + String(lon, 4) +
    "&current=temperature_2m,wind_speed_10m,wind_gusts_10m,wind_direction_10m,snow_depth,weather_code" +
    "&hourly=temperature_2m,wind_speed_10m,wind_gusts_10m,wind_direction_10m,snowfall" +
    "&past_hours=24&forecast_hours=7&timezone=auto";
  if (watch.hasFix && watch.alt != INT32_MIN) url += "&elevation=" + String(watch.alt);
  String body;
  if (!httpGet(url, body)) { statusMsg = "WEATHER FAILED"; return; }
  JsonDocument d;
  if (deserializeJson(d, body)) { statusMsg = "BAD WEATHER JSON"; return; }
  JsonObject c = d["current"];
  wx.temp = c["temperature_2m"] | NAN; wx.wind = c["wind_speed_10m"] | NAN; wx.gust = c["wind_gusts_10m"] | NAN;
  wx.dir = c["wind_direction_10m"] | NAN; wx.snowDepth = c["snow_depth"] | NAN; wx.code = c["weather_code"] | -1;
  wx.elev = d["elevation"] | NAN;
  JsonObject h = d["hourly"];
  JsonArray hw = h["wind_speed_10m"], hg = h["wind_gusts_10m"], hd = h["wind_direction_10m"], ht = h["temperature_2m"], hs = h["snowfall"];
  int n = hw.size(), now = max(0, n - 7);   // 24 past hours, then the current hour and 6 ahead
  wx.snow24 = 0; wx.snowNext6 = 0;
  for (int i = 0; i < n; i++) { float s = hs[i] | 0.0f; if (i < now) wx.snow24 += s; else if (i > now) wx.snowNext6 += s; }
  for (int k = 0; k < 6; k++) {
    int i = now + 1 + k;
    wx.hWind[k] = i < n ? (hw[i] | NAN) : NAN; wx.hGust[k] = i < n ? (hg[i] | NAN) : NAN;
    wx.hDir[k] = i < n ? (hd[i] | NAN) : NAN;  wx.hTemp[k] = i < n ? (ht[i] | NAN) : NAN;
  }
  wx.lat = lat; wx.lon = lon; wx.ok = true; wx.at = millis(); statusMsg = "";
}
const float KMH_TO_KN = 1 / 1.852f;

// ---------------------------------------------------------------- generic JSON feed
// GET <feed> returns {"title":"..","pages":[{"title":"..","slots":[["LABEL","VALUE","UNIT"],...],"alert":".."}]}
// or a single page object {"title":"..","slots":[...],"alert":".."}.
JsonDocument feedDoc; bool feedOk = false; uint32_t feedAt = 0, feedTry = 0;
void fetchFeed() {
  if (!cfg.feed.length() || millis() - feedTry < (uint32_t)cfg.feedSec * 1000UL) return;
  feedTry = millis();
  String body;
  if (!httpGet(cfg.feed, body)) { statusMsg = "FEED FAILED"; return; }
  if (deserializeJson(feedDoc, body)) { statusMsg = "BAD FEED JSON"; feedOk = false; return; }
  feedOk = true; feedAt = millis(); statusMsg = "";
}

// ---------------------------------------------------------------- LIVE: frames pushed over BLE (phone app etc.)
Screen live; uint32_t liveAt = 0;

// ---------------------------------------------------------------- profiles
typedef int (*RenderFn)(int page, Screen &sc);   // fills sc, returns page count
struct Profile { const char *name; RenderFn render; bool needsWeather; };

String wxStatus() {
  float a, b;
  if (!position(a, b)) return "WAITING FOR GPS";
  if (WiFi.status() != WL_CONNECTED) return cfg.ssid.length() ? "NO WIFI" : "SET UP WIFI";
  if (!wx.ok) return statusMsg.length() ? statusMsg : "LOADING";
  return "UPDATED " + ago(wx.at);
}

int renderDemo(int page, Screen &sc) {
  sc.title = "WATCHLINK";
  if (page == 0) {
    uint32_t s = millis() / 1000;
    char up[12]; snprintf(up, sizeof up, "%lu:%02lu", (unsigned long)(s / 60), (unsigned long)(s % 60));
    slot(sc, 0, "UPTIME", up, "MIN");
    slot(sc, 1, "LINKS", String(bleConns));
    slot(sc, 2, "FRAMES IN", String(framesIn));
    slot(sc, 3, "WIFI", WiFi.status() == WL_CONNECTED ? "ON" : "OFF");
    slot(sc, 4, "BUTTONS", String(watch.buttons));
    slot(sc, 5, "", "DOWN = PAGE  UP = MODE");
  } else {
    slot(sc, 0, "WATCH HR", watch.hr >= 0 ? String(watch.hr) : "--", "BPM");
    slot(sc, 1, "LAT", watch.hasFix ? String(watch.lat, 4) : "--");
    slot(sc, 2, "LON", watch.hasFix ? String(watch.lon, 4) : "--");
    slot(sc, 3, "ALT", watch.alt != INT32_MIN ? String(watch.alt) : "--", "M");
    slot(sc, 4, "FW", FW_VERSION);
    slot(sc, 5, "", watch.hasFix ? "GPS " + ago(watch.fixAt) : "NO GPS FROM WATCH");
  }
  return 2;
}

int renderWind(int page, Screen &sc) {
  sc.title = "WIND";
  if (page == 0) {
    slot(sc, 0, "WIND", fmt(wx.wind * KMH_TO_KN, 0), "KN");
    slot(sc, 1, "GUST", fmt(wx.gust * KMH_TO_KN, 0), "KN");
    slot(sc, 2, "FROM", compass(wx.dir), isnan(wx.dir) ? "" : String((int)wx.dir) + "\xB0");
    slot(sc, 3, "AIR", fmt(wx.temp, 0), "C");
    float mx = NAN; for (int k = 0; k < 6; k++) if (!isnan(wx.hGust[k]) && (isnan(mx) || wx.hGust[k] > mx)) mx = wx.hGust[k];
    slot(sc, 4, "MAX GUST 6H", fmt(mx * KMH_TO_KN, 0), "KN");
    slot(sc, 5, "", wxStatus());
  } else {
    sc.title = "WIND NEXT HOURS";
    slot(sc, 0, "IN 1H", fmt(wx.hWind[0] * KMH_TO_KN, 0) + "/" + fmt(wx.hGust[0] * KMH_TO_KN, 0), "KN " + compass(wx.hDir[0]));
    for (int k = 1; k < 5; k++)
      slot(sc, k, "+" + String(k + 1) + "H " + compass(wx.hDir[k]), fmt(wx.hWind[k] * KMH_TO_KN, 0) + "/" + fmt(wx.hGust[k] * KMH_TO_KN, 0), "KN");
    slot(sc, 5, "", "WIND/GUST  " + wxStatus());
  }
  if (wx.ok && !isnan(wx.gust) && wx.gust * KMH_TO_KN >= cfg.gustKn) sc.alert = "GUSTS " + fmt(wx.gust * KMH_TO_KN, 0) + " KN";
  return 2;
}

int renderSki(int page, Screen &sc) {
  sc.title = "SKI";
  if (page == 0) {
    slot(sc, 0, "SNOW DEPTH", fmt(wx.snowDepth * 100, 0), "CM");
    slot(sc, 1, "NEW 24H", fmt(wx.snow24, 0), "CM");
    slot(sc, 2, "TEMP", fmt(wx.temp, 0), "C");
    slot(sc, 3, "WIND", fmt(wx.wind, 0), "KM/H");
    slot(sc, 4, "GUST", fmt(wx.gust, 0), "KM/H");
    slot(sc, 5, wmo(wx.code), wxStatus());
  } else {
    sc.title = "SKI NEXT 6H";
    slot(sc, 0, "SNOW NEXT 6H", fmt(wx.snowNext6, 0), "CM");
    slot(sc, 1, "TEMP +3H", fmt(wx.hTemp[2], 0), "C");
    slot(sc, 2, "TEMP +6H", fmt(wx.hTemp[5], 0), "C");
    slot(sc, 3, "WIND +3H", fmt(wx.hWind[2], 0), "KM/H");
    slot(sc, 4, "ELEV", fmt(wx.elev, 0), "M");
    slot(sc, 5, "", wxStatus());
  }
  return 2;
}

int renderFeed(int page, Screen &sc) {
  sc.title = "FEED";
  if (!cfg.feed.length()) { slot(sc, 0, "NO FEED URL", "--"); slot(sc, 5, "", "SET feed IN SETUP"); return 1; }
  if (!feedOk) { slot(sc, 0, "FEED", "--"); slot(sc, 5, "", statusMsg.length() ? statusMsg : (WiFi.status() == WL_CONNECTED ? "LOADING" : "NO WIFI")); return 1; }
  JsonVariant root = feedDoc.as<JsonVariant>();
  JsonArray pages = root["pages"];
  int n = pages.isNull() ? 1 : max(1, (int)pages.size());
  JsonVariant p = root;
  if (!pages.isNull()) p = pages[page % n];
  sc.title = (const char *)(p["title"] | (const char *)(root["title"] | "FEED"));
  JsonArray slots = p["slots"];
  for (int i = 0; i < NSLOTS && i < (int)slots.size(); i++)
    slot(sc, i, slots[i][0] | "", slots[i][1] | "", slots[i][2] | "");
  sc.alert = (const char *)(p["alert"] | "");
  if (!sc.s[5].value.length()) slot(sc, 5, "", "UPDATED " + ago(feedAt));
  return n;
}

int renderLive(int page, Screen &sc) {
  if (!liveAt) { sc.title = "LIVE"; slot(sc, 0, "WAITING", "--"); slot(sc, 5, "", "NO DATA FROM PHONE YET"); return 1; }
  sc = live; sc.page = 0;
  return 1;
}

Profile profiles[] = {
  {"DEMO", renderDemo, false},
  {"WIND", renderWind, true},
  {"SKI", renderSki, true},
  {"FEED", renderFeed, false},
  {"LIVE", renderLive, false},
};
const int NPROF = sizeof(profiles) / sizeof(profiles[0]);

void setProfile(int p) {
  cfg.prof = ((p % NPROF) + NPROF) % NPROF; curPage = 0;
  prefs.begin("watchlink", false); prefs.putInt("prof", cfg.prof); prefs.end();
  Serial.printf("profile %s\n", profiles[cfg.prof].name);
}

// ---------------------------------------------------------------- BLE
NimBLECharacteristic *txChar, *rxChar;
QueueHandle_t inbox;   // inbound frames from BLE task -> loop
struct InFrame { char s[MAX_FRAME + 4]; };

class ServerCb : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *s, ble_gap_conn_desc *d) override {
    bleConns = s->getConnectedCount();
    Serial.printf("BLE connect %s (%d links)\n", NimBLEAddress(d->peer_id_addr).toString().c_str(), bleConns);
    NimBLEDevice::startAdvertising();   // stay visible for a second client (phone + watch)
  }
  void onDisconnect(NimBLEServer *s, ble_gap_conn_desc *d) override {
    bleConns = s->getConnectedCount();
    Serial.printf("BLE disconnect (%d links)\n", bleConns);
    NimBLEDevice::startAdvertising();
  }
};
class RxCb : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic *c) override {
    std::string v = c->getValue();
    InFrame f; size_t n = min(v.size(), (size_t)MAX_FRAME + 3);
    memcpy(f.s, v.data(), n); f.s[n] = 0;
    xQueueSend(inbox, &f, 0);
  }
};
class TxCb : public NimBLECharacteristicCallbacks {
  void onSubscribe(NimBLECharacteristic *c, ble_gap_conn_desc *d, uint16_t sub) override {
    Serial.printf("subscribe %u\n", sub);
    if (sub) resendAll = true;
  }
};

void bleBegin() {
  String name = "WatchLink-" + WiFi.macAddress().substring(12); name.replace(":", "");
  NimBLEDevice::init(name.c_str());
  NimBLEDevice::setMTU(185);
  NimBLEDevice::setPower(ESP_PWR_LVL_P9);
  NimBLEServer *srv = NimBLEDevice::createServer();
  srv->setCallbacks(new ServerCb());
  NimBLEService *svc = srv->createService(SVC_UUID);
  txChar = svc->createCharacteristic(TX_UUID, NIMBLE_PROPERTY::NOTIFY | NIMBLE_PROPERTY::READ);
  txChar->setCallbacks(new TxCb());
  rxChar = svc->createCharacteristic(RX_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  rxChar->setCallbacks(new RxCb());
  svc->start();
  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(SVC_UUID);   // the watch searches for this (complete 128-bit UUID list)
  adv->setScanResponse(true);      // name goes in the scan response
  adv->start();
  Serial.printf("BLE advertising as %s\n", name.c_str());
}

// Outgoing frames: only what changed, paced so the watch keeps up.
String sent[NSLOTS + 3];   // 0..5 slots, 6 title, 7 page, 8 alert
std::vector<String> outq;
uint32_t lastTx = 0, lastFull = 0;

String clip(String s) { return s.length() > MAX_FRAME ? s.substring(0, MAX_FRAME) : s; }
void queueIfChanged(int k, const String &frame) {
  if (resendAll || sent[k] != frame) { sent[k] = frame; outq.push_back(clip(frame)); }
}
void publish(const Screen &sc) {
  if (millis() - lastFull > 60000UL) { resendAll = true; lastFull = millis(); }
  queueIfChanged(6, "T:" + sc.title);
  queueIfChanged(7, "P:" + String(sc.page + 1) + "/" + String(sc.pages));
  for (int i = 0; i < NSLOTS; i++)
    queueIfChanged(i, String(i) + ":" + sc.s[i].label + "|" + sc.s[i].value + "|" + sc.s[i].unit);
  queueIfChanged(8, "A:" + sc.alert);
  resendAll = false;
}
void pumpTx() {
  if (outq.empty() || millis() - lastTx < 25) return;
  lastTx = millis();
  String f = outq.front(); outq.erase(outq.begin());
  if (bleConns > 0) { txChar->setValue((uint8_t *)f.c_str(), f.length()); txChar->notify(); framesOut++; }
}

// ---------------------------------------------------------------- inbound frames
void handleFrame(String f) {
  f.trim();
  if (f.length() < 2) return;
  framesIn++;
  char t = f[0];
  String p = f.substring(f[1] == ':' ? 2 : 1);
  switch (t) {
    case 'G': {   // watch position, degrees * 1e5: G:4201234,2345678
      int c = p.indexOf(',');
      if (c > 0) { watch.lat = p.substring(0, c).toInt() / 1e5f; watch.lon = p.substring(c + 1).toInt() / 1e5f; watch.hasFix = true; watch.fixAt = millis(); }
      break;
    }
    case 'E': watch.alt = p.toInt(); break;           // altitude m
    case 'H': watch.hr = p.toInt(); break;            // heart rate
    case 'B':                                          // button: down = next page, up = next profile
      if (p == "hello") { resendAll = true; break; }   // watch app (re)started: send the whole screen
      watch.buttons++;
      if (p == "down") curPage++;
      else if (p == "up") setProfile(cfg.prof + 1);
      break;
    case 'N': curPage++; break;
    case 'M': {                                        // M:WIND or M:2
      for (int i = 0; i < NPROF; i++) if (upper(p) == profiles[i].name) { setProfile(i); return; }
      if (p.length() && isDigit(p[0])) setProfile(p.toInt());
      break;
    }
    case 'C': {                                        // C:key=value, saved in flash
      int e = p.indexOf('=');
      if (e > 0 && setConfig(p.substring(0, e), p.substring(e + 1))) {
        Serial.printf("config %s set\n", p.substring(0, e).c_str());
        if (p.startsWith("ssid") || p.startsWith("pass")) { WiFi.disconnect(); WiFi.begin(cfg.ssid.c_str(), cfg.pass.c_str()); }
        if (p.startsWith("feed")) feedTry = 0;
      }
      break;
    }
    // LIVE profile data pushed by a phone app: T:title  0:LABEL|VALUE|UNIT ... 5:  A:alert
    case 'T': live.title = p; liveAt = millis(); break;
    case 'A': live.alert = p; liveAt = millis(); break;
    default:
      if (t >= '0' && t < '0' + NSLOTS) {
        int i = t - '0', a = p.indexOf('|'), b = a < 0 ? -1 : p.indexOf('|', a + 1);
        live.s[i].label = a < 0 ? "" : p.substring(0, a);
        live.s[i].value = a < 0 ? p : (b < 0 ? p.substring(a + 1) : p.substring(a + 1, b));
        live.s[i].unit = b < 0 ? "" : p.substring(b + 1);
        liveAt = millis();
      }
  }
}

// ---------------------------------------------------------------- WiFi + setup page
WebServer web(80);
bool apMode = false;

String esc(const String &s) { String o = s; o.replace("&", "&amp;"); o.replace("\"", "&quot;"); o.replace("<", "&lt;"); return o; }
void handleRoot() {
  String h = F("<!DOCTYPE html><meta name=viewport content='width=device-width'><title>WatchLink</title>"
               "<style>body{font-family:sans-serif;max-width:420px;margin:auto;padding:12px}input,select{width:100%;padding:6px;margin:2px 0 10px}</style>"
               "<h2>WatchLink setup</h2><form method=post action=/save>");
  h += "WiFi name (e.g. your phone hotspot)<input name=ssid value=\"" + esc(cfg.ssid) + "\">";
  h += "WiFi password<input name=pass type=password placeholder='(unchanged)'>";
  h += "Mode<select name=prof>";
  for (int i = 0; i < NPROF; i++) h += String("<option value=") + i + (i == cfg.prof ? " selected>" : ">") + profiles[i].name + "</option>";
  h += "</select>Feed URL (FEED mode, JSON)<input name=feed value=\"" + esc(cfg.feed) + "\">";
  h += "Feed refresh, seconds<input name=feedsec value=" + String(cfg.feedSec) + ">";
  h += "Fallback latitude / longitude (used until the watch sends GPS)<input name=lat value=\"" + (isnan(cfg.lat) ? String() : String(cfg.lat, 5)) + "\">";
  h += "<input name=lon value=\"" + (isnan(cfg.lon) ? String() : String(cfg.lon, 5)) + "\">";
  h += "Gust alert, knots (WIND mode)<input name=gust value=" + String(cfg.gustKn) + ">";
  h += "<input type=submit value=Save></form><p>Firmware " FW_VERSION ", BLE links: " + String(bleConns) +
       ", WiFi: " + (WiFi.status() == WL_CONNECTED ? WiFi.localIP().toString() : String("off")) + "</p>";
  web.send(200, "text/html", h);
}
void handleSave() {
  const char *keys[] = {"ssid", "feed", "feedsec", "lat", "lon", "gust"};
  for (auto k : keys) if (web.hasArg(k)) setConfig(k, web.arg(k));
  if (web.arg("pass").length()) setConfig("pass", web.arg("pass"));
  if (web.hasArg("prof")) setProfile(web.arg("prof").toInt());
  web.sendHeader("Location", "/"); web.send(303);
  feedTry = 0; wx.tryAt = 0;
  WiFi.disconnect(); if (cfg.ssid.length()) WiFi.begin(cfg.ssid.c_str(), cfg.pass.c_str());
}

void wifiBegin() {
  WiFi.mode(WIFI_AP_STA);
  String ap = "WatchLink-setup-" + WiFi.macAddress().substring(12); ap.replace(":", "");
  WiFi.softAP(ap.c_str());            // always on: join it and open http://192.168.4.1
  apMode = true;
  if (cfg.ssid.length()) WiFi.begin(cfg.ssid.c_str(), cfg.pass.c_str());
  WiFi.setSleep(true);                // required when WiFi and BLE run together
  web.on("/", handleRoot);
  web.on("/save", HTTP_POST, handleSave);
  web.begin();
  Serial.printf("setup WiFi %s -> http://192.168.4.1\n", ap.c_str());
}

// ---------------------------------------------------------------- main
String serialLine;
void setup() {
  Serial.begin(115200);
  delay(200);
  Serial.println("\nWatchLink " FW_VERSION);
  loadConfig();
  if (cfg.prof >= NPROF) cfg.prof = 0;
  inbox = xQueueCreate(16, sizeof(InFrame));
  wifiBegin();
  bleBegin();
}

void loop() {
  InFrame f;
  while (xQueueReceive(inbox, &f, 0) == pdTRUE) handleFrame(String(f.s));
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\n' || c == '\r') { if (serialLine.length()) handleFrame(serialLine); serialLine = ""; }
    else if (serialLine.length() < 120) serialLine += c;
  }
  web.handleClient();

  Profile &pr = profiles[cfg.prof];
  if (pr.needsWeather) fetchWeather();
  if (cfg.prof == 3) fetchFeed();

  static uint32_t lastRender = 0;
  static int lastProf = -1;
  if (millis() - lastRender > 1000 || lastProf != cfg.prof || resendAll) {
    lastRender = millis();
    Screen sc;
    int pages = pr.render(0, sc);           // page count first
    curPage = ((curPage % pages) + pages) % pages;
    if (curPage) { sc = Screen(); pr.render(curPage, sc); }
    sc.page = curPage; sc.pages = pages;
    if (lastProf != cfg.prof) { resendAll = true; lastProf = cfg.prof; }
    publish(sc);
  }
  pumpTx();
  delay(5);
}
