# MirrorAI for iPhone and iPad (SwiftUI, first pass)

**Status: written, never compiled.** There is no Mac or Xcode in the build machine
used so far, so none of this has been built or run. Treat it as a starting point.

## What it does
- Signs in with the same MirrorAI account (Supabase Auth) and lists the studio's weddings.
- Imports new JPEGs from a camera plugged into the iPhone/iPad USB-C port, using Apple's
  ImageCaptureCore (PTP). Frames already on the card are skipped; only new shots import.
- Review grid: Approve, Hold, Remove. Approved frames upload with the same calls as the
  web app (get-upload-url, signed PUT, verify-r2-upload, reserve_photo_sort_orders,
  photos insert, display repair). Guests keep using the web gallery.
- The queue is saved to a JSON file, so frames survive the app being closed.

## Why iPhone is cable-first
iOS does not let an app keep an FTP server running in the background. A camera sending
by Wi-Fi FTP to an iPhone only works while the app is on screen (this is how
ShutterSnitch works). The cable import and Apple's background transfer are the
dependable iOS paths. Camera-to-cloud FTPS (the existing MirrorAI gateway) needs no phone.

## Build on the Mac
1. Xcode 16 or newer → File › New › Project › iOS App (SwiftUI), name `MirrorAI`,
   bundle id e.g. `com.mirrorai.studio`, minimum iOS 16.
2. Delete the generated `ContentView.swift` and app file; drag the five `.swift` files in
   `MirrorAI/` into the project.
3. Add fonts: copy `app/src/main/res/font/cormorant_light_italic.ttf` (rename to
   `CormorantGaramond-LightItalic.ttf`), add to the target and list it under
   "Fonts provided by application" in Info.
4. Run on a real iPhone (the simulator cannot see USB cameras). A free Apple ID can install
   to your own phone for 7 days; TestFlight or App Store needs the paid Apple Developer
   Program ($99/year).
5. In the app, open the server fields and enter the MirrorAI Supabase URL and the public
   anon key (the same values the website uses).

## Not done yet
- Background `URLSession` for transfers that continue after the app is suspended
  (current code asks iOS for extra time only).
- Wi-Fi FTP receive while the app is open.
- PTP/IP (Wi-Fi tethering) for Canon/Nikon; Sony's remote SDK has no iOS version.
