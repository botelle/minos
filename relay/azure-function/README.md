# Azure Function relay

Consumption plan; free grant covers any realistic PR volume. Needs the
[Azure Functions Core Tools](https://learn.microsoft.com/azure/azure-functions/functions-run-local)
and the Azure CLI.

```sh
cd relay/azure-function
az group create -n minos-relay -l eastus
az storage account create -n minosrelay$RANDOM -g minos-relay -l eastus --sku Standard_LRS
az functionapp create -n minos-relay-<yourname> -g minos-relay \
  --storage-account <the-storage-account> --consumption-plan-location eastus \
  --runtime python --runtime-version 3.11 --functions-version 4 --os-type Linux
func azure functionapp publish minos-relay-<yourname>
az functionapp config appsettings set -n minos-relay-<yourname> -g minos-relay --settings \
  WEBHOOK_SECRET=<openssl rand -hex 32> \
  DEVICE_TOKENS=<token from Minos → Settings → Notification setup guide>
```

Webhook URL is `https://minos-relay-<yourname>.azurewebsites.net/api/webhook`.

GitHub: repo → Settings → Webhooks → Add webhook → that URL, content type
`application/json`, secret = the same `WEBHOOK_SECRET`, events: only
**Pull requests**. The test ping should return `{"pong": true}`.

`requirements.txt` needs one line: `azure-functions`. `host.json` can be the
default from `func init`.
