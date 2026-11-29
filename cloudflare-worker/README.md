# VYNOZA Push Notification Backend (Cloudflare Workers Free + D1 + FCM v1)

This directory contains the **$0-cost** push dispatch backend for VYNOZA. It verifies Firebase Auth ID tokens, verifies canonical Firestore records (`likes`, `comments`, `followers`) on database `ai-studio-android-vynoza-949a66ed-fd5d-471c-842b-9e4334b3819d`, deduplicates retries in Cloudflare D1, enforces recipient notification preferences, and sends FCM HTTP v1 data notifications.

## Manual One-Time Setup Steps

1. **Create a Least-Privilege Google Cloud Service Account** (in project `gen-lang-client-0304923032`):
   - Create service account `vynoza-push-worker`.
   - Grant a custom IAM role containing only:
     - `datastore.entities.get`
     - `datastore.entities.list`
     - `datastore.entities.delete` (only needed for stale `UNREGISTERED` FCM token cleanup)
     - `cloudmessaging.messages.create`
   - Create a JSON key locally (never commit it to Git or place it inside the Android APK).

2. **Provision Cloudflare D1 (Free Tier) & Configure Worker Secrets**:
   ```bash
   cd cloudflare-worker
   npx wrangler login
   npx wrangler d1 create vynoza-push-db
   # Copy the returned database_id into wrangler.toml and uncomment [[d1_databases]]
   npx wrangler d1 execute vynoza-push-db --remote --file=./schema.sql
   npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_EMAIL
   npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY
   npx wrangler deploy
   ```

3. **Configure the Public Worker URL in Android**:
   - Copy the deployed `https://<worker>.workers.dev` URL into AI Studio Secrets / `.env` as `VYNOZA_PUSH_WORKER_URL`.
   - The URL is public; all requests still require a valid Firebase Auth ID token (`Authorization: Bearer <token>`), and private keys remain exclusively in Cloudflare Worker Secrets.

4. **Local Tests**:
   ```bash
   node --test cloudflare-worker/test/worker.test.mjs
   ```
