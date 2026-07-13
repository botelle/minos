# AWS Lambda relay

Free tier covers any realistic PR volume. No API Gateway needed — a Function
URL is enough.

1. AWS console → Lambda → **Create function** → Python 3.12, defaults.
2. Paste `lambda_function.py` into the code editor → **Deploy**.
3. Configuration → Environment variables:
   - `WEBHOOK_SECRET` = a random string (`openssl rand -hex 32`)
   - `DEVICE_TOKENS` = the token from Minos → Settings → Notification setup guide
4. Configuration → Function URL → **Create function URL**, auth type **NONE**
   (the HMAC signature is the auth). Copy the URL.
5. GitHub: repo → Settings → Webhooks → Add webhook → Payload URL = the
   function URL, content type `application/json`, secret = the same
   `WEBHOOK_SECRET`, events: only **Pull requests**.

GitHub's test ping should return `{"pong": true}`.

CLI equivalent, if you prefer:

```sh
zip relay.zip lambda_function.py
aws lambda create-function --function-name minos-relay \
  --runtime python3.12 --handler lambda_function.lambda_handler \
  --zip-file fileb://relay.zip --role <your-basic-execution-role-arn> \
  --environment "Variables={WEBHOOK_SECRET=…,DEVICE_TOKENS=…}"
aws lambda create-function-url-config --function-name minos-relay --auth-type NONE
aws lambda add-permission --function-name minos-relay --statement-id public-url \
  --action lambda:InvokeFunctionUrl --principal '*' --function-url-auth-type NONE
```
