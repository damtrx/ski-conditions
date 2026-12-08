"""Remove one SnowSlope-DEV user's data from Firebase (Auth + Firestore), found by display name.
DRY RUN unless CONFIRM == "DELETE". Prints only names, uid prefixes and counts."""
import os, sys
import firebase_admin
from firebase_admin import auth, firestore

import re
norm = lambda v: re.sub(r"[^a-z0-9]", "", (v or "").lower())
name = norm(os.environ["NAME"])
# The repo is public, so its logs are too: print no other people's names, group names or emails.
hits = {}
go = os.environ.get("CONFIRM", "") == "DELETE"
firebase_admin.initialize_app(options={"projectId": "snowslope-dev"})
db = firestore.client()

uids = set()
total = 0
for col in ("people", "users"):
    for d in db.collection(col).stream():
        total += 1
        if name in norm(d.to_dict().get("name")): uids.add(d.id)
for u in auth.list_users().iterate_all():
    if name in norm(u.display_name) or (u.email and name in norm(u.email.split("@")[0])): uids.add(u.uid)
print(f"Looked through {total} profile documents and all sign-in accounts")
if not uids: sys.exit(f"Nobody named '{name}' found")
print(("DELETING" if go else "DRY RUN (nothing deleted)") + f": {len(uids)} account(s) named '{name}'")

def wipe(ref):   # a document and its subcollections
    for sub in ref.collections():
        for d in sub.stream(): wipe(d.reference)
    if go: ref.delete()

for uid in uids:
    tag = uid[:6]
    try: email = auth.get_user(uid).email or "anonymous"
    except Exception: email = "no Auth user"
    print(f"- {tag}… ({'Google sign-in' if '@' in email else email})")
    want = os.environ.get("EMAIL_SHA", "").strip()
    if want:   # the email is checked by its hash only, so it never appears in the public log
        import hashlib
        print("    email matches:", "yes" if hashlib.sha256(email.strip().lower().encode()).hexdigest() == want else "NO")
    for col in ("users", "tokens", "avatars", "people"):
        r = db.collection(col).document(uid)
        if r.get().exists: print(f"    {col}/{tag}…"); wipe(r)
    for g in db.collection("groups").where("members", "array_contains", uid).stream():
        data = g.to_dict(); members = data.get("members", [])
        if data.get("dm") or len(members) <= 1:
            n = sum(1 for _ in g.reference.collection("messages").stream())
            print(f"    {'private chat' if data.get('dm') else 'group only they are in'} deleted ({n} messages)"); wipe(g.reference)
        else:
            mine = [m for m in g.reference.collection("messages").where("uid", "==", uid).stream()]
            print(f"    shared group ({len(members)} members): leave, remove {len(mine)} of their messages, position, read marks")
            if go:
                for m in mine: m.reference.delete()
                g.reference.collection("pos").document(uid).delete()
                g.reference.collection("reads").document(uid).delete()
                g.reference.update({"members": firestore.ArrayRemove([uid])})
    if go:
        try: auth.delete_user(uid); print("    sign-in account deleted")
        except Exception as e: print("    sign-in account:", type(e).__name__)
print("Done." if go else "Run again with confirm = DELETE to delete this.")
