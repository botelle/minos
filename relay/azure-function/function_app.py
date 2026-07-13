# Minos notification relay — Azure Functions (Python v2 programming model).
# GitHub webhook in, minimal push-gateway call out. See ../README.md.
import hashlib
import hmac
import json
import os
import urllib.request

import azure.functions as func

app = func.FunctionApp()

GATEWAY_URL = os.environ.get("GATEWAY_URL", "https://minos.botelle.org/api/push")


def _resp(code, obj):
    return func.HttpResponse(json.dumps(obj), status_code=code,
                             mimetype="application/json")


@app.route(route="webhook", auth_level=func.AuthLevel.ANONYMOUS, methods=["POST"])
def webhook(req: func.HttpRequest) -> func.HttpResponse:
    secret = os.environ["WEBHOOK_SECRET"]
    tokens = [t.strip() for t in os.environ.get("DEVICE_TOKENS", "").split(",") if t.strip()]

    raw = req.get_body()
    sig = req.headers.get("X-Hub-Signature-256", "")
    mac = "sha256=" + hmac.new(secret.encode(), raw, hashlib.sha256).hexdigest()
    if not hmac.compare_digest(mac, sig):
        return _resp(403, {"error": "bad signature"})

    gh_event = req.headers.get("X-GitHub-Event", "")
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
    for token in tokens:
        payload = json.dumps({
            "deviceToken": token,
            "title": f"New PR · {repo}",
            "body": f"#{num} {title} — by {author}",
            "url": f"minos://pr/{repo}/{num}?src=github",
        }).encode()
        r = urllib.request.Request(GATEWAY_URL, data=payload,
                                   headers={"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(r, timeout=15) as resp:
                if resp.status == 200:
                    sent += 1
        except Exception:
            pass
    return _resp(200, {"opened": f"{repo}#{num}", "pushed": sent, "devices": len(tokens)})
