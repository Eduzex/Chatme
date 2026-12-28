# ChatMe emulator tests

Instrumented Compose UI tests live in
`app/src/androidTest/java/com/example/ChatMeEmulatorUiTest.kt`.
They use fake data only — no real Gmail/Firebase account. Screens that need
repositories (chat list, conversation, group, settings) are covered through
their pure sub-composables (cards, bubbles, poll dialog/bubble, error-log
section); login, view-once viewer and incoming-call screen render directly.

Covered: login screen, chat/group cards (+typing), conversation bubble,
view-once placeholder tap, group bubble, poll create dialog, poll vote,
error-log section, view-once viewer (no save button), incoming call
accept/decline.

## CI workflow to add (browser edit — connector cannot push workflow files)

Create `.github/workflows/emulator-tests.yml` with exactly:

```yaml
name: Emulator Tests

on:
  workflow_dispatch:
  push:
    branches: [fix/calls-media-round3]

jobs:
  emulator:
    runs-on: ubuntu-latest
    timeout-minutes: 30
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '21'
      - name: Install Android SDK packages
        run: |
          yes | sdkmanager --licenses > /dev/null || true
          sdkmanager "platforms;android-36.1" "build-tools;36.0.0"
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '9.3.1'
      - name: Enable KVM
        run: |
          echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
          sudo udevadm control --reload-rules
          sudo udevadm trigger --name-match=kvm
      - name: Run instrumented tests on emulator
        uses: reactivecircus/android-emulator-runner@v2
        with:
          api-level: 34
          arch: x86_64
          profile: pixel_6
          disable-animations: true
          script: gradle :app:connectedDebugAndroidTest --stacktrace
      - name: Upload test reports
        if: always()
        uses: actions/upload-artifact@v4
        with:
          name: emulator-test-reports
          path: app/build/reports/androidTests/
```

Notes:
- No `gradlew` in repo, so CI uses installed Gradle 9.3.1 (same as APK workflow).
- API 34 emulator: app minSdk 24 / targetSdk 36, runs fine; full-screen-intent
  permission behaviour (Android 14+) is API 34, so this also covers that path.
- Firebase emulator is not needed for these UI tests (fake data). Repository
  rules tests stay in `firestore.test.js` (needs JDK + firebase-tools).
