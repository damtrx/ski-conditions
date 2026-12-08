"""Remove one SnowSlope-DEV user's data from Firebase (Auth + Firestore), found by display name.
DRY RUN unless CONFIRM == "DELETE". Prints only names, uid prefixes and counts."""
import os, sys
import firebase_admin
from firebase_admin import auth, firestore

name = os.environ["NAME"].strip().lower()
go = os.environ.get("CONFIRM", "") == "DELETE"
firebase_admin.initialize_app(options={"projectId": "snowslope-dev"})
db = firestore.client()

uids = set()
for d in db.collection("people").stream():
    if (d.to_dict().get("name") or "").strip().lower() == name: uids.add(d.id)
for d in db.collection("users").stream():
    if (d.to_dict().get("name") or "").strip().lower() == name: uids.add(d.id)
for u in auth.list_users().iterate_all():
    if (u.display_name or "").strip().lower() == name: uids.add(u.uid)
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
    print(f"- {tag}… ({'Google' if '@' in email else email})")
    for col in ("users", "tokens", "avatars", "people"):
        r = db.collection(col).document(uid)
        if r.get().exists: print(f"    {col}/{tag}…"); wipe(r)
    for g in db.collection("groups").where("members", "array_contains", uid).stream():
        data = g.to_dict(); members = data.get("members", [])
        if data.get("dm") or len(members) <= 1:
            n = sum(1 for _ in g.reference.collection("messages").stream())
            print(f"    group '{data.get('name') or 'private chat'}' deleted ({n} messages)"); wipe(g.reference)
        else:
            mine = [m for m in g.reference.collection("messages").where("uid", "==", uid).stream()]
            print(f"    group '{data.get('name')}': leave, remove {len(mine)} of their messages, position, read marks")
            if go:
                for m in mine: m.reference.delete()
                g.reference.collection("pos").document(uid).delete()
                g.reference.collection("reads").document(uid).delete()
                g.reference.update({"members": firestore.ArrayRemove([uid])})
    if go:
        try: auth.delete_user(uid); print("    sign-in account deleted")
        except Exception as e: print("    sign-in account:", type(e).__name__)
print("Done." if go else "Run again with confirm = DELETE to delete this.")
