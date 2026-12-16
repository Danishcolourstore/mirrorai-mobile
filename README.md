# MirrorAI Venue Relay (Android first, iOS next)

The phone sits between the camera and MirrorAI. The camera sends JPEGs to the phone by
FTP over the phone's hotspot (or the venue Wi-Fi). The phone keeps every original, lets
the photographer approve what guests see, and uploads through the **existing** MirrorAI
backend when there is internet. No new server, no change to the website, no production
data touched by this code until someone signs in on a real phone.

## What is in here
| Folder | What | Status |
|---|---|---|
| `core/` | Pure Kotlin: FTP server, offline queue, MirrorAI uploader, desktop test harness | **Built and tested** (19 automated tests pass) |
| `app/` | Android app (Kotlin, Jetpack Compose): sign in, choose wedding, relay service, review grid, settings | **Written, not compiled** (see below) |
| `ios/` | SwiftUI app: USB-C camera import, review, upload | **Written, not compiled** |
| `.github/workflows/android.yml` | Builds the APK on GitHub's machines | Not run yet |

## Why the APK isn't here
Building any Android app needs Google's Android SDK and Google's Maven repository. Both
are served from `dl.google.com`, which the network of the machine I built on blocks.
Everything that doesn't need Google (the whole `core/` module) was compiled and tested.

Ways to get the APK:
1. **Mac + Android Studio (simplest):** open this folder in Android Studio (Ladybug or
   newer), let it install the SDK, create `local.properties` (below), then
   Build › Build APK(s). The APK lands in `app/build/outputs/apk/debug/`.
2. **GitHub Actions:** put this folder in a private repo, add the two secrets named in
   the workflow, and the APK appears as a download on each run.
3. **Allow `dl.google.com`** for the cloud build machine, and it can be built there.

`local.properties` (never commit it):
```
sdk.dir=/Users/<you>/Library/Android/sdk
mirror.supabaseUrl=https://<project>.supabase.co
mirror.supabaseAnonKey=<the public anon key the website already uses>
```
The server address and key can also be typed in the app's Settings screen.

## Run the core tests and the desktop relay (any computer with Java 17+)
```
./gradlew :core:test
./gradlew :core:relayJar
java -jar core/build/libs/mirror-relay.jar ./inbox 2121 mirror secretpass
```
Then point a camera (or any FTP client) at this computer's IP, port 2121, user `mirror`.

## First real-world test (Samsung phone + one camera)
1. Install the APK, open it, tap **Test camera only** (no account, nothing uploads).
2. Turn on the phone's hotspot. Join it from the camera's Wi-Fi settings.
3. In the camera's FTP settings enter the address, port, user and password the app shows.
   Passive mode on, FTP (not FTPS/SFTP).
4. Tap **Start relay**, shoot 20 JPEGs, including a burst. Check all 20 appear in Frames.
5. Lock the phone for 10 minutes while shooting. Check nothing is missing.
6. Only after that, sign in to a **test wedding** and approve a few frames.

## Known limits of this prototype
- Plain FTP on the phone's own hotspot (the password is sent unencrypted on that private
  network). FTPS on the phone is a later step; the cloud gateway already does FTPS.
- RAW files are received and kept on the phone but not uploaded (the website rejects RAW).
- Android 15 limits some background work; the relay uses the "connected device" service
  type to stay running during a wedding. Needs checking on a real phone.
- Nothing here has been tested with a real camera yet.
