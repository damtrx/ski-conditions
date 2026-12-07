/*
 * Ski Conditions - SuuntoPlus device app (Suunto Vertical 2).
 *
 * The SkiBridge Android app finds the nearest ski resort by GPS, fetches its
 * conditions and sends them over BLE as short packets (max 20 bytes each):
 *
 *  Type 1  STATUS  [1, flags, liftsOpen, liftsTotal, runsOpen, runsTotal,
 *                   snowTop lo, hi, snowBase lo, hi, newSnow24h,
 *                   tempTop+100, tempBase+100, windTop km/h, WMO weather code,
 *                   dist lo, hi (units of 100 m), ageMin]
 *                  flags bit0 = live lift/run status known; unknown open counts are 255
 *  Type 2  NAME    [2, ascii bytes...] resort name, max 19 chars
 *  Type 3  MAP     [3, mapId, x lo, hi, y lo, hi] position on map<mapId>.png in
 *                  pixels (466 px frame); mapId 255 = no map, 65535 = off the map
 *
 * 255 / 65535 mean "unknown". The phone repeats all packets every 15 s.
 *
 * BLE event ids (from the Bosch eBike example): 100 connected,
 * 101 disconnected, 106 notification, 107 char registered, 109 notify enabled.
 */

var SIMULATE = false;   // true: show Bansko sample data without a phone

var state, connection, registered, ext;
var d, nm, nameVer;
var WAIT = 99, READY = 10;

var u16 = function(a, i) { return a[i] | (a[i + 1] << 8); };
var opt8 = function(v) { return v === 255 ? undefined : v; };
var opt16 = function(v) { return v === 65535 ? undefined : v; };
var tempK = function(v) { return v === 255 ? undefined : v - 100 + 273.15; };

var parsePacket = function(a) {
  var i, s;
  if (!a || a.length < 1) return;
  if (a[0] === 1 && a.length >= 18) {
    d.statusKnown = a[1] & 1;
    d.liftsOpen = opt8(a[2]);  d.liftsTotal = opt8(a[3]);
    d.runsOpen = opt8(a[4]);   d.runsTotal = opt8(a[5]);
    d.snowTop = opt16(u16(a, 6)); d.snowBase = opt16(u16(a, 8));
    d.newSnow = opt8(a[10]);
    d.tempTopK = tempK(a[11]); d.tempBaseK = tempK(a[12]);
    d.windTop = opt8(a[13]);   d.wx = opt8(a[14]);
    d.distKm10 = opt16(u16(a, 15));
    d.ageMin = opt8(a[17]);
    d.hasData = 1;
  } else if (a[0] === 2) {
    s = '';
    for (i = 1; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); }
    if (s !== nm) { nm = s; nameVer++; }
  } else if (a[0] === 3 && a.length >= 6) {
    d.mapId = opt8(a[1]);
    d.dotX = opt16(u16(a, 2));
    d.dotY = opt16(u16(a, 4));
  }
};

var ble = function(charId, eventId, data) {
  switch (eventId) {
    case 100: state = registered ? 4 : 1; break;
    case 107: registered = 1; state = 4; break;
    case 101: state = 5; break;
    case 109: state = 6; break;
    case 106: parsePacket(data); break;
  }
};

var loadExt = function(ix) {
  ext = undefined;
  ext = evalFile('{file_path}/ext' + ix + '.js');
};

var writeOut = function(output) {
  output.hasData = d.hasData;
  output.statusKnown = d.statusKnown;
  output.liftsOpen = d.liftsOpen;
  output.liftsTotal = d.liftsTotal;
  output.runsOpen = d.runsOpen;
  output.runsTotal = d.runsTotal;
  output.snowTop = d.snowTop;
  output.snowBase = d.snowBase;
  output.newSnow = d.newSnow;
  output.tempTopK = d.tempTopK;
  output.tempBaseK = d.tempBaseK;
  output.windTop = d.windTop;
  output.wx = d.wx;
  output.distKm10 = d.distKm10;
  output.ageMin = d.ageMin;
  output.mapId = d.mapId === undefined ? 255 : d.mapId;
  output.dotX = d.dotX === undefined ? -1 : d.dotX;
  output.dotY = d.dotY === undefined ? -1 : d.dotY;
  output.name = nm;
  output.nameVer = nameVer;
};

var simulate = function(output) {
  parsePacket([1, 1, 11, 14, 17, 26, 0x96, 0, 0x50, 0, 12, 92, 97, 28, 73, 4, 0, 3]);
  parsePacket([2, 66, 65, 78, 83, 75, 79]);  // "BANSKO"
  parsePacket([3, 0, 0xE9, 0, 0xF0, 0]);      // dot at 233,240 on map0
  output.con = 1;
  writeOut(output);
};

function onLoad(input, output) {
  state = 0; registered = 0; nameVer = 0; nm = '';
  d = { hasData: 0, statusKnown: 0 };
  output.con = 0;
  writeOut(output);
}

function evaluate(input, output) {
  if (SIMULATE) { simulate(output); return; }
  switch (state) {
    case 0: loadExt(1); connection = ext(ble); state = WAIT; break;
    case 1: loadExt(2); ext(connection); state = WAIT; break;
    case 4: appConn.enaCharNotf(connection, 0); state = WAIT; break;
    case 5: output.con = 0; state = WAIT; break;   // keep last data, mark offline
    case 6: output.con = 1; state = READY; break;
    case READY: writeOut(output); break;
  }
}

function getUserInterface() { return { template: 't' }; }

function getSummaryOutputs(input, output) {
  return [
    { id: 'lo', name: 'Lifts open', format: 'Count_Twodigits', value: output.liftsOpen },
    { id: 'ns', name: 'New snow cm', format: 'Count_Threedigits', value: output.newSnow }
  ];
}
