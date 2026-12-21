# VYNOZA Backend & Firestore Deployment Guide (Cloudflare Workers + D1 + FCM v1)

This directory contains the Cloudflare Worker backend for VYNOZA:
- Push notifications (FCM HTTP v1) & event deduplication (D1 optional, recommended)
- Private Direct Messaging (`/messages/open`, `/messages/send`, `/messages/request/respond`, `/messages/receipt`)
- Discover, public profile serialization, and share landing pages (`/u/:id`, `/v/:id`)
- Owner-only Admin endpoints (`/admin/verified/*`, `/admin/users/*`, `/admin/music/*`, `/admin/moderation/*`, `/admin/update-diagnostics/*`)

Target Firebase Project & Firestore Database:
- **Firebase Project ID:** `gen-lang-client-0304923032`
- **Firestore Database ID:** `ai-studio-android-vynoza-949a66ed-fd5d-471c-842b-9e4334b3819d`
- **Worker Name:** `vynoza-push`
- **Public Worker URL:** `https://vynoza-push.abubakarbako968.workers.dev`

> **Important:** The live `"Private messaging is currently unavailable or restricted."` / `PERMISSION_DENIED` errors occur when the deployed `firestore.rules` and Cloudflare Worker lag behind the workspace. Both **Firestore rules/indexes** and the **Cloudflare Worker** must be deployed together.

## 1. Google Cloud Service Account (Least-Privilege IAM)

In project `gen-lang-client-0304923032`, configure service account `vynoza-push-worker` with a custom IAM role granting only the permissions the Worker needs:
- `datastore.entities.get`
- `datastore.entities.list`
- `datastore.entities.create` (required for `/messages/*`, `/admin/verified/*`, `admin_audit_logs`)
- `datastore.entities.update` (required for `/messages/*`, `/admin/*`, profile verified badge sync)
- `datastore.entities.delete` (required for stale `UNREGISTERED` FCM token cleanup and block/follow cleanup)
- `cloudmessaging.messages.create` (required for FCM v1 push dispatch)
- `firebaseauth.users.get` and `firebaseauth.users.update` (required only if using Admin User Management restrict/restore)

Generate a JSON key locally and **never** commit it to Git or place it inside the Android APK.

## 2. Deploy Firestore Rules & Indexes (from repo root)

Verify `firebase.json` points to database `ai-studio-android-vynoza-949a66ed-fd5d-471c-842b-9e4334b3819d`, `firestore.rules`, and `firestore.indexes.json`, then run:

```bash
firebase login
firebase deploy --only firestore:rules,firestore:indexes --project gen-lang-client-0304923032
```

This activates:
- `match /conversations/{conversationId}` and `match /messages/{messageId}` (strict participant isolation & block/privacy enforcement)
- `users_public/{uid}.messagePrivacy` field validation and owner update rule
- Server-only `match /verified_accounts/{userId} { allow read, write: if false; }`
- Composite index on `conversations` (`participantIds` `CONTAINS` + `lastMessageAtMs` `DESCENDING`)

## 3. Configure Secrets & Deploy Cloudflare Worker

### Required Worker Secrets
```bash
cd cloudflare-worker
npx wrangler login
npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_EMAIL
npx wrangler secret put FIREBASE_SERVICE_ACCOUNT_PRIVATE_KEY
npx wrangler secret put LIBRARY_OWNER_UID
npx wrangler secret put ADMIN_SETUP_PASSWORD
```

### Optional D1 Setup (Recommended for Durable Push Dedup & OAuth Token Cache)
```bash
npx wrangler d1 create vynoza-push-db
# Paste the returned database_id into wrangler.toml and uncomment [[d1_databases]]
npx wrangler d1 execute vynoza-push-db --remote --file=./schema.sql
```

### Optional Additional Secrets / Vars
- `CLOUDINARY_CLOUD_NAME`, `CLOUDINARY_API_KEY`, `CLOUDINARY_API_SECRET` (only for Admin Music uploads)
- `MESSAGE_RATE_LIMIT_PER_MINUTE` (optional override for DM send rate limiting)

### Deploy the Worker
```bash
npx wrangler deploy
```

## 4. Verify Android Configuration

Confirm AI Studio Secrets / `.env` contains:
```env
VYNOZA_PUSH_WORKER_URL=https://vynoza-push.abubakarbako968.workers.dev
```
(The URL is public; all privileged/DM routes require a valid Firebase Auth ID token via `Authorization: Bearer <token>`.)

## 5. Run Local Tests Before Deploying

From repository root:
```bash
node --test cloudflare-worker/test/worker.test.mjs
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:assembleDebug --console=plain
```

## 6. Post-Deployment Live Verification Checklist

1. **Inbox (`Messages` / `Requests` / `Activity`)**: Open Inbox on a signed-in account — verify no spinner hang and no `"Private messaging is currently unavailable or restricted."` error. Confirm empty state `"No messages yet"` appears if there are no threads.
2. **Public Profile -> Message**: Open another creator's profile (e.g., `@maryam_nxh9vh`) and tap **Message** — verify it opens the canonical chat with no `Not found` or `PERMISSION_DENIED` banner.
3. **Send / Receive & Message Requests**: Send a message to a creator who does not follow you — verify it lands in their **Requests** tab and accepts/declines/blocks cleanly.
4. **Messaging Privacy Settings**: Settings -> Privacy -> switch between **Everyone**, **People I follow**, and **Nobody** — verify it persists with no `PERMISSION_DENIED`.
5. **Read Receipts & Unread Counts**: Confirm opening a thread clears the unread badge and updates sender status (`Sent` -> `Delivered` -> `Read`).
6. **Guest Mode**: Sign out -> **Continue as Guest** — verify browsing works and posting/liking/commenting/following/messaging prompt sign-in.
7. **Verified Accounts Manager**: Sign in as owner -> Admin Dashboard -> **Verified Accounts** — verify search by username/display name/UID, permanent owner protection, grant/revoke with audit log, and badge sync across profiles/feed/comments/messages.
