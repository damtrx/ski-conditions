/*
 * WatchLink - generic SuuntoPlus device app (Suunto Vertical 2).
 * Shows whatever the WatchLink ESP32 bridge sends: a title, a big value, 4 tiles,
 * a status line and an alert. The ESP32 decides the content (ski, wind, feed, phone...).
 *
 * In  (notify, text): T:title  P:1/2  0:LABEL|VALUE|UNIT .. 5:...  A:alert
 * Out (write <= 20 bytes): G:lat*1e5,lon*1e5  E:altitude  H:heart rate  B:down  B:up
 * See ../PROTOCOL.md.
 *
 * BLE events: 100 connected, 101 disconnected, 104/105 write done/failed,
 * 106 notification, 107 char registered, 109 notify enabled.
 */

var SIMULATE = false;   // true: fake ESP32 frames for the simulator

var state, connection, regs, ext, ver, link, writing, outq, tick, lastGeo, sim;
var WAIT = 99, READY = 10;
var out;   // last output object (set every evaluate)

var toStr = function(a) {
  var i, s = '';
  for (i = 0; i < a.length; i++) { if (a[i] > 31) { s += String.fromCharCode(a[i] < 127 ? a[i] : 63); } }
  return s;
};
var toBytes = function(s) {
  var i, b = [];
  for (i = 0; i < s.length; i++) { if (i < 20) { b.push(s.charCodeAt(i) & 127); } }
  return b;
};

var frame = function(s, o) {
  var t, p;
  if (!s || s.length < 2) return;
  t = s.charAt(0); p = s.substring(2);
  if (t === 'T') o.title = p;
  else if (t === 'P') o.pg = p;
  else if (t === 'A') o.alert = p;
  else if (t >= '0') { if (t <= '5') { o['s' + t] = p; } }
  ver++; o.ver = ver;
};

var send = function(s) { if (outq.length < 8) outq.push(s); };

var ble = function(ch, e, data) {
  switch (e) {
    case 100: state = regs >= 2 ? 4 : 1; break;
    case 107: regs++; if (regs >= 2) state = 4; break;
    case 101: state = 5; break;
    case 109: state = 6; break;
    case 104: writing = 0; break;
    case 105: writing = 0; break;
    case 106: if (out) frame(toStr(data), out); break;
  }
};

var loadExt = function(ix) {
  ext = undefined;
  ext = evalFile('{file_path}/ext' + ix + '.js');
};

var simulate = function(o) {
  sim++;
  if (sim === 1) {
    frame('T:WIND', o); frame('P:1/2', o);
    frame('0:WIND|18|KN', o); frame('1:GUST|26|KN', o); frame('2:FROM|NNE|20', o);
    frame('3:AIR|14|C', o); frame('4:MAX GUST 6H|29|KN', o); frame('5:|UPDATED 2M AGO|', o);
  }
  if (sim === 10) frame('A:GUSTS 26 KN', o);
  if (sim === 16) frame('A:', o);
  if (sim === 20) sim = 0;
};

function onLoad(input, output) {
  state = 0; regs = 0; ver = 0; link = 0; writing = 0; outq = []; tick = 0; lastGeo = ''; sim = 0;
  output.title = 'WATCHLINK'; output.pg = '';
  output.s0 = 'ESP32|--|'; output.s1 = ''; output.s2 = ''; output.s3 = ''; output.s4 = '';
  output.s5 = '|SEARCHING...|'; output.alert = ''; output.link = 0; output.ver = 0;
}

function onEvent(input, output, eventId) {
  if (eventId === 3) send('B:down');
  else if (eventId === 4) send('B:up');
}

function evaluate(input, output) {
  var g, s;
  out = output;
  tick++;
  if (SIMULATE) { output.link = 2; simulate(output); return; }

  // Every 15 s: position (+ altitude, heart rate) to the bridge
  if (state === READY) {
    if (tick % 15 === 1) {
      g = input.geo;
      if (g) {
        if (g.latitude !== undefined) {
          if (g.latitude !== 0 || g.longitude !== 0) {
            s = 'G:' + Math.round(g.latitude / 100) + ',' + Math.round(g.longitude / 100);
            send(s);
            if (g.altitude !== undefined) send('E:' + Math.round(g.altitude));
          }
        }
      }
      if (input.hr !== undefined) send('H:' + Math.round(input.hr * 60));
    }
    if (!writing) {
      if (outq.length) { writing = 1; appConn.writeChar(connection, 1, toBytes(outq.shift())); }
    }
  }

  switch (state) {
    case 0: loadExt(1); connection = ext(ble); state = WAIT; break;
    case 1: loadExt(2); ext(connection); state = WAIT; break;
    case 4: appConn.enaCharNotf(connection, 0); state = WAIT; break;
    case 5: link = 0; output.link = 0; output.s5 = '|LINK LOST, RETRYING|'; output.ver = ++ver; writing = 0; state = WAIT; break;
    case 6: link = 2; output.link = 2; send('B:hello'); state = READY; break;
  }
}

function getUserInterface() { return { template: 't' }; }
