/*
 * Ski Conditions v3 - SuuntoPlus device app (Suunto Vertical 2). Phone-only: the SnowSlope-DEV app works
 * everything out and sends short BLE packets (max 20 bytes); this app only shows them. Kept small: all
 * SuuntoPlus apps share about 133 KB of JS memory, and when it runs out the watch drops apps and the link.
 *  5  NAV    [5, state 0/1 going/2 there, dist lo, hi, bearing/2, steps, 0 run/1 lift/2 road turn, next name]
 *  6  TARGET [6, name]
 *  7  CHAT   [7, "NAME: TEXT"]
 *  8  FRIEND [8, idx, count, dist lo, hi, bearing/2, age min, name]
 * 10  COURSE [10, friend course deg/2 or 255]
 * 11  WHERE  [11, "NAME|KIND"]
 * 12  MEET   [12, dist lo, hi (65535 none), bearing/2, group name]  group meeting point
 * Watch -> phone: [13] "Meet me here" (Up button); every 30 s [14, dist/10 lo, hi, ascent lo, hi, descent lo, hi] (exercise totals, m).
 * BLE events: 100 connected, 101 dropped, 106 data, 107 registered, 109 notify on, 110 notify failed, 112 connect failed.
 */
var state = 0, reg = 0, conn, ext, conOn = 0, tick = 0, downAt = -1, retryAt = 0, WAIT = 99;
var nav = { st: 0 }, tgt = '', where = '', msg = '', msgUntil = 0;
var meetReq = 0, meet = null, fr = null, frTick = -999, frCourse = -1, hdg = 0, err = '';

var str = function(a, i) { var s = ''; for (; i < a.length; i++) { if (a[i] > 31 && a[i] < 127) s += String.fromCharCode(a[i]); } return s; };
var parse = function(a) {
  var t = a && a[0], i;
  if (t === 5 && a.length >= 7) nav = { st: a[1], m: a[2] | (a[3] << 8), b: a[4] * 2, n: a[5], lift: a[6], nx: str(a, 7) };
  else if (t === 6) tgt = str(a, 1);
  else if (t === 11) where = str(a, 1);
  else if (t === 7) { msg = str(a, 1); msgUntil = tick + 60; }
  else if (t === 8 && a.length >= 7) { frTick = tick; fr = a[2] ? { n: str(a, 7), m: a[3] | (a[4] << 8), b: a[5] * 2, age: a[6] } : null; }
  else if (t === 12 && a.length >= 4) { i = a[1] | (a[2] << 8); meet = i === 65535 ? null : { m: i, b: a[3] * 2, n: str(a, 4) }; }
  else if (t === 10 && a.length >= 2) frCourse = a[1] === 255 ? -1 : a[1] * 2;
};

var ble = function(charId, ev, data) {
  if (ev === 100) state = reg ? 4 : 1;
  else if (ev === 107) { if (!reg) { reg = 1; state = 4; } }
  else if (ev === 101) state = 5;
  else if (ev === 112) state = 7;
  else if (ev === 109) state = 6;
  else if (ev === 110) state = 11;
  else if (ev === 106) { try { parse(data); } catch (e) { err = 'RX ' + e; } }
};
var loadExt = function(ix) { ext = undefined; ext = evalFile('{file_path}/ext' + ix + '.js'); };

// Screen: only changed values, at most 5 per second (bursts of UI calls seemed to make the watch drop the app).
var shown = {}, left = 0;
var T = function(id, v) { v = '' + v; if (shown[id] !== v && left > 0) { left--; shown[id] = v; setText(id, v); } };
var S = function(id, p, v) { var k = id + p; v = '' + v; if (shown[k] !== v && left > 0) { left--; shown[k] = v; setStyle(id, p, v); } };
var km = function(m) { return m >= 1000 ? (Math.round(m / 100) / 10) + ' KM' : (Math.round(m / 10) * 10) + ' M'; };
var clk = function(deg) { var h = Math.round((((deg % 360) + 360) % 360) / 30) % 12; return h === 0 ? 12 : h; };

var paint = function() {
  var w = where.split('|'), i, hr, on = msg && tick < msgUntil;
  T('#oncurm', on ? msg : (w[0] || (conOn ? 'PHONE LINKED' : 'WAITING FOR PHONE')));
  T('#onkind', on ? 'MESSAGE' : (w[1] || ' '));
  if (conOn && nav.st) {
    T('#onto', 'TO ' + tgt);
    T('#onnext', nav.st === 2 ? 'YOU ARE THERE' : (nav.lift === 1 ? 'LIFT ' : nav.lift === 2 ? '' : 'RUN ') + nav.nx);
    T('#ondist', nav.st === 2 ? ' ' : km(nav.m) + '  ' + ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'][Math.round(nav.b / 45) % 8]);
  } else if (conOn && meet) {   // no route: the group's meeting point, direction as a clock (12 = ahead)
    T('#onto', 'MEET ' + meet.n); T('#onnext', 'MEETING POINT'); T('#ondist', km(meet.m) + '  ' + clk(meet.b - hdg) + " O'CLOCK");
  } else { T('#onto', ' '); T('#onnext', 'NO ROUTE'); T('#ondist', ' '); }
  // friend page: ring = clock face, 12 = where the watch points; magenta = friend, red N = north
  var f = tick - frTick > 180 ? null : fr;   // keep the friend through short link drops
  hr = f ? clk(f.b - hdg) : 0;
  S('#knorth', 'left', Math.round(Math.sin(-hdg * Math.PI / 180) * 36 + 47) + '%');
  S('#knorth', 'top', Math.round(-Math.cos(-hdg * Math.PI / 180) * 36 + 46) + '%');
  for (i = 1; i <= 12; i++) S('#k' + i, 'background-color', i === hr ? '#FF3CF0' : '#3A3F4A');
  T('#fname', f ? f.n : 'NO FRIENDS');
  T('#fdist', f ? km(f.m) : ' ');
  i = f ? f.age : 0;
  T('#fclock', f ? hr + " O'CLOCK" + (i >= 254 ? '  4H+ AGO' : i >= 60 ? '  ' + Math.floor(i / 60) + 'H AGO' : i >= 2 ? '  ' + i + ' MIN AGO' : '') : (conOn ? 'NOBODY SHARING' : 'NO PHONE'));
  T('#fdbg', err ? ('' + err).substring(0, 28) : (f && frCourse >= 0 ? 'GOING ' + clk(frCourse - hdg) + " O'CLOCK" : ' '));
};

function onLoad(input, output) { output.con = 0; }

function evaluate(input, output) {
  tick++;
  left = 5;
  try { paint(); } catch (e) { err = 'UI ' + e; }
  if (conOn && tick % 30 === 15) { try { var a = Math.round((input.dist || 0) / 10), b = Math.round(input.asc || 0), c = Math.round(input.desc || 0);
    appConn.writeChar(conn, 1, [14, a & 255, (a >> 8) & 255, b & 255, (b >> 8) & 255, c & 255, (c >> 8) & 255]); } catch (e) { } }
  if (meetReq && conOn) { meetReq = 0; try { appConn.writeChar(conn, 1, [13]); msg = 'MEET ME HERE: SENDING'; } catch (e) { msg = 'MEET FAILED'; } msgUntil = tick + 8; }
  switch (state) {
    case 0: loadExt(1); conn = ext(ble); ext = undefined; state = WAIT; break;
    case 1: loadExt(2); ext(conn); ext = undefined; state = WAIT; break;
    case 4: appConn.enaCharNotf(conn, 0); state = WAIT; break;
    case 5: conOn = 0; output.con = 0; downAt = tick; state = WAIT; break;   // the system reconnects by itself
    case 11: retryAt = tick + 3; state = 12; break;
    case 12: if (tick >= retryAt) state = 4; break;
    case 7: conOn = 0; output.con = 0; retryAt = tick + 5; state = 8; break;
    case 8: if (tick >= retryAt) { reg = 0; state = 0; } break;
    // dropped and nothing came back for 20 s: start over
    case WAIT: if (!conOn && downAt >= 0 && tick - downAt > 20) { downAt = -1; reg = 0; state = 0; } break;
    case 6: downAt = -1; conOn = 1; output.con = 1; state = 10; break;   // con != 0 closes the watch's Searching view
  }
}

// Compass from t.html: event 1000 + degrees; event 13 = Up button (Meet me here)
function onEvent(input, output, eventId) { if (eventId >= 1000 && eventId < 1360) hdg = eventId - 1000; else if (eventId === 13) meetReq = 1; }

function getUserInterface() { return { template: 't' }; }
