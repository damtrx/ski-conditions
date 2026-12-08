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
