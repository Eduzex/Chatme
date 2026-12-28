# ChatMe architecture (round 3 notes)

## Layers
- `ui/screens`, `ui/components` — Compose UI only; no Firestore calls.
- `data/repository` — business logic + Firestore (named database
  `ai-studio-android-linkupme-9f4a3d63-2a12-4b2c-942b-91e9656b23a5`).
- `data/util` — storage/push clients, notifications, prefs.
- `call` — WebRTC mesh, incoming-call foreground service, missed calls.
- `chatme-cloud/` — push/upload backend (appmedo). Deploy separately;
  never deploy without Kuldeep's approval.

## Config / secrets
- No API keys in the APK or repo. Storage key lives in the Cloudflare
  Worker secret; GIPHY key in the Worker secret; push backend env vars
  (`FIREBASE_*`, `SUPABASE_*`, optional `FIRESTORE_DATABASE_ID`) live on
  the backend host only.
- Firebase ID token is attached only to `STORAGE_HOST`
  (`ChatMeCloudClient.isStorageUrl`) and the push backend.

## Push contract
Backend sends **data-only, high-priority** FCM. The app renders
messages (MessagingStyle + sender photo) and calls (CallStyle
Answer/Decline via `IncomingCallService`) itself, including when
killed. Call pushes carry `type=call, callId, callerId, senderName,
senderImage, chatId, groupId, isVideo`.

## State
`CallManager.state` StateFlow is the single call state; UI collects it.
Notification dedupe/masking lives in `ChatNotificationManager`.
