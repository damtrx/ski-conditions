/*
 * Ski Conditions - SuuntoPlus device app (Suunto Vertical 2).
 *
 * On the watch alone: piste map, your position, which run/lift you are on, the way to a
 * chosen lift (watch GPS + bundled ext3.js / ext<4+N>.js / map<N>.png), weather from the
 * Suunto app sync (/Weather/..., read in t.html).
 * From the SnowSlope-DEV phone app over BLE (packets max 20 bytes):
 *  Type 1  STATUS  [1, flags, liftsOpen, liftsTotal, runsOpen, runsTotal,
 *                   snowTop lo, hi, snowBase lo, hi, newSnow24h,
 *                   tempTop+100, tempBase+100, windTop km/h, WMO weather code,
 *                   dist lo, hi (100 m), ageMin]   255 / 65535 = unknown
 *  Type 2  NAME    [2, ascii...] resort name
 *  Type 4  AVAL    [4, danger level 1..5 or 255, trend, ageHours]
 * BLE event ids: 100 connected, 101 disconnected, 106 notification,
 * 107 char registered, 109 notify enabled.
 */

var SIMULATE = false;   // true: Bansko sample phone data + walk down a run without GPS

var state, connection, registered, ext, d, nm, conOn;
var msgText = '', msgUntil = 0;
var fr = [], frCount = 0, frTick = -999;   // nearest friends from the phone (type 8)   // newest chat message from a friend, shown ~60 s
var WAIT = 99, READY = 10, RETRY = 8, retryAt = 0, downAt = -1;
var mapLifts, mapRuns;

var u16 = function(a, i) { return a[i] | (a[i + 1] << 8); };
var opt8 = function(v) { return v === 255 ? undefined : v; };
var opt16 = function(v) { return v === 65535 ? undefined : v; };
var tC = function(v) { return v === 255 ? undefined : v - 100; };

var frCourse = -1;
var hdg = 0, hdSrc = 'NONE', evHd = -1, hdRaw, errText = '';
var rxN = 0, rx8 = 0, phLat, phLon, gpsTick = -999;   // phone position (type 9), last own GPS fix
var i32 = function(a, i) { return a[i] | (a[i + 1] << 8) | (a[i + 2] << 16) | (a[i + 3] << 24); };   // packets received, friend packets received (shown on the friends page)
var parsePacket = function(a) {
  var i, s, nf, k;
  if (!a || a.length < 1) return;
  rxN++;
  if (a[0] === 1 && a.length >= 18) {
    d.statusKnown = a[1] & 1;
    d.liftsOpen = opt8(a[2]);  d.liftsTotal = opt8(a[3]);
    d.runsOpen = opt8(a[4]);   d.runsTotal = opt8(a[5]);
    d.snowTop = opt16(u16(a, 6)); d.snowBase = opt16(u16(a, 8));
    d.newSnow = opt8(a[10]);
    d.tTop = tC(a[11]); d.tBase = tC(a[12]);
    d.windTop = opt8(a[13]);
    d.hasData = 1;
  } else if (a[0] === 5 && a.length >= 7) {
    // route from the phone: state, distance m, bearing/2, steps left, kind, next step name
    d.navState = a[1]; d.navDist = u16(a, 2); d.navBrg = a[4] * 2; d.navSteps = a[5]; d.navLift = a[6];
    s = '';
    for (i = 7; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); }
    d.navNext = s;
  } else if (a[0] === 6) {
    s = '';
    for (i = 1; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); }
    d.navTgt = s;
  } else if (a[0] === 8 && a.length >= 7) {   // friend: idx, count, dist, bearing/2, age min, name
    rx8++; frCount = a[2]; frTick = tick || 0;
    if (frCount === 0) { fr = []; return; }
    s = '';
    for (i = 7; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); }
    nf = [];
    for (k = 0; k < frCount; k++) { nf.push(k === a[1] ? { n: s, m: u16(a, 3), b: a[5] * 2, age: a[6] } : fr[k]); }
    fr = nf;
  } else if (a[0] === 10 && a.length >= 2) {   // friend's course, deg/2 (255 unknown)
    frCourse = a[1] === 255 ? -1 : a[1] * 2;
  } else if (a[0] === 9 && a.length >= 9) {   // phone position
    phLat = i32(a, 1) / 1e7; phLon = i32(a, 5) / 1e7;
  } else if (a[0] === 7) {   // chat message "NAME: TEXT"
    s = '';
    for (i = 1; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); }
    msgText = s; msgUntil = (tick || 0) + 60;
  } else if (a[0] === 2) {
    s = '';
    for (i = 1; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); }
    nm = s;
  }
};

var ble = function(charId, eventId, data) {
  switch (eventId) {
    case 100: state = registered ? 4 : 1; break;
    case 107: registered = 1; state = 4; break;
    case 101: state = 5; break;
    case 112: state = 7; break;   // connect failed: try again shortly
    case 109: state = 6; break;
    case 110: state = 11; break;   // enabling notifications failed: try again shortly
    case 106: try { parsePacket(data); } catch (e) { errText = 'RX ' + e; } break;
  }
};

var loadExt = function(ix) {
  ext = undefined;
  ext = evalFile('{file_path}/ext' + ix + '.js');
};

// Phone data (when linked) overrides the counts from the bundled map.
// "NAME|DIST|CLOCK|AGE;..." nearest first. CLOCK 1..12 = direction like a clock face, 12 = straight ahead
// (relative to the watch heading; north-up when there is no heading).
var friendsOut = function(input, output) {
  var out = [], i, f, h = input.hd, rel, hr, dist;
  hdRaw = h;
  // compass: the app input first, else what the screen read from /Fusion/Heading (event 1000 + degrees)
  if (evHd >= 0) { hdg = evHd; hdSrc = 'EV'; }
  else if (typeof h === 'number' && !isNaN(h)) { hdg = h * 180 / Math.PI; hdSrc = 'IN'; }
  else { hdg = 0; hdSrc = 'NONE'; }
  // never an empty string ('#' + link counters when nobody is near): empty outputs may not reach the template
  var dbg = '#LINK ' + conOn + '  RX ' + rxN + '  FR ' + rx8 + '/' + frCount + '  ' + ((tick || 0) - frTick) + 'S';
  if ((tick || 0) - frTick > 180) { output.fr = dbg; return; }   // keep the last friend through short link drops
  for (i = 0; i < fr.length; i++) {
    f = fr[i]; if (!f) continue;
    rel = f.b - hdg;
    hr = Math.round((((rel % 360) + 360) % 360) / 30) % 12; if (hr === 0) hr = 12;
    dist = f.m >= 1000 ? (Math.round(f.m / 100) / 10) + ' KM' : (Math.round(f.m / 10) * 10) + ' M';
    out.push(f.n + '|' + dist + '|' + hr + '|' + f.age);
  }
  output.fr = out.length ? out.join(';') : dbg;
};

var writePhone = function(output) {
  var ph = d.hasData;
  output.link = conOn ? (ph ? 2 : 1) : 0;
  if (d.liftsOpen !== undefined) output.lifts = d.liftsOpen + '/' + (d.liftsTotal !== undefined ? d.liftsTotal : mapLifts);
  else output.lifts = mapLifts === undefined ? '--' : '' + mapLifts;
  if (d.runsOpen !== undefined) output.runs = d.runsOpen + '/' + (d.runsTotal !== undefined ? d.runsTotal : mapRuns);
  else output.runs = mapRuns === undefined ? '--' : '' + mapRuns;
  output.snow = (ph && d.snowTop !== undefined) ? d.snowTop + (d.snowBase !== undefined ? '/' + d.snowBase : '') : '';
  output.nsnow = (ph && d.newSnow !== undefined) ? '' + d.newSnow : '';
  // "top|base|wind", empty when the phone has no weather: the page then shows the watch forecast
  output.temps = (ph && d.tTop !== undefined) ? d.tTop + '|' + (d.tBase !== undefined ? d.tBase : '--') + '|' + (d.windTop !== undefined ? d.windTop : '') : '';
  // "TARGET|NEXT STEP|DISTANCE|DIRECTION|STEPS" from the phone, '' when it has no route
  if (conOn && d.navState) {
    var dirs = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'], m = d.navDist;
    output.pnav = (d.navTgt || '') + '|' + (d.navState === 2 ? 'YOU ARE THERE' : (d.navLift ? 'LIFT ' : 'RUN ') + d.navNext) + '|' +
      (d.navState === 2 ? '' : (m >= 1000 ? (Math.round(m / 100) / 10) + ' KM' : m + ' M')) + '|' +
      (d.navState === 2 ? '' : dirs[Math.round(d.navBrg / 45) % 8]) + '|' + d.navSteps;
  } else { output.pnav = ''; }
  output.ph = conOn ? (ph ? 'LIVE FROM PHONE' : 'PHONE LINKED') : 'NO PHONE';
  if (msgText && (tick || 0) < msgUntil) { output.ph = msgText; output.link = 3; }
  if (!R && nm) output.name = nm;
};

var idx, R, resId, tick, curEl, lastLat, lastLon;
var JOIN_M = 45;            // closer than this to a run/lift = on it

// ---- position ---------------------------------------------------------------

// Data files are ext3.js (resort index) and ext<4+id>.js (runs/lifts/routing), each
// "function(){return {...};}" because only ext<N>.js files get packed.
var loadData = function(n) {
  var f = evalFile('{file_path}/ext' + n + '.js');
  return typeof f === 'function' ? f() : f;
};

var pickResort = function(lat, lon) {
  var i, m;
  if (!idx) { idx = loadData(3); }
  for (i = 0; i < idx.length; i++) {
    m = idx[i];   // [id, name, north, south, west, east]
    if (lat <= m[2] && lat >= m[3] && lon >= m[4] && lon <= m[5]) return m[0];
  }
  return -1;
};

// Not inside a mapped resort: name the nearest one and how far it is.
var nearest = function(lat, lon, output) {
  var i, m, la, lo, dx, dy, dd, best = 1e12, bi = -1;
  for (i = 0; i < idx.length; i++) {
    m = idx[i]; la = (m[2] + m[3]) / 2; lo = (m[4] + m[5]) / 2;
    dy = (lat - la) * 111.32; dx = (lon - lo) * 111.32 * Math.cos(lat * Math.PI / 180);
    dd = Math.sqrt(dx * dx + dy * dy);
    if (dd < best) { best = dd; bi = i; }
  }
  if (bi >= 0) { output.name = idx[bi][1]; output.away = Math.round(best) + ' KM AWAY'; }
};

var segDist = function(px, py, c) {
  var i, ax, ay, dx, dy, l2, u, ex, ey, dd, best = 1e12;
  for (i = 0; i + 3 < c.length; i += 2) {
    ax = c[i]; ay = c[i + 1]; dx = c[i + 2] - ax; dy = c[i + 3] - ay;
    l2 = dx * dx + dy * dy; if (l2 === 0) l2 = 1;
    u = ((px - ax) * dx + (py - ay) * dy) / l2;
    if (u < 0) u = 0; if (u > 1) u = 1;
    ex = px - ax - u * dx; ey = py - ay - u * dy;
    dd = ex * ex + ey * ey;
    if (dd < best) best = dd;
  }
  return Math.sqrt(best);
};

// Screen points (x,y;...) along a run/lift, at most 12, to highlight it on the map
var trace = function(el) {
  var c, n, k, i, j, out = '';
  if (el < 0 || !R) return '';
  c = R.e[el][3]; n = c.length / 2;
  k = n > 12 ? 12 : n;
  for (j = 0; j < k; j++) {
    i = k > 1 ? Math.round(j * (n - 1) / (k - 1)) : 0;
    out += (j ? ';' : '') + Math.round(233 + c[2 * i] / R.mpp) + ',' + Math.round(233 - c[2 * i + 1] / R.mpp);
  }
  return out;
};

var navUpdate = function(lat, lon, output) {
  var id = pickResort(lat, lon), k, x, y, i, e, dist, best, bestI, lifts, hops, dists, t, nh, c, bx, by;
  if (id !== resId) {
    R = undefined; resId = id; curEl = -1
    if (id >= 0) {
      R = loadData(4 + id);
      lifts = '';
      for (i = 0; i < R.lifts.length; i++) { lifts += (i ? '|' : '') + R.e[R.lifts[i]][1]; }
      output.liftNames = lifts;
    } else {
      output.liftNames = '';
    }
    if (R) {
      mapLifts = R.lifts.length; mapRuns = R.e.length - R.lifts.length;
      output.away = ''; output.name = idx[id][1];
    } else {
      mapLifts = undefined; mapRuns = undefined;
    }
    writePhone(output);
  }
  if (!R) { nearest(lat, lon, output); }
  if (!R) { output.cur = 'NO RESORT|' + (output.away || ''); output.navVer = (output.navVer || 0) + 1; return; }

  k = Math.cos(R.c[0] * Math.PI / 180);
  x = (lon - R.c[1]) * k * 111320;
  y = (lat - R.c[0]) * 111320;
  i = Math.round(233 + x / R.mpp); e = Math.round(233 - y / R.mpp);
  

  // Which run / lift am I on? Prefer staying on the current one.
  best = 1e12; bestI = -1;
  for (i = 0; i < R.e.length; i++) {
    dist = segDist(x, y, R.e[i][3]);
    if (i === curEl) dist -= 15;
    if (dist < best) { best = dist; bestI = i; }
  }
  if (best > JOIN_M) bestI = -1;
  curEl = bestI;
  if (curEl >= 0) {
    e = R.e[curEl];
    output.cur = e[1] + '|' + (e[0] === 'L' ? 'LIFT' : (e[2] ? e[2].toUpperCase() : 'RUN'));
  } else {
    output.cur = 'OFF PISTE|';
  }

  // For every lift: next step and straight-line distance to its bottom station.
  hops = ''; dists = '';
  for (t = 0; t < R.lifts.length; t++) {
    c = R.e[R.lifts[t]][3];
    bx = c[0] - x; by = c[1] - y;
    dists += (t ? ',' : '') + Math.round(Math.sqrt(bx * bx + by * by));
    nh = curEl >= 0 ? R.nh[curEl][t] : -1;
    if (curEl < 0) e = 'GET ON A RUN';
    else if (curEl === R.lifts[t]) e = 'ON THIS LIFT';
    else if (nh < 0) e = 'NO ROUTE';
    else e = (R.e[nh][0] === 'L' ? 'LIFT ' : 'RUN ') + R.e[nh][1];
    hops += (t ? '|' : '') + e;
  }
  output.hops = hops;
  output.liftDist = dists;
  output.navVer = (output.navVer || 0) + 1;
};


function onLoad(input, output) {
  state = 0; registered = 0; nm = ''; conOn = 0; output.con = 0;
  d = { hasData: 0, statusKnown: 0 };
  resId = -2; tick = 0; curEl = -1;
  output.name = 'SKI CONDITIONS'; output.away = 'WAITING FOR GPS';
  output.cur = 'WAITING FOR GPS|';
  output.hops = ''; output.liftDist = ''; output.liftNames = '';
  output.navVer = 0;
  output.tgt = 0;
  writePhone(output);
}

// Writes the screen texts straight from here (the Live.tau app does this: setText in main.js). On the real watch the
// template never got our output values, so this is the path that does not depend on them. Texts only; the template
// keeps the paging. Wrapped in try so a screen problem never breaks the phone link.
var lastHrDot = 0;
// Only touch the screen when a value really changed (like Live.tau): fewer UI calls per update.
// At most UI_BUDGET screen changes per second: a burst of changes (right after the phone links, or a new friend)
// seemed to make the watch drop the app and its link. What is skipped gets done on the next seconds.
var shown = {}, styled = {}, uiLeft = 0, UI_BUDGET = 5;
var T = function(id, v) { v = '' + v; if (shown[id] !== v && uiLeft > 0) { uiLeft--; shown[id] = v; setText(id, v); } };
var S = function(id, p, v) { var k = id + p; v = '' + v; if (styled[k] !== v && uiLeft > 0) { uiLeft--; styled[k] = v; setStyle(id, p, v); } };
var paint = function(output) {
  var p, q, f, L, i, hr, km = function(m) { return m >= 1000 ? (Math.round(m / 100) / 10) + ' KM' : m + ' M'; };
  T('#rname', output.name || 'SKI CONDITIONS');
  T('#away', output.away || ' ');
  T('#lifts', output.lifts || '--'); T('#runs', output.runs || '--');
  T('#snow', output.snow || '--'); T('#nsnow', output.nsnow || '--');
  T('#ph', output.ph || ' ');
  p = (output.temps || '').split('|');
  if (p.length > 1) { T('#ttop', p[0]); T('#tbase', p[1]); T('#wind', p[2] ? 'WIND TOP ' + p[2] + ' KM/H' : ' '); }
  // phone temperatures, else the watch's own forecast (NOW / IN 3H)
  i = p.length > 1;
  T('#ltop', i ? 'TOP \u00B0C' : 'NOW \u00B0C'); T('#lbase', i ? 'BASE \u00B0C' : 'IN 3H \u00B0C');
  S('#ttop', 'left', i ? '8%' : '2000px'); S('#tbase', 'left', i ? '50%' : '2000px'); S('#wind', 'left', i ? '20%' : '2000px');
  S('#wnow', 'left', i ? '2000px' : '8%'); S('#w3h', 'left', i ? '2000px' : '50%'); S('#wtype', 'left', i ? '2000px' : '20%');
  S('#ph', 'color', output.link === 3 ? '#FF3CF0' : output.link === 2 ? '#00D7FF' : (output.link === 1 ? '#FFD400' : '#888888'));
  p = (output.cur || '|').split('|');
  T('#oncur', ' '); T('#oncurm', p[0] || ' ');
  T('#onkind', p[1] || ' ');
  T('#navcur', p[0] || ' '); T('#navkind', p[1] || ' ');
  if (output.pnav) {
    q = output.pnav.split('|');
    T('#onto', 'TO ' + q[0]); T('#onnext', q[1] || ' '); T('#ondist', q[2] ? q[2] + '  ' + q[3] : ' ');
    T('#tnum', 'ROUTE FROM PHONE' + (q[4] ? '  ' + q[4] + ' STEPS' : '')); T('#tgt', q[0] || ' '); T('#hop', q[1] || ' ');
    T('#tdist', q[2] ? q[2] + '  ' + q[3] : ' ');
  } else if (!output.liftNames) {
    T('#onto', ' '); T('#onnext', 'NO LIFTS HERE'); T('#ondist', ' ');
    T('#tgt', 'NO LIFTS HERE'); T('#hop', ' '); T('#tdist', ' '); T('#tnum', ' ');
  } else {
    L = output.liftNames.split('|'); i = (output.tgt || 0) % L.length;
    T('#onto', 'TO LIFT ' + L[i]); T('#onnext', (output.hops || '').split('|')[i] || ' ');
    q = parseInt((output.liftDist || '').split(',')[i], 10);
    T('#ondist', isNaN(q) ? ' ' : km(q));
    T('#tnum', 'LIFT ' + (i + 1) + '/' + L.length + '  TAP = NEXT'); T('#tgt', L[i]);
    T('#hop', (output.hops || '').split('|')[i] || ' '); T('#tdist', isNaN(q) ? ' ' : km(q) + ' TO LIFT');
  }
  f = (output.fr && output.fr.charAt(0) !== '#') ? output.fr.split(';') : [];
  q = f.length ? f[0].split('|') : null;
  hr = q ? parseInt(q[2], 10) : 0;
  // every dot every time (cheap, and a missed update can't leave the wrong one lit)
  var clk = function(deg) { var h = Math.round((((deg % 360) + 360) % 360) / 30) % 12; return h === 0 ? 12 : h; };
  var nh = clk(-hdg);   // north, relative to where the watch points
  for (i = 1; i <= 12; i++) { S('#k' + i, 'background-color', i === hr ? '#FF3CF0' : (i === nh ? '#00D7FF' : '#3A3F4A')); }
  S('#knorth', 'left', (Math.sin(-hdg * Math.PI / 180) * 36 + 50 - 3) + '%');
  S('#knorth', 'top', (-Math.cos(-hdg * Math.PI / 180) * 36 + 50 - 4) + '%');
  lastHrDot = hr;
  T('#fname', q ? q[0] : 'NO FRIENDS');
  T('#fdist', q ? q[1] : ' ');
  i = q ? parseInt(q[3], 10) : 0;   // age in minutes (254 = 4 h or more)
  T('#fclock', q ? hr + " O'CLOCK" + (i >= 254 ? '  4H+ AGO' : i >= 60 ? '  ' + Math.floor(i / 60) + 'H AGO' : i >= 2 ? '  ' + i + ' MIN AGO' : '') : 'NOBODY SHARING');
  T('#fdbg', errText ? ('' + errText).substring(0, 28) : (q && frCourse >= 0 ? 'GOING ' + clk(frCourse - hdg) + " O'CLOCK" : ' '));
  // one friend only (the picked one, else the nearest)
};

function evaluate(input, output) {
  var g, lat, lon;
  tick++;
  if (SIMULATE) {
    parsePacket([1, 1, 11, 14, 17, 26, 0x96, 0, 0x50, 0, 12, 92, 97, 28, 73, 4, 0, 3]);
    conOn = 1;
    lat = 41.77366 + (tick % 120) / 120 * 0.00739; lon = 23.43837 - (tick % 120) / 120 * 0.00057;  // down ALBERTO TOMBA
    if (tick % 2 === 0) navUpdate(lat, lon, output);
    writePhone(output);
    if (tick === 1) { parsePacket([8, 0, 2, 0x40, 1, 30, 1, 65, 78, 65]); parsePacket([8, 1, 2, 0xB0, 4, 120, 4, 73, 86, 79]); }
    frTick = tick; friendsOut(input, output);
    return;
  }
  // Watch GPS: latitude/longitude are degrees * 1e7. Every step in try: one error must not freeze the screen or the link.
  try {
  g = input.geo;
  if (g && g.latitude !== undefined && (g.latitude !== 0 || g.longitude !== 0) && tick % 2 === 0) {
    lat = g.latitude / 1e7; lon = g.longitude / 1e7; gpsTick = tick;
    if (lat !== lastLat || lon !== lastLon || resId === -2) {
      lastLat = lat; lastLon = lon;
      navUpdate(lat, lon, output);
    }
  }
  // no own fix for 10 s: use the phone's position
  if (tick - gpsTick > 10 && conOn && phLat !== undefined && tick % 10 === 0 &&
      (resId === -2 || lastLat === undefined || Math.abs(phLat - lastLat) + Math.abs(phLon - lastLon) > 0.0005)) {   // ~50 m, at most every 10 s
    lastLat = phLat; lastLon = phLon;
    navUpdate(phLat, phLon, output);
  }
  } catch (e) { errText = 'NAV ' + e; }
  try { friendsOut(input, output); } catch (e) { errText = 'FR ' + e; }
  uiLeft = UI_BUDGET;
  try { paint(output); } catch (e) { errText = 'UI ' + e; }
  // Phone link (SnowSlope-DEV)
  switch (state) {
    case 0: loadExt(1); connection = ext(ble); state = WAIT; break;
    case 1: loadExt(2); ext(connection); state = WAIT; break;
    case 4: appConn.enaCharNotf(connection, 0); state = WAIT; break;
    case 5: conOn = 0; output.con = 0; writePhone(output); downAt = tick; state = WAIT; break;   // the system reconnects by itself
    case 11: retryAt = tick + 3; state = 12; break;
    case 12: if (tick >= retryAt) state = 4; break;
    case 7: conOn = 0; output.con = 0; writePhone(output); retryAt = tick + 5; state = RETRY; break;
    case RETRY: if (tick >= retryAt) { registered = 0; state = 0; } break;
    // dropped and nothing came back for 20 s (the phone saw reconnects without a subscribe): start over
    case WAIT: if (!conOn && downAt >= 0 && tick - downAt > 20) { downAt = -1; registered = 0; state = 0; } break;
    case 6: downAt = -1; conOn = 1; output.con = 1; writePhone(output); state = READY; break;   // con != 0 closes the watch's Searching view
    case READY: if (tick % 5 === 0) writePhone(output); break;
  }
}

// Events from t.html: 5 = tap on the route page (next lift)
function onEvent(input, output, eventId) {
  if (eventId === 5) { output.tgt = (output.tgt || 0) + 1; }
  if (eventId >= 1000 && eventId < 1360) { evHd = eventId - 1000; }
}

function getUserInterface() { return { template: 't' }; }
