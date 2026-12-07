/*
 * Ski Conditions - SuuntoPlus sports app (Suunto Vertical 2), works on the watch alone.
 *
 * Piste map, your position, which run/lift you are on, and the way to a chosen lift,
 * from the watch GPS and the bundled ext3.js / ext<4+N>.js / map<N>.png
 * (made by tools/render_maps.py from OpenSkiMap data).
 * Weather comes from what the Suunto app syncs to the watch (/Weather/..., read in t.html).
 * No Bluetooth link: the phone link was dropped because the watch's device search
 * never accepted the phone it is already paired with.
 */

var SIMULATE = false;

var page = 0, currentTemplate = 't0', loads = 0;   // one template per page (t0/t1/t2)   // true: walk down a Bansko run without GPS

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

var navUpdate = function(lat, lon, output) {
  var id = pickResort(lat, lon), k, x, y, i, e, dist, best, bestI, lifts, hops, dists, t, nh, c, bx, by;
  if (id !== resId) {
    R = undefined; resId = id; curEl = -1;
    if (id >= 0) {
      R = loadData(4 + id);
      lifts = '';
      for (i = 0; i < R.lifts.length; i++) { lifts += (i ? '|' : '') + R.e[R.lifts[i]][1]; }
      output.liftNames = lifts;
    } else {
      output.liftNames = '';
    }
    output.mapId = id < 0 ? 255 : id;
    if (R) {
      output.liftsTotal = R.lifts.length; output.runsTotal = R.e.length - R.lifts.length;
      output.away = ''; output.name = idx[id][1];
    } else {
      output.liftsTotal = undefined; output.runsTotal = undefined;
    }
  }
  if (!R) { nearest(lat, lon, output); }
  if (!R) { output.dot = -1; output.cur = 'NO MAP HERE|'; output.navVer = (output.navVer || 0) + 1; return; }

  k = Math.cos(R.c[0] * Math.PI / 180);
  x = (lon - R.c[1]) * k * 111320;
  y = (lat - R.c[0]) * 111320;
  i = Math.round(233 + x / R.mpp); e = Math.round(233 - y / R.mpp);
  output.dot = (i < 0 || e < 0 || i > 465 || e > 465) ? -1 : i * 1000 + e;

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
  // Back from a screen reload? Take the page from the outputs if they survived.
  if (output.page >= 0 && output.page < 3) { page = output.page; currentTemplate = ['t0', 't1', 't2'][page]; }
  loads = (loads || 0) + 1; output.loads = loads;
  if (output.downs === undefined) { output.downs = 0; }
  if (output.page === undefined) { output.page = 0; }
  resId = -2; tick = 0; curEl = -1;
  output.name = 'SKI CONDITIONS'; output.away = 'WAITING FOR GPS';
  output.mapId = 255; output.dot = -1;
  output.cur = 'WAITING FOR GPS|';
  output.hops = ''; output.liftDist = ''; output.liftNames = '';
  output.navVer = 0;
  output.tgt = 0;
}

function evaluate(input, output) {
  var g, lat, lon;
  tick++;
  if (SIMULATE) {
    lat = 41.77366 + (tick % 120) / 120 * 0.00739; lon = 23.43837 - (tick % 120) / 120 * 0.00057;  // down ALBERTO TOMBA
    if (tick % 2 === 0) navUpdate(lat, lon, output);
    return;
  }
  // Watch GPS: latitude/longitude are degrees * 1e7
  g = input.geo;
  if (g && g.latitude !== undefined && (g.latitude !== 0 || g.longitude !== 0) && tick % 2 === 0) {
    lat = g.latitude / 1e7; lon = g.longitude / 1e7;
    if (lat !== lastLat || lon !== lastLon || resId === -2) {
      lastLat = lat; lastLon = lon;
      navUpdate(lat, lon, output);
    }
  }
}

// Lap button (middle right): next page. The system button event, so it works even when the
// watch keeps Down for itself during an exercise. (Also marks a lap - one per run is handy.)
// One template per page; switching = unload the screen so getUserInterface runs again
// (Suunto's MultiView / TemplateLayout2Views examples).
var nextPage = function(output) {
  page = (page + 1) % 3;
  output.page = page;                 // also kept as an output, in case the reload restarts this script
  output.downs = (output.downs || 0) + 1;
  currentTemplate = ['t0', 't1', 't2'][page];
  unload('_cm');
};

function onLap(input, output) { nextPage(output); }

// Buttons and taps from t.html: 3 = Down (next page), 5 = tap (next lift on the route page, else next page)
function onEvent(input, output, eventId) {
  if (eventId === 3 || (eventId === 5 && page !== 2)) {
    nextPage(output);
  } else if (eventId === 5) {
    output.tgt = (output.tgt || 0) + 1;
  }
}

function getUserInterface() {
  return {
    template: currentTemplate
  };
}
