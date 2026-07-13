# Cloudflare Worker relay

Free tier covers any realistic PR volume. Needs a Cloudflare account and
`npm install -g wrangler`.

```sh
cd relay/cloudflare-worker
wrangler deploy                       # prints your worker URL
wrangler secret put WEBHOOK_SECRET    # paste a random string (openssl rand -hex 32)
wrangler secret put DEVICE_TOKENS     # paste the token from Minos → Settings → Notification setup guide
```

Then add the GitHub webhook: repo → Settings → Webhooks → Add webhook →
Payload URL = the worker URL, content type `application/json`, secret = the
same `WEBHOOK_SECRET`, events: only **Pull requests**. GitHub's test ping
should return `{"pong":true}`.
