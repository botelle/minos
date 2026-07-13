# Self-hosted Minos notification relays

A relay is a ~40-line function you host that turns a GitHub webhook into a push
notification on your phone, without your webhook secret or repo configuration
ever touching anyone else's infrastructure.

```
GitHub webhook ──► your relay (this folder) ──► Minos push gateway ──► APNs ──► your phone
```

The relay verifies GitHub's `X-Hub-Signature-256`, filters to
`pull_request` events (`opened`, `reopened`, `ready_for_review`), and POSTs a
minimal alert to the gateway:

```json
{
  "deviceToken": "…64 hex chars from Minos → Settings → Notification setup guide…",
  "title": "New PR · owner/repo",
  "body": "#7 fix the thing — by author",
  "url": "minos://pr/owner/repo/7?src=github"
}
```

The gateway (`https://minos.botelle.org/api/push`) is stateless: it validates the
shape, signs the request for Apple, forwards it, and stores nothing. The device
token is the credential — treat it like a house key.

Every relay needs two settings:

| Setting | Value |
|---|---|
| `WEBHOOK_SECRET` | any random string, e.g. `openssl rand -hex 32`; use the same value in the GitHub webhook config |
| `DEVICE_TOKENS`  | your phone's token from the app (comma-separate several phones) |

Optional: `GATEWAY_URL` to point at a different gateway.

Pick a platform:

- [`cloudflare-worker/`](cloudflare-worker/) — easiest, free tier, `wrangler deploy`
- [`aws-lambda/`](aws-lambda/) — Lambda + Function URL, no API Gateway needed
- [`azure-function/`](azure-function/) — consumption-plan HTTP trigger

Then on github.com: repo → Settings → Webhooks → Add webhook → your relay's
URL, content type `application/json`, your `WEBHOOK_SECRET`, events: only
**Pull requests**.
