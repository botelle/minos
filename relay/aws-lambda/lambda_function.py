# Minos notification relay — AWS Lambda behind a Function URL.
# GitHub webhook in, minimal push-gateway call out. See ../README.md.
import base64
import hashlib
import hmac
import json
import os
import urllib.request

WEBHOOK_SECRET = os.environ["WEBHOOK_SECRET"]
DEVICE_TOKENS = [t.strip() for t in os.environ.get("DEVICE_TOKENS", "").split(",") if t.strip()]
GATEWAY_URL = os.environ.get("GATEWAY_URL", "https://minos.botelle.org/api/push")


def _resp(code, obj):
    return {"statusCode": code, "headers": {"Content-Type": "application/json"},
            "body": json.dumps(obj)}


def lambda_handler(event, context):
    raw = event.get("body") or ""
    if event.get("isBase64Encoded"):
        raw = base64.b64decode(raw)
    else:
        raw = raw.encode()

    headers = {k.lower(): v for k, v in (event.get("headers") or {}).items()}
    sig = headers.get("x-hub-signature-256", "")
    mac = "sha256=" + hmac.new(WEBHOOK_SECRET.encode(), raw, hashlib.sha256).hexdigest()
    if not hmac.compare_digest(mac, sig):
        return _resp(403, {"error": "bad signature"})

    gh_event = headers.get("x-github-event", "")
    if gh_event == "ping":
        return _resp(200, {"pong": True})
    if gh_event != "pull_request":
        return _resp(200, {"skipped": gh_event})

    evt = json.loads(raw or b"{}")
    if evt.get("action") not in ("opened", "reopened", "ready_for_review"):
        return _resp(200, {"skipped": evt.get("action")})

    repo = evt["repository"]["full_name"]
    num = evt["pull_request"]["number"]
    title = evt["pull_request"]["title"]
    author = evt["pull_request"]["user"]["login"]

    sent = 0
    for token in DEVICE_TOKENS:
        payload = json.dumps({
            "deviceToken": token,
            "title": f"New PR · {repo}",
            "body": f"#{num} {title} — by {author}",
            "url": f"minos://pr/{repo}/{num}?src=github",
        }).encode()
        req = urllib.request.Request(GATEWAY_URL, data=payload,
                                     headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req, timeout=15) as r:
                if r.status == 200:
                    sent += 1
        except Exception:
            pass
    return _resp(200, {"opened": f"{repo}#{num}", "pushed": sent, "devices": len(DEVICE_TOKENS)})
