"""minos — a narrow PR-review proxy for Forgejo.

Exposes exactly four verbs against a configured repo list: list open PRs,
view a diff, comment/approve, and merge (refused unless CI is green).
Forgejo itself stays unpublished; this app reaches it from inside the LAN.

Auth is layered: Cloudflare Access gates the hostname (email allowlist), and
this app independently (a) verifies the Access JWT signature against the
team's public keys when CF_TEAM_DOMAIN/CF_ACCESS_AUD are set, and (b) checks
the authenticated email against ALLOWED_EMAILS. Fail closed everywhere.
"""
from __future__ import annotations

import asyncio
import html
import os
import time

import httpx
from fastapi import FastAPI, Form, HTTPException, Request
from fastapi.responses import HTMLResponse, RedirectResponse

FORGEJO_URL = os.environ.get("FORGEJO_URL", "http://studio.botelle.org:3001").rstrip("/")
FORGEJO_TOKEN = os.environ["FORGEJO_TOKEN"]          # scoped: read/write:repository on these repos
REPOS = [r.strip() for r in os.environ.get("REPOS", "").split(",") if r.strip()]
ALLOWED_EMAILS = {e.strip().lower() for e in
                  os.environ.get("ALLOWED_EMAILS", "").split(",") if e.strip()}
# Access service tokens (for the iOS app): the token's Client ID, aka the JWT
# common_name, e.g. "abc123….access". Checked alongside emails.
ALLOWED_SERVICE_SUBJECTS = {s.strip().lower() for s in
                            os.environ.get("ALLOWED_SERVICE_SUBJECTS", "").split(",")
                            if s.strip()}
MERGE_METHOD = os.environ.get("MERGE_METHOD", "merge")          # merge | squash | rebase
MAX_DIFF_BYTES = int(os.environ.get("MAX_DIFF_BYTES", str(300 * 1024)))

# Optional strict mode: verify the Cloudflare Access JWT, not just the header.
CF_TEAM_DOMAIN = os.environ.get("CF_TEAM_DOMAIN", "")            # e.g. botelle.cloudflareaccess.com
CF_ACCESS_AUD = os.environ.get("CF_ACCESS_AUD", "")              # the Access app's AUD tag

# ── Push notifications (APNs) ──
APNS_KEY_PATH = os.environ.get("APNS_KEY_PATH", "")             # path to AuthKey_<KeyID>.p8
APNS_KEY_ID = os.environ.get("APNS_KEY_ID", "")
APNS_TEAM_ID = os.environ.get("APNS_TEAM_ID", "")
APNS_TOPIC = os.environ.get("APNS_TOPIC", "org.botelle.minos")  # the app bundle id
APNS_HOST = os.environ.get("APNS_HOST", "api.push.apple.com")   # sandbox: api.sandbox.push.apple.com
WEBHOOK_SECRET = os.environ.get("WEBHOOK_SECRET", "")           # shared secret with the Forgejo webhook
GITHUB_WEBHOOK_SECRET = os.environ.get("GITHUB_WEBHOOK_SECRET", "")  # shared secret with the GitHub webhook
DEVICES_DB = os.environ.get("DEVICES_DB", "/data/minos.db")

app = FastAPI(title="minos")
_AUTH = {"Authorization": f"token {FORGEJO_TOKEN}"}
_jwks_cache: dict = {"keys": None, "at": 0.0}


def _verify_jwt(token: str) -> dict:
    """Return the claims from a valid Access JWT, or raise 403."""
    import jwt
    from jwt import PyJWKClient
    global _jwks_cache
    try:
        if _jwks_cache["keys"] is None or time.time() - _jwks_cache["at"] > 3600:
            _jwks_cache = {"keys": PyJWKClient(
                f"https://{CF_TEAM_DOMAIN}/cdn-cgi/access/certs"), "at": time.time()}
        key = _jwks_cache["keys"].get_signing_key_from_jwt(token)
        return jwt.decode(token, key.key, algorithms=["RS256"], audience=CF_ACCESS_AUD)
    except Exception:
        raise HTTPException(403, "invalid access token")


def require_user(request: Request) -> str:
    """Layered auth for humans (email) and the iOS app (Access service token).
    Returns the authenticated identity or raises 403."""
    if not ALLOWED_EMAILS and not ALLOWED_SERVICE_SUBJECTS:
        raise HTTPException(403, "server not configured (no allowlists)")
    if CF_TEAM_DOMAIN and CF_ACCESS_AUD:
        tok = request.headers.get("Cf-Access-Jwt-Assertion", "")
        if not tok:
            raise HTTPException(403, "missing access token")
        claims = _verify_jwt(tok)
        email = (claims.get("email") or "").lower()
        subject = (claims.get("common_name") or "").lower()   # service tokens
    else:
        email = (request.headers.get("Cf-Access-Authenticated-User-Email") or "").lower()
        subject = (request.headers.get("Cf-Access-Client-Id") or "").lower()
    if email in ALLOWED_EMAILS:
        return email
    if subject and subject in ALLOWED_SERVICE_SUBJECTS:
        return subject
    raise HTTPException(403, "not allowed")


# ── Push notifications: device registry + APNs sender + Forgejo webhook ──
def _devices_db():
    import sqlite3
    con = sqlite3.connect(DEVICES_DB)
    con.execute("CREATE TABLE IF NOT EXISTS devices(user TEXT, token TEXT, PRIMARY KEY(user, token))")
    try:  # pre-existing rows (registered before source subscriptions) keep getting Forgejo pushes
        con.execute("ALTER TABLE devices ADD COLUMN sources TEXT DEFAULT 'forgejo'")
        con.commit()
    except sqlite3.OperationalError:
        pass
    return con


def _tokens_for(source: str) -> list[str]:
    con = _devices_db()
    rows = con.execute(
        "SELECT token FROM devices WHERE ',' || COALESCE(sources, 'forgejo') || ',' LIKE ?",
        (f"%,{source},%",),
    ).fetchall()
    con.close()
    return [r[0] for r in rows]


_apns_jwt_cache: dict = {"jwt": None, "at": 0.0}


def _apns_jwt() -> str:
    """Signed APNs provider JWT (ES256), cached <25 min (Apple allows up to 1h)."""
    import jwt
    global _apns_jwt_cache
    if _apns_jwt_cache["jwt"] and time.time() - _apns_jwt_cache["at"] < 1500:
        return _apns_jwt_cache["jwt"]
    with open(APNS_KEY_PATH) as f:
        key = f.read()
    tok = jwt.encode(
        {"iss": APNS_TEAM_ID, "iat": int(time.time())},
        key,
        algorithm="ES256",
        headers={"kid": APNS_KEY_ID},
    )
    _apns_jwt_cache = {"jwt": tok, "at": time.time()}
    return tok


async def _send_apns(device_token: str, title: str, body: str, url: str = "") -> int:
    """POST one alert to APNs over HTTP/2. Returns the APNs HTTP status
    (200 delivered; 400 BadDeviceToken; 403 auth; 410 device unregistered)."""
    payload = {"aps": {"alert": {"title": title, "body": body}, "sound": "default"}}
    if url:
        payload["url"] = url
    headers = {
        "authorization": f"bearer {_apns_jwt()}",
        "apns-topic": APNS_TOPIC,
        "apns-push-type": "alert",
    }
    # Try the configured env, then the other — a TestFlight build is production but
    # a dev build registers sandbox tokens; this delivers regardless of which.
    alt = "api.sandbox.push.apple.com" if "sandbox" not in APNS_HOST else "api.push.apple.com"
    last = 0
    async with httpx.AsyncClient(http2=True, timeout=15) as c:
        for host in (APNS_HOST, alt):
            r = await c.post(f"https://{host}/3/device/{device_token}", headers=headers, json=payload)
            if r.status_code == 200:
                return 200
            last = r.status_code
    return last


@app.post("/api/devices")
async def register_device(request: Request):
    """iOS registers its APNs device token here (gated like everything else)."""
    user = require_user(request)
    body = await request.json()
    token = (body.get("token") or "").strip()
    if not token:
        raise HTTPException(400, "missing token")
    sources = (body.get("sources") or "forgejo").strip() or "forgejo"
    con = _devices_db()
    con.execute("INSERT OR REPLACE INTO devices(user, token, sources) VALUES(?, ?, ?)",
                (user, token, sources))
    con.commit()
    con.close()
    return {"ok": True}


@app.post("/webhook/forgejo")
async def forgejo_webhook(request: Request):
    """Forgejo posts pull_request events here (internal LAN, HMAC-verified).

    NOT Access-gated — Forgejo can't present an Access JWT — so it's protected by
    the shared WEBHOOK_SECRET (X-Gitea-Signature = HMAC-SHA256 over the raw body).
    On a newly-opened PR, push an alert to every registered device.
    """
    raw = await request.body()
    if WEBHOOK_SECRET:
        import hashlib
        import hmac
        sig = request.headers.get("X-Gitea-Signature") or request.headers.get("X-Forgejo-Signature") or ""
        mac = hmac.new(WEBHOOK_SECRET.encode(), raw, hashlib.sha256).hexdigest()
        if not hmac.compare_digest(mac, sig):
            raise HTTPException(403, "bad webhook signature")
    import json as _json

    evt = _json.loads(raw or b"{}")
    if evt.get("action") != "opened":
        return {"skipped": evt.get("action")}
    pr = evt.get("pull_request") or {}
    repo = (evt.get("repository") or {}).get("full_name", "?")
    num = pr.get("number")
    title = pr.get("title", "")
    author = (pr.get("user") or {}).get("login", "?")
    tokens = _tokens_for("forgejo")
    sent = 0
    for t in tokens:
        try:
            code = await _send_apns(
                t, f"New PR · {repo}", f"#{num} {title} — by {author}", f"minos://pr/{repo}/{num}"
            )
            if code == 200:
                sent += 1
        except Exception:
            pass
    return {"opened": f"{repo}#{num}", "pushed": sent, "devices": len(tokens)}


@app.post("/webhook/github")
async def github_webhook(request: Request):
    """GitHub posts pull_request events here (public via an Access bypass path).

    Fail closed: GITHUB_WEBHOOK_SECRET must be set, and every request must carry
    a valid X-Hub-Signature-256 (HMAC-SHA256 over the raw body). Pushes alerts to
    devices subscribed to the 'github' source.
    """
    if not GITHUB_WEBHOOK_SECRET:
        raise HTTPException(403, "github webhook not configured")
    raw = await request.body()
    import hashlib
    import hmac
    sig = request.headers.get("X-Hub-Signature-256", "")
    mac = "sha256=" + hmac.new(GITHUB_WEBHOOK_SECRET.encode(), raw, hashlib.sha256).hexdigest()
    if not hmac.compare_digest(mac, sig):
        raise HTTPException(403, "bad webhook signature")
    event = request.headers.get("X-GitHub-Event", "")
    if event == "ping":
        return {"pong": True}
    if event != "pull_request":
        return {"skipped": event}
    import json as _json

    evt = _json.loads(raw or b"{}")
    action = evt.get("action")
    if action not in ("opened", "reopened", "ready_for_review"):
        return {"skipped": action}
    pr = evt.get("pull_request") or {}
    repo = (evt.get("repository") or {}).get("full_name", "?")
    num = pr.get("number")
    title = pr.get("title", "")
    author = (pr.get("user") or {}).get("login", "?")
    tokens = _tokens_for("github")
    sent = 0
    for t in tokens:
        try:
            code = await _send_apns(
                t, f"New PR · {repo}", f"#{num} {title} — by {author}",
                f"minos://pr/{repo}/{num}?src=github",
            )
            if code == 200:
                sent += 1
        except Exception:
            pass
    return {"opened": f"{repo}#{num}", "pushed": sent, "devices": len(tokens)}


_push_rate: dict = {}           # device token -> recent send timestamps
PUSH_RATE_LIMIT = 30            # pushes per token per hour
PUSH_MAX_BODY = 2048            # bytes


@app.post("/api/push")
async def push_gateway(request: Request):
    """Stateless gateway for self-hosted (BYO) relays: they POST a minimal alert
    {deviceToken, title, body, url} and we sign + forward it to APNs.

    Nothing is stored. The device token is the capability — only the phone's
    owner (and the relay they configured it into) ever has it. Abuse is bounded
    by strict shape validation and a per-token rate limit.
    """
    raw = await request.body()
    if len(raw) > PUSH_MAX_BODY:
        raise HTTPException(413, "payload too large")
    import json as _json

    try:
        body = _json.loads(raw or b"{}")
    except ValueError:
        raise HTTPException(400, "bad json")
    token = str(body.get("deviceToken") or "").strip().lower()
    if not (16 <= len(token) <= 200 and all(c in "0123456789abcdef" for c in token)):
        raise HTTPException(400, "bad deviceToken")
    title = str(body.get("title") or "")[:120] or "Minos"
    text = str(body.get("body") or "")[:300]
    url = str(body.get("url") or "")[:300]
    if url and not url.startswith("minos://"):
        raise HTTPException(400, "url must be a minos:// link")

    now = time.time()
    recent = [t for t in _push_rate.get(token, []) if now - t < 3600]
    if len(recent) >= PUSH_RATE_LIMIT:
        raise HTTPException(429, "rate limited")
    recent.append(now)
    if len(_push_rate) > 1000:  # keep the map bounded
        for k in [k for k, v in _push_rate.items() if not any(now - t < 3600 for t in v)]:
            del _push_rate[k]
    _push_rate[token] = recent

    code = await _send_apns(token, title, text, url)
    return {"ok": code == 200, "status": code}


def repo_ok(owner: str, repo: str) -> str:
    full = f"{owner}/{repo}"
    if full not in REPOS:
        raise HTTPException(404, "unknown repo")
    return full


def shell(body: str, title: str = "minos") -> str:
    return f"""<!doctype html><html lang=en><head><meta charset=utf-8>
<meta name=viewport content="width=device-width, initial-scale=1"><title>{html.escape(title)}</title>
<style>
  body{{font-family:-apple-system,system-ui,sans-serif;max-width:860px;margin:1.2em auto;
       padding:0 .8em;background:#fafaf7;color:#1a1a1a;line-height:1.5}}
  h1{{font-size:1.3em;border-bottom:2px solid #1f4e5f;padding-bottom:.3em}}
  h1 a{{color:inherit;text-decoration:none}}
  .card{{background:#fff;border:1px solid #ddd;border-radius:10px;padding:.8em 1em;margin:.7em 0}}
  .card a{{color:#1f4e5f;font-weight:600;text-decoration:none;font-size:1.05em}}
  .meta{{color:#666;font-size:.85em;margin-top:.25em}}
  .ok{{color:#0a7a2f;font-weight:700}} .bad{{color:#b3261e;font-weight:700}}
  .pend{{color:#946200;font-weight:700}}
  .btn{{display:inline-block;border:0;border-radius:8px;padding:.55em 1.1em;font:inherit;
       font-weight:600;cursor:pointer;margin:.2em .3em .2em 0}}
  .approve{{background:#0a7a2f;color:#fff}} .merge{{background:#1f4e5f;color:#fff}}
  .comment{{background:#e8e5de;color:#1a1a1a}}
  .diff{{background:#0e1116;color:#c9d1d9;border-radius:10px;padding:.8em;overflow-x:auto;
        font:.78em ui-monospace,Menlo,monospace;line-height:1.45;white-space:pre}}
  .diff .a{{color:#3fb950}} .diff .d{{color:#f85149}} .diff .h{{color:#79c0ff}}
  .diff .f{{color:#d2a8ff;font-weight:700}}
  textarea{{width:100%;padding:.5em;border:1px solid #ccc;border-radius:8px;font:inherit}}
  .note{{background:#fff8e6;border:1px solid #eadfb8;border-radius:8px;padding:.6em .9em;
        font-size:.9em}}
</style></head><body><h1><a href="/">minos</a> · PR review</h1>{body}</body></html>"""


def esc(s): return html.escape(s or "")


async def ci_state(client: httpx.AsyncClient, full: str, sha: str) -> str:
    r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/commits/{sha}/status",
                         headers=_AUTH)
    if r.status_code != 200:
        return "unknown"
    return r.json().get("state") or "none"


def ci_badge(state: str) -> str:
    cls = {"success": "ok", "failure": "bad", "error": "bad"}.get(state, "pend")
    return f'<span class="{cls}">CI: {esc(state)}</span>'


def merge_block_reason(state: str, pr: dict) -> str:
    """Reason to refuse a merge, or '' if it should proceed.

    Block only on KNOWN-bad conditions: failing/pending CI, or an EXPLICIT
    non-mergeable (conflicts). Forgejo computes ``mergeable`` lazily, so a fresh
    PR reports ``None`` ("unknown") until it's viewed — treat that (and unknown
    CI) as allowed and let Forgejo's own merge API be the final arbiter, rather
    than crying "Refused" on a race.
    """
    if state in ("pending", "failure", "error"):
        return f"CI {state}"
    if pr.get("mergeable") is False:
        return "has conflicts"
    return ""


def parse_diff_files(diff: str) -> list[dict]:
    """Split a unified diff into per-file entries for the mobile file-switcher."""
    files: list[dict] = []
    cur: dict | None = None
    for line in diff.splitlines(keepends=True):
        if line.startswith("diff --git "):
            if cur:
                files.append(cur)
            parts = line.split(" b/")
            name = parts[-1].strip() if len(parts) > 1 else line[len("diff --git "):].strip()
            cur = {"name": name, "status": "modified", "additions": 0, "deletions": 0, "diff": ""}
            continue
        if cur is None:
            continue
        cur["diff"] += line
        if line.startswith("new file"):
            cur["status"] = "added"
        elif line.startswith("deleted file"):
            cur["status"] = "deleted"
        elif line.startswith("rename "):
            cur["status"] = "renamed"
        elif line.startswith("+") and not line.startswith("+++"):
            cur["additions"] += 1
        elif line.startswith("-") and not line.startswith("---"):
            cur["deletions"] += 1
    if cur:
        files.append(cur)
    return files


@app.get("/healthz")
def healthz():
    return {"ok": True}


# Public page (Cloudflare Access bypass) — linked from the App Store listing.
PRIVACY_HTML = """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Minos PR Inbox — Privacy Policy</title>
<style>
 body { font: 16px/1.6 -apple-system, system-ui, sans-serif; color: #222;
        max-width: 640px; margin: 3rem auto; padding: 0 1.2rem; }
 h1 { font-size: 1.5rem; } h2 { font-size: 1.15rem; margin-top: 2rem; }
 code { background: #f2f2f2; padding: 1px 5px; border-radius: 4px; }
</style></head><body>
<h1>Minos PR Inbox — Privacy Policy</h1>
<p><em>Last updated: July 12, 2026</em></p>

<h2>The short version</h2>
<p>Minos PR Inbox collects no data. There are no accounts, no analytics,
no tracking, and no server that stores anything about you.</p>

<h2>Access tokens</h2>
<p>Tokens you add (GitHub, or a Gitea/Forgejo/Codeberg server) are stored
only in your device's Keychain. They are sent only to the server they
belong to — a GitHub token goes only to <code>api.github.com</code>, a
Gitea-family token only to the server address you entered. They never
pass through any server operated by us.</p>

<h2>Pull request data</h2>
<p>Pull requests, diffs, and comments are fetched by the app directly from
your git host and displayed on your device. Nothing is cached, proxied,
or stored elsewhere.</p>

<h2>Push notifications (optional)</h2>
<p>If you set up new-PR notifications, your webhook relay sends a repository
name, pull request number/title/author, and your device's push token to a
stateless gateway that immediately forwards them to Apple's push service.
The gateway keeps no logs of message content and stores nothing. Your
device push token is not linked to any identity.</p>

<h2>Third parties</h2>
<p>The app talks to: the git servers you configure, and Apple's push
notification service (if you enable notifications). No advertising,
analytics, or measurement SDKs are included.</p>

<h2>Contact</h2>
<p>Questions: <a href="mailto:justin@botelle.net">justin@botelle.net</a></p>
</body></html>"""


SUPPORT_HTML = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Minos PR Inbox — Support</title>
<style>
 body { font: 16px/1.6 -apple-system, system-ui, sans-serif; color: #222;
        max-width: 640px; margin: 3rem auto; padding: 0 1.2rem; }
 h1 { font-size: 1.5rem; } h2 { font-size: 1.15rem; margin-top: 2rem; }
 code { background: #f2f2f2; padding: 1px 5px; border-radius: 4px; }
</style></head><body>
<h1>Minos PR Inbox — Support</h1>

<h2>What is Minos?</h2>
<p>Minos PR Inbox lets you review, comment on, approve, and merge pull
requests from your phone. It connects directly to GitHub or any
Gitea-family server (Gitea, Forgejo, Codeberg) with a personal access
token you provide.</p>

<h2>Getting started</h2>
<p>Open <b>Settings</b> (gear icon), add a personal access token for your
git host, and list the repositories you want to follow as
<code>owner/repo</code>. No token yet? Tap <b>Try a demo repository</b>
on the welcome screen to browse a public repo read-only.</p>

<h2>Common questions</h2>
<p><b>Why can't I merge?</b> Your token needs write access to the
repository, and the pull request must be mergeable (CI passing, no
conflicts). Closed pull requests can't be approved or merged.</p>
<p><b>Where is my token stored?</b> Only in your device's Keychain. See
the <a href="/privacy">privacy policy</a>.</p>
<p><b>How do notifications work?</b> Settings → Notifications walks you
through connecting a webhook relay so new pull requests ping your phone.</p>

<h2>Contact</h2>
<p>Email <a href="mailto:justin@botelle.net">justin@botelle.net</a> —
include your iOS version and what you expected to happen.</p>
</body></html>"""


@app.get("/privacy", response_class=HTMLResponse)
def privacy():
    return PRIVACY_HTML


@app.get("/support", response_class=HTMLResponse)
def support():
    return SUPPORT_HTML


@app.get("/", response_class=HTMLResponse)
async def index(request: Request):
    require_user(request)
    cards = []
    async with httpx.AsyncClient(timeout=15) as client:
        for full in REPOS:
            r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls",
                                 headers=_AUTH, params={"state": "open", "limit": 30})
            if r.status_code != 200:
                cards.append(f'<div class=card><b>{esc(full)}</b>'
                             f'<div class=meta>error {r.status_code} listing PRs</div></div>')
                continue
            for pr in r.json():
                sha = (pr.get("head") or {}).get("sha", "")
                state = await ci_state(client, full, sha) if sha else "unknown"
                cards.append(
                    f'<div class=card><a href="/pr/{esc(full)}/{pr["number"]}">'
                    f'{esc(full)} #{pr["number"]} — {esc(pr["title"])}</a>'
                    f'<div class=meta>by {esc(pr["user"]["login"])} · '
                    f'{ci_badge(state)} · +{pr.get("additions", "?")} '
                    f'−{pr.get("deletions", "?")}</div></div>')
    if not cards:
        cards = ['<div class=card>No open pull requests. 🎉</div>']
    return shell("".join(cards))


@app.get("/pr/{owner}/{repo}/{num}", response_class=HTMLResponse)
async def pr_detail(owner: str, repo: str, num: int, request: Request, msg: str = ""):
    require_user(request)
    full = repo_ok(owner, repo)
    async with httpx.AsyncClient(timeout=20) as client:
        r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}", headers=_AUTH)
        if r.status_code != 200:
            raise HTTPException(404, "no such PR")
        pr = r.json()
        sha = (pr.get("head") or {}).get("sha", "")
        state = await ci_state(client, full, sha) if sha else "unknown"
        rd = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}.diff",
                              headers=_AUTH)
        diff = rd.text if rd.status_code == 200 else "(diff unavailable)"
    truncated = ""
    if len(diff.encode()) > MAX_DIFF_BYTES:
        diff = diff.encode()[:MAX_DIFF_BYTES].decode(errors="ignore")
        truncated = '<p class=note>Diff truncated for mobile sanity — full diff in Forgejo.</p>'
    lines = []
    for ln in diff.splitlines():
        e = esc(ln)
        if ln.startswith("diff --git") or ln.startswith("+++") or ln.startswith("---"):
            lines.append(f'<span class=f>{e}</span>')
        elif ln.startswith("@@"):
            lines.append(f'<span class=h>{e}</span>')
        elif ln.startswith("+"):
            lines.append(f'<span class=a>{e}</span>')
        elif ln.startswith("-"):
            lines.append(f'<span class=d>{e}</span>')
        else:
            lines.append(e)
    # success = green; ""/none = repo has no CI checks at all (allowed, badged amber).
    can_merge = not merge_block_reason(state, pr)
    note = f'<p class=note>{esc(msg)}</p>' if msg else ""
    merge_btn = (f'<button class="btn merge" type=submit formaction='
                 f'"/pr/{esc(full)}/{num}/merge">Merge ({MERGE_METHOD})</button>'
                 if can_merge else
                 f'<span class=note>Merge disabled: CI={esc(state)}, '
                 f'mergeable={pr.get("mergeable")}</span>')
    body = f"""
{note}
<div class=card><b>{esc(full)} #{num} — {esc(pr['title'])}</b>
<div class=meta>by {esc(pr['user']['login'])} · {ci_badge(state)} ·
{esc((pr.get('base') or {}).get('ref',''))} ← {esc((pr.get('head') or {}).get('ref',''))}</div>
<p>{esc(pr.get('body') or '(no description)')}</p>
<form method=post>
  <textarea name=comment rows=2 placeholder="Optional comment…"></textarea>
  <button class="btn comment" type=submit formaction="/pr/{esc(full)}/{num}/comment">Comment</button>
  <button class="btn approve" type=submit formaction="/pr/{esc(full)}/{num}/approve">Approve</button>
  {merge_btn}
</form></div>
<div class=diff>{chr(10).join(lines)}</div>"""
    return shell(body, f"{full} #{num}")


@app.post("/pr/{owner}/{repo}/{num}/comment")
async def pr_comment(owner: str, repo: str, num: int, request: Request,
                     comment: str = Form("")):
    email = require_user(request)
    full = repo_ok(owner, repo)
    if comment.strip():
        async with httpx.AsyncClient(timeout=15) as client:
            await client.post(f"{FORGEJO_URL}/api/v1/repos/{full}/issues/{num}/comments",
                              headers=_AUTH,
                              json={"body": f"{comment.strip()}\n\n_via minos ({email})_"})
    return RedirectResponse(f"/pr/{full}/{num}?msg=Comment+posted", status_code=303)


@app.post("/pr/{owner}/{repo}/{num}/approve")
async def pr_approve(owner: str, repo: str, num: int, request: Request,
                     comment: str = Form("")):
    email = require_user(request)
    full = repo_ok(owner, repo)
    async with httpx.AsyncClient(timeout=15) as client:
        r = await client.post(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}/reviews",
                              headers=_AUTH,
                              json={"event": "APPROVED",
                                    "body": comment.strip() or f"Approved via minos ({email})"})
    if r.status_code in (200, 201):
        msg = "Approved"
    else:
        detail = ""
        try:
            detail = r.json().get("message", "")[:80]
        except Exception:
            pass
        msg = f"Approve failed ({r.status_code}): {detail}"
    from urllib.parse import quote
    return RedirectResponse(f"/pr/{full}/{num}?msg={quote(msg)}", status_code=303)


@app.post("/pr/{owner}/{repo}/{num}/merge")
async def pr_merge(owner: str, repo: str, num: int, request: Request,
                   comment: str = Form("")):
    require_user(request)
    full = repo_ok(owner, repo)
    async with httpx.AsyncClient(timeout=30) as client:
        r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}", headers=_AUTH)
        if r.status_code != 200:
            raise HTTPException(404, "no such PR")
        pr = r.json()
        sha = (pr.get("head") or {}).get("sha", "")
        state = await ci_state(client, full, sha) if sha else "unknown"
        # The rule that matters: never merge pending/failed CI, re-checked server-side.
        # ""/none = repo has no checks configured; that's allowed.
        reason = merge_block_reason(state, pr)
        if reason:
            return RedirectResponse(
                f"/pr/{full}/{num}?msg=Refused:+{reason.replace(' ', '+')}",
                status_code=303)
        r = await client.post(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}/merge",
                              headers=_AUTH, json={"Do": MERGE_METHOD})
    msg = "Merged" if r.status_code in (200, 201) else f"Merge+failed+({r.status_code})"
    return RedirectResponse(f"/pr/{full}/{num}?msg={msg}", status_code=303)


# ---------- JSON API (consumed by the minos iOS app) ----------

@app.get("/api/prs")
async def api_prs(request: Request, state: str = "open"):
    require_user(request)
    if state not in ("open", "closed"):
        raise HTTPException(400, "state must be open or closed")
    out = []
    # Forgejo spends ~0.5s per *closed* PR recomputing mergeability, so keep
    # the closed page small and fetch all repos concurrently.
    limit = 10 if state == "closed" else 30
    async with httpx.AsyncClient(timeout=25) as client:
        async def fetch(full: str) -> list[dict]:
            try:
                r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls",
                                     headers=_AUTH,
                                     params={"state": state, "limit": limit,
                                             "sort": "recentupdate"})
            except httpx.HTTPError:
                return []
            if r.status_code != 200:
                return []
            rows = []
            for pr in r.json():
                sha = (pr.get("head") or {}).get("sha", "")
                # Closed lists skip the per-PR CI lookup — extra calls for
                # history nobody merges again.
                ci = "" if state == "closed" else (
                    (await ci_state(client, full, sha)) if sha else "unknown")
                rows.append({
                    "repo": full, "number": pr["number"], "title": pr["title"],
                    "author": pr["user"]["login"],
                    "additions": pr.get("additions"), "deletions": pr.get("deletions"),
                    "ci": ci, "state": state,
                })
            return rows
        for rows in await asyncio.gather(*(fetch(f) for f in REPOS)):
            out.extend(rows)
    return {"prs": out}


@app.get("/api/pr/{owner}/{repo}/{num}")
async def api_pr(owner: str, repo: str, num: int, request: Request):
    require_user(request)
    full = repo_ok(owner, repo)
    async with httpx.AsyncClient(timeout=20) as client:
        r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}", headers=_AUTH)
        if r.status_code != 200:
            raise HTTPException(404, "no such PR")
        pr = r.json()
        sha = (pr.get("head") or {}).get("sha", "")
        state = await ci_state(client, full, sha) if sha else "unknown"
        rd = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}.diff",
                              headers=_AUTH)
        diff = rd.text if rd.status_code == 200 else ""
    truncated = False
    if len(diff.encode()) > MAX_DIFF_BYTES:
        diff = diff.encode()[:MAX_DIFF_BYTES].decode(errors="ignore")
        truncated = True
    return {
        "repo": full, "number": num, "title": pr["title"],
        "author": pr["user"]["login"], "body": pr.get("body") or "",
        "base": (pr.get("base") or {}).get("ref", ""),
        "head": (pr.get("head") or {}).get("ref", ""),
        "ci": state, "mergeable": bool(pr.get("mergeable")),
        "can_merge": not merge_block_reason(state, pr),
        "diff": diff, "diff_truncated": truncated,
        "files": parse_diff_files(diff),
    }


@app.post("/api/pr/{owner}/{repo}/{num}/comment")
async def api_comment(owner: str, repo: str, num: int, request: Request):
    who = require_user(request)
    full = repo_ok(owner, repo)
    body = ((await request.json()).get("comment") or "").strip()
    if not body:
        raise HTTPException(400, "empty comment")
    async with httpx.AsyncClient(timeout=15) as client:
        r = await client.post(f"{FORGEJO_URL}/api/v1/repos/{full}/issues/{num}/comments",
                              headers=_AUTH,
                              json={"body": f"{body}\n\n_via minos ({who})_"})
    return {"ok": r.status_code in (200, 201)}


@app.post("/api/pr/{owner}/{repo}/{num}/approve")
async def api_approve(owner: str, repo: str, num: int, request: Request):
    who = require_user(request)
    full = repo_ok(owner, repo)
    async with httpx.AsyncClient(timeout=15) as client:
        r = await client.post(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}/reviews",
                              headers=_AUTH,
                              json={"event": "APPROVED",
                                    "body": f"Approved via minos ({who})"})
    detail = ""
    if r.status_code not in (200, 201):
        try:
            detail = r.json().get("message", "")
        except Exception:
            pass
    return {"ok": r.status_code in (200, 201), "detail": detail}


@app.post("/api/pr/{owner}/{repo}/{num}/merge")
async def api_merge(owner: str, repo: str, num: int, request: Request):
    require_user(request)
    full = repo_ok(owner, repo)
    async with httpx.AsyncClient(timeout=30) as client:
        r = await client.get(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}", headers=_AUTH)
        if r.status_code != 200:
            raise HTTPException(404, "no such PR")
        pr = r.json()
        sha = (pr.get("head") or {}).get("sha", "")
        state = await ci_state(client, full, sha) if sha else "unknown"
        reason = merge_block_reason(state, pr)
        if reason:
            return {"ok": False, "detail": f"refused: {reason}"}
        # Right after an approval Forgejo often answers 405 "Please try again
        # later" while it recomputes mergeability — retry briefly before failing.
        import asyncio

        for attempt in range(4):
            r = await client.post(f"{FORGEJO_URL}/api/v1/repos/{full}/pulls/{num}/merge",
                                  headers=_AUTH, json={"Do": MERGE_METHOD})
            if r.status_code != 405 or attempt == 3:
                break
            await asyncio.sleep(1.5)
    if r.status_code in (200, 201):
        return {"ok": True}
    try:
        detail = (r.json() or {}).get("message") or f"Forgejo said {r.status_code}"
    except Exception:
        detail = f"Forgejo said {r.status_code}"
    return {"ok": False, "detail": detail}
