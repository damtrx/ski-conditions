// SnowSlope-DEV: push a notification to everyone in a chat when a new message arrives.
// Tokens: tokens/{uid} {t: [FCM tokens]} written by the app. Data-only, high priority: the app builds the notification.
const functions = require("firebase-functions/v1");
const admin = require("firebase-admin");
admin.initializeApp();

exports.chatPush = functions.region("europe-west1").firestore
  .document("groups/{code}/messages/{id}")
  .onCreate(async (snap, ctx) => {
    const m = snap.data() || {};
    const code = ctx.params.code;
    const db = admin.firestore();
    const g = (await db.doc(`groups/${code}`).get()).data() || {};
    if (g.declined) return;
    const to = (g.members || []).filter((u) => u && u !== m.uid);
    if (!to.length) return;
    const docs = await db.getAll(...to.map((u) => db.doc(`tokens/${u}`)));
    const owner = {};
    const tokens = [];
    docs.forEach((d) => (d.get("t") || []).forEach((t) => { owner[t] = d.id; tokens.push(t); }));
    if (!tokens.length) return;
    const groupName = g.dm ? "" : String(g.name || "");
    const res = await admin.messaging().sendEachForMulticast({
      tokens,
      android: { priority: "high", ttl: 6 * 3600 * 1000 },
      data: {
        code, uid: String(m.uid || ""), name: String(m.name || "?").slice(0, 30), text: String(m.text || "").slice(0, 500),
        ts: String(m.ts || Date.now()), dm: g.dm ? "1" : "0", group: groupName,
      },
    });
    // forget tokens of uninstalled apps
    const dead = {};
    res.responses.forEach((r, i) => {
      const c = r.error && r.error.code;
      if (c === "messaging/registration-token-not-registered" || c === "messaging/invalid-registration-token") {
        (dead[owner[tokens[i]]] = dead[owner[tokens[i]]] || []).push(tokens[i]);
      }
    });
    await Promise.all(Object.entries(dead).map(([u, l]) =>
      db.doc(`tokens/${u}`).update({ t: admin.firestore.FieldValue.arrayRemove(...l) })));
  });

// A moderator added or removed someone (groups/{code}.act changed): tell those people.
exports.memberPush = functions.region("europe-west1").firestore
  .document("groups/{code}")
  .onUpdate(async (chg, ctx) => {
    const a = chg.before.data() || {}, b = chg.after.data() || {};
    if (b.dm) return;
    const db = admin.firestore();
    const send = async (uids, what, extra) => {
      if (!uids.length) return;
      const docs = await db.getAll(...uids.map((u) => db.doc(`tokens/${u}`)));
      const tokens = [];
      docs.forEach((d) => (d.get("t") || []).forEach((t) => tokens.push(t)));
      if (!tokens.length) return;
      await admin.messaging().sendEachForMulticast({
        tokens, android: { priority: "high", ttl: 24 * 3600 * 1000 },
        data: Object.assign({ kind: "member", what, code: ctx.params.code, group: String(b.name || "").slice(0, 40), by: String((b.act || {}).by || "").slice(0, 30) }, extra || {}),
      });
    };
    const jobs = [];
    // new meeting point: everyone but whoever set it
    if (b.meet && (!a.meet || a.meet.ts !== b.meet.ts)) {
      jobs.push(send((b.members || []).filter((u) => u !== b.meet.uid), "meet",
        { by: String(b.meet.by || "").slice(0, 30), note: String(b.meet.note || "").slice(0, 60) }));
    }
    // a moderator added or removed people ("act" changed)
    if (b.act && !(a.act && a.act.ts === b.act.ts)) {
      const before = new Set(a.members || []), after = new Set(b.members || []);
      jobs.push(send([...after].filter((u) => !before.has(u)), "added"));
      jobs.push(send([...before].filter((u) => !after.has(u)), "removed"));
    }
    await Promise.all(jobs);
  });

// A moderator deleted a group: tell everyone else who was in it.
exports.groupGone = functions.region("europe-west1").firestore
  .document("groups/{code}")
  .onDelete(async (snap, ctx) => {
    const g = snap.data() || {};
    if (g.dm) return;
    const mod = g.mod || (g.members || [])[0];
    const to = (g.members || []).filter((u) => u && u !== mod);
    if (!to.length) return;
    const db = admin.firestore();
    const docs = await db.getAll(...to.map((u) => db.doc(`tokens/${u}`)));
    const tokens = [];
    docs.forEach((d) => (d.get("t") || []).forEach((t) => tokens.push(t)));
    if (!tokens.length) return;
    await admin.messaging().sendEachForMulticast({
      tokens, android: { priority: "high", ttl: 24 * 3600 * 1000 },
      data: { kind: "member", what: "deleted", code: ctx.params.code, group: String(g.name || "").slice(0, 40), by: "" },
    });
  });
