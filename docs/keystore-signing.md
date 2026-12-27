# ChatMe — items 9/10 report: chatMe.apk, .gitignore, debug.keystore, chatme-cloud

Branch context: `fix/rules-security-round2`. Local snapshot only
(`~/workspace/chatme-build/repo`) — nothing pushed, nothing built.
Edits made: created `repo/.gitignore`, wrote this report. `debug.keystore`
was NOT deleted/untracked; build config untouched.

## 9. chatMe.apk in remote repo root + .gitignore

Findings:
- Snapshot has **no `chatMe.apk`, no `.gitignore`** (root listing checked
  2026-12-27). Audit B6 (`audit-r2-4-settings-build.md:379`) already flagged
  the missing `.gitignore` remotely, so it is absent on the remote too, not
  just unsynced.
- Created `repo/.gitignore` locally: `*.apk` / `*.aab` / `*.ap_`, standard
  Android ignores (`.gradle/`, `**/build/`, `dist/`, `local.properties`,
  `.idea/`, `*.iml`, `.externalNativeBuild/`, `.cxx/`, `captures/`), `.env`
  (Secrets plugin reads it; `.env.example` stays trackable), `*.jks` /
  `my-upload-key.jks` (release key must never be committed).
- Deliberately **not** ignored: `debug.keystore` (tracked, CI signing depends
  on it — see §10; ignoring a tracked file does nothing anyway, and the line
  belongs in the commit that deletes it), `app/google-services.json`
  (tracked and required), `gradle/wrapper/*` (no `*.jar` rule, so a future
  wrapper jar can be committed).
- **`.gitignore` alone does not remove `chatMe.apk`.** It is already tracked,
  so `*.apk` only prevents re-adding after deletion. The snapshot-push route
  cannot delete remote files (absence in the snapshot ≠ deletion), so the
  coordinator must delete it explicitly.

Exact deletion route for the coordinator (pick one, after `.gitignore` lands
on the branch so it can't be re-added):
1. GitHub web UI (signed in as Eduzex): `Eduzex/Chatme` → switch to branch
   `fix/rules-security-round2` → open `chatMe.apk` at repo root → `…` menu →
   **Delete file** → commit to the branch. Repeat on `main` if the file also
   exists there (check both — deletion on one branch does not delete it on
   the other).
2. GitHub API: `DELETE /repos/Eduzex/Chatme/contents/chatMe.apk` with the
   file's current blob `sha` and `"branch": "fix/rules-security-round2"`
   (GET the contents endpoint first to obtain the sha).
- History: deletion in a new commit leaves the APK blob in git history.
  It is a debug-signed build already distributed via the `apk-latest`
  release, so no secret is exposed; a history rewrite is not worth it for
  this file. The win is repo size/clone speed and no stale APK being
  mistaken for the current build.

## 10. debug.keystore — usage, what breaks, safe path

### Where it is used (verified in snapshot)
- `app/build.gradle.kts:28` — `val debugKeystore = file("${rootDir}/debug.keystore")`.
- `:40-48` — `signingConfigs.debugConfig`: PKCS12, alias `androiddebugkey`,
  standard debug password hardcoded at `:44`/`:46` (value not reproduced).
  Only populated `if (debugKeystore.exists())`.
- `:60-67` — debug build type uses `debugConfig` only if the file exists.
- `:33-39` — release signing is separate: `KEYSTORE_PATH` env or
  `my-upload-key.jks` (not in repo) + `STORE_PASSWORD`/`KEY_PASSWORD` env.
  CI never builds release, so this path is currently unusable.
- `.github/workflows/build-chatme-apk.yml` — no keystore step at all. It
  relies on `actions/checkout@v4` (`:15`) bringing the committed
  `debug.keystore`, then `gradle :app:assembleDebug` (`:43-44`), renames to
  `dist/ChatMe-<version>.apk`, prints signing SHA-1 (`:52-55`), publishes to
  rolling release `apk-latest`. (The comment at `build.gradle.kts:26`
  claiming "GitHub Actions does not [provide it]" is wrong today — checkout
  provides it precisely because it is committed.)
- Docs: `audit-6-cross.md:88` (C5), `audit-r2-4-settings-build.md:360` (B4),
  `audit-round2.md:49,76` — all flag: committed debug key + in-repo password,
  distributed APK debug-signed, anyone with the repo can sign a same-signer
  "update" and shares the Google Sign-In SHA-1 trust.

### What breaks if it is simply untracked/deleted now (no secret step)
1. **Build does not fail — it silently changes signer.** The `exists()`
   guards (`:41`, `:64`) mean AGP falls back to a default debug key
   generated fresh on each ephemeral Actions runner. Every CI build would
   have a **different random signer SHA-1**.
2. **Updates break for every installed user.** Android refuses to install an
   APK over an existing app signed by a different key
   (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Users of v1.1–v1.5 would have to
   uninstall first, losing local data (E2EE identity keys, PIN, prefs;
   Firestore data survives re-login, local keys do not — partners see a key
   change). And each subsequent build would again be incompatible with the
   previous one.
3. **Google Sign-In breaks.** The SHA-1 registered in Firebase is this
   keystore's. A random per-run SHA-1 is unregistered → sign-in fails
   (developer-error class), and there is no stable SHA to register instead.
4. **AI Studio / local builds** likewise fall back to a machine-local debug
   key whose signer differs from the distributed APK.
5. **Security gain is near-zero retroactively.** The key is already in git
   history and its password is hardcoded in `build.gradle.kts`; anyone with
   a past clone or history access has it. Treat this key as burned
   regardless — untracking only stops HEAD clones from receiving it.

### Safe path A — same key via CI secret (continuity, no user breakage)
Keeps signer + Firebase SHA-1 identical; users update normally, Google
Sign-In untouched. Does **not** un-burn the key (history still holds it) —
it only stops shipping it in HEAD and makes signing explicit/fail-closed.

Exact GitHub secret name: **`CHATME_DEBUG_KEYSTORE_BASE64`**
(repo `Eduzex/Chatme` → Settings → Secrets and variables → Actions → New
repository secret; value = base64 of the current `debug.keystore` file).
Kuldeep sets it himself, or Mithu sets it in an approved signed-in browser
session — the value must never go in chat, a commit, or the APK. The
coordinator can generate the base64 locally from the snapshot file for that
one paste; it is the same key already in repo history, so this creates no
new exposure, but handle it as a credential anyway.

Workflow snippet — browser-edit `.github/workflows/build-chatme-apk.yml`
(workflow files cannot go through the snapshot/connector push), inserting
this step **after checkout (`:15`) and before "Build debug APK" (`:43`)**:

```yaml
      - name: Restore debug keystore from secret
        env:
          CHATME_DEBUG_KEYSTORE_BASE64: ${{ secrets.CHATME_DEBUG_KEYSTORE_BASE64 }}
        run: |
          if [ -z "$CHATME_DEBUG_KEYSTORE_BASE64" ]; then
            echo "::error::CHATME_DEBUG_KEYSTORE_BASE64 secret is missing - refusing to build with a random debug signer"
            exit 1
          fi
          printf '%s' "$CHATME_DEBUG_KEYSTORE_BASE64" | base64 --decode > debug.keystore
          ls -l debug.keystore
```

Fail-closed on purpose: if the secret is ever missing/renamed, CI stops
instead of silently publishing a random-signer APK that breaks updates and
Google Sign-In. Optional hardening: turn the existing SHA-1 print step
(`:52-55`) into an assertion against the known current SHA-1 (coordinator
to capture it from the last green run's log — not present in the snapshot,
so not invented here).

Order of operations (sequence matters):
1. Set secret `CHATME_DEBUG_KEYSTORE_BASE64` first.
2. Browser-edit the workflow to add the decode step. Note the workflow only
   triggers on push to `main` + `workflow_dispatch` (`:3-6`), so test on the
   branch via **workflow_dispatch** (runs the branch's workflow version).
3. Verify: printed SHA-1 in the run log is **identical** to the previous
   distributed APK's, and Kuldeep can install the new APK **over** his
   current install without uninstalling, with Google Sign-In working.
4. Only then delete `debug.keystore` from the repo (same web-UI/API delete
   route as `chatMe.apk` in §9, on the branch and later `main`) and add a
   `debug.keystore` line to `.gitignore` in that commit.
5. History purge of the old key = history rewrite + force-push (breaks
   clones/AI Studio sync). Not recommended under path A; pointless if path B
   is chosen later, since the old key is then retired anyway.

### Safe path B — new release keystore (the audits' proper fix)
Generate a real release keystore, store base64 + passwords as CI secrets
(Kuldeep sets them), build `assembleRelease` in CI, register the new SHA-1
(and SHA-256) in Firebase, remove `debug.keystore`. Cost: signer changes
**once** — every existing user must uninstall/reinstall once (local E2EE
keys/PIN lost), so it needs a heads-up message and timing Kuldeep chooses.
Benefit: signing key is no longer shared/burned.

### Decision needed from Kuldeep
- **A now, B later** (recommended): secret-move the current key this round
  (zero user disruption), schedule B when he's ready to announce a
  reinstall-once update. Or **B directly** if he'd rather take the one-time
  reinstall hit now while user count is small (~50–100).
- Either way he must personally set the GitHub secret(s) (or approve Mithu
  doing it in his signed-in browser) — that step cannot be done from the
  snapshot.
- Until he decides: do not delete/untrack `debug.keystore`, and do not add
  it to `.gitignore`.

## chatme-cloud folder review

- **Not present in the snapshot**: no `chatme-cloud/` directory anywhere
  under `repo/` (root, `app/`, `.github/` all listed), not in the snapshot
  sync path list, and not mentioned in any `~/workspace/chatme-build/*.md`
  audit. So there is no code here to review — no bugs listed rather than
  invented ones.
- If it exists only on the remote, the coordinator needs to fetch its file
  listing/contents (GitHub web UI or contents API on the branch) before any
  review; a snapshot-push also cannot delete it if it turns out to be legacy
  (same explicit-delete route as §9).
- Not to be confused with: `ChatMeCloudClient.kt` (the app's client for the
  deployed `chatme-storage` worker, `~/workspace/chatme-storage-worker/worker.js`)
  and the legacy appmedo push backend it still calls
  (`ChatMeCloudClient.kt:71`, `:590-608`) — already tracked as audit-round2
  item 11, not re-audited here. `worker.js` itself was not reviewed; that
  was not in scope for this item.
