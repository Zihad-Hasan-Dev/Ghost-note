# Ghost Notes — Privacy Policy

**Effective:** version 1.0.0. **Applies to:** the Ghost Notes app for Android and iOS.

Ghost Notes is a personal app. It has no accounts, no servers of its own, no analytics, no advertising and no
social features. Everything you make stays on your device unless you choose to export it.

## What the app stores, and where
| Data | Where it is kept | Leaves the device? |
|---|---|---|
| Your ghosts (notes, handwriting, drawings, photos, audio, stickers, 3D objects), their styles, folders, collections, labels, tags | The app's private storage (a local SQLite database and files) | Only in a backup or export **you** start |
| Places and the GPS positions of your ghosts | Same | Same |
| Visits to your saved places, location history | Same; you can limit how long they are kept or clear them (Settings → Privacy & data) | Same |
| AR placement data (surface pictures, positions relative to them, iOS AR maps) | Same | Same |
| Security settings (the PIN's salted fingerprint, biometric settings) | Android Keystore / iOS Keychain | Never — not even in backups |
| Diagnostic logs (no titles or note text) | The app's private storage, rotated | Only if you share them yourself |

Android's automatic cloud backup is turned off for this app, and on iOS the app's data is excluded from iCloud backup.

## Permissions
- **Location** (while using the app): tags ghosts with where you made them, finds ghosts near you, shows you on the map,
  records visits to places you saved, unlocks trail stops. Processed on the device only. Not used in the background.
- **Camera:** the AR view and taking photos. Images are not uploaded.
- **Microphone:** recording audio ghosts, only while you record.
- **Notifications:** time capsules that can be opened, and reminders you set. Scheduled locally.
- **Biometrics** (optional): unlocking the app or protected ghosts. The app never sees your fingerprint or face; the system
  only tells it whether the check passed.

## Network
The only network connection the app ever makes is downloading street-map tiles from **OpenFreeMap** (`tiles.openfreemap.org`),
and only while you have turned on "Download street map tiles" (off by default). The tile server sees your IP address and which
map areas you view, as any website would; it never receives your ghosts, places, positions or anything you create. All
connections use HTTPS. Settings → Privacy & data shows every request made in the current session.

AR on Android uses Google Play Services for AR (ARCore), which Google installs and updates; its data handling is described in
Google's privacy policy. Ghost Notes does not use ARCore's cloud features (Cloud Anchors, Geospatial API).

## Sharing and export
Ghost Notes shares nothing by itself. When you export a ghost, a drawing or a full backup (optionally encrypted with your
password), the file goes only where you choose in the system "Save as" dialog or share sheet.

## Your control
- Delete a ghost: it goes to the trash, then is deleted for good (SQLite secure delete overwrites removed data).
- Settings → Privacy & data → **Delete all my data** removes everything the app stores, including security settings.
- Uninstalling the app removes all of its data (local backups too — export one first if you want to keep it).

## Children
The app collects no personal data from anyone, children included.

## Changes
A change to this policy will be described in the app's release notes and in this document's history.

## Contact
Questions about this policy: use the contact address published with the app's store listing.
