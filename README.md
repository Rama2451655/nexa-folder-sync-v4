# Triovision FolderSync (OneDrive)

Android app: sign in to OneDrive, paste a destination path, pick one or many local folders,
tap **Upload**. Files stream straight to OneDrive - nothing is stored or copied on the phone.

## 1. One-time Azure setup (fixes AADSTS500011)
Entra ID -> App registrations -> app `8fbd7beb-945c-4e8b-b7b8-c83c950f890d`

1. **Authentication -> Add a platform -> Mobile and desktop applications**
   (NOT "Android", NOT "Single-page application").
2. Under *Custom redirect URIs* enter exactly: `folderbridge://auth` -> Configure -> Save.
3. **Advanced settings -> Allow public client flows = Yes** -> Save.
4. **API permissions** (Microsoft Graph, delegated): `Files.ReadWrite.All`, `offline_access`, `User.Read`.
   `Files.ReadWrite.All` is required for **SharePoint / shared links** (without it: `HTTP 403: Access denied`).
   Click **Grant admin consent for <tenant>** once (you need Global/Application admin). Do NOT forget this step.
5. **Supported account types**: if you sign in with both work and personal accounts choose
   "any organizational directory and personal Microsoft accounts". If the app is single-tenant,
   set `TENANT` in `app/build.gradle.kts` to your Tenant ID instead of `common`.

Client ID / tenant / redirect URI live in `app/build.gradle.kts` (`buildConfigField`).

## 2. Build the APK
**Android Studio (Koala or newer, JDK 17):** File -> Open this folder -> wait for Gradle sync (it downloads Gradle 8.7 automatically) ->
Build -> Build APK(s). Output: `app/build/outputs/apk/debug/app-debug.apk`.

**No Android Studio:** push this folder to a GitHub repo; the workflow in
`.github/workflows/build.yml` builds the APK with Gradle 8.7 / JDK 17 (Actions -> latest run -> Artifacts).

## 3. Using the app
1. **Sign in** to OneDrive (once; the session is kept, encrypted).
2. Type or paste the OneDrive destination, e.g. `Documents/Projects/Site1` (blank = OneDrive root).
   Every folder you upload is created *inside* that path, keeping its own name.
3. **Select folders**: pick a location once, then every sub-folder shows as a card with a check box.
   Tick as many as you want (like selecting photos in a gallery), tap the arrow on a card to go
   deeper (ticks are kept), **Select all** ticks everything on the current screen, then **Done**.
4. **Upload**. Live progress, speed and ETA; **Cancel upload** stops it.
   Optional switch: *Skip files already in OneDrive* (same name and size) - re-runs and retries
   only send what is missing.

## Why it is fast
- Many files upload at the same time (12 tiny-file lanes, 4 medium-file lanes, 2 large-file lanes, HTTP/2).
- Folders are scanned with one query per folder instead of one per file, and in parallel.
- All OneDrive folders are created up front, 20 per request.
- Files up to 60 MB go as one streaming PUT (fewest round trips); bigger ones in ~16 MiB chunks; the sign-in token is cached in memory.
- Real speed is still limited by your phone's upload bandwidth.

## Technical notes
- OAuth 2.0 authorization code + PKCE, no client secret. Tokens in EncryptedSharedPreferences.
- Files up to 60 MB: one streaming PUT. Larger: Graph upload session in ~16 MiB chunks.
- Automatic retry/back-off for network errors, HTTP 429 and 5xx; one shared token refresh on 401.
- Existing files with the same name in OneDrive are replaced.
- Android's folder picker cannot select a storage root or the Download folder; pick a subfolder
  inside it and tick the folders you need.
- Uploads run in a foreground service: you can lock the screen, switch apps or close the app. Progress and Cancel are in the notification.

## Design
Plain Material 3: one blue accent, neutral surfaces, system sans-serif font, real vector icons (no emoji),
light and dark theme that follow the phone setting. All colours live in `res/values/colors.xml`
(and `values-night/colors.xml`), so the whole look can be retuned in one place.

## App icon
Flat adaptive icon (blue tile, white folder with an upload arrow) plus a monochrome layer for Android 13+
themed icons. Files: `drawable/ic_launcher_foreground.xml`, `values/colors.xml` (`ic_launcher_bg`),
`mipmap-anydpi-v26/ic_launcher*.xml`.

## Pasting a shared folder
Use the link from OneDrive / SharePoint -> open the folder -> **Share** -> **Copy link**.
Addresses copied from the browser (`.../my?id=...&fromShare=true&share=...`) are not sharing links;
the app now rebuilds the real link from them where possible, otherwise it tells you what to paste instead of
showing Microsoft's raw "400 Bad Request" page.

## Permissions and admin approval
| Mode | Asks Microsoft for | Needs an admin? |
|---|---|---|
| **Standard** (default) | `Files.ReadWrite`, `User.Read`, `offline_access` | Not in most organisations |
| **SharePoint mode** (switch on the main screen) | `Files.ReadWrite.All`, `Sites.ReadWrite.All`, `User.Read`, `offline_access` | Usually yes, once |

* Standard mode covers your own OneDrive folders. Folders someone else shared with you, and SharePoint
  sites, need SharePoint mode (Microsoft only lets `*.All` permissions open other people's items).
* If Microsoft still shows "Need admin approval", the organisation blocks user consent for this app.
  The app then explains this and can copy a link for the IT admin that approves exactly the permissions of
  the current mode.
* Fixed: SharePoint mode used to be ON by default, so a fresh or updated install asked for admin-only
  permissions without the user choosing it. Standard mode is now the default.
