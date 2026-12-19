# Cloud drives in Sorted: one-time setup

Sorted can browse Google Drive, Dropbox and OneDrive (Settings → Connections → Add connection).
## Google Drive with the official APK

Open Settings → Connections → Add connection → Google Drive → Sign in with Google. Choose your account and review the full Drive permission. If you agree, authorize access, then test and save the connection. The official release uses Sorted’s registered Android client. You can skip the developer setup shown in version 1.0.0.

Google has not yet verified full Drive access. An unverified-app warning or user limit may apply. Only grant access if you trust the app. You can disconnect in Settings and revoke access at [Google Account connections](https://myaccount.google.com/connections).

## Developer setup and other providers

Dropbox and OneDrive use your own app registrations. For a separately signed Android build, register your own Google client for its package and signing certificate.

| Value Sorted uses | |
|---|---|
| Package name | `com.shigarui.sorted` |
| Signing SHA-1 | Open Sorted → User Manual → tap **Copy Signing SHA-1** (reads this build's keystore fingerprint dynamically) |
| OneDrive redirect URI | `com.shigarui.sorted://oauth/onedrive` |

Use `apksigner verify --print-certs Sorted-1.0.0.apk` and copy the SHA-1 digest for the APK you installed.

### Google Drive for a separately signed build

Enable the Drive API in your Google Cloud project. Configure OAuth branding and audience, declare the full Drive scope (`https://www.googleapis.com/auth/drive`) and register an Android client using the package and signing SHA-1 above. For a project in Testing, add your test account under Audience. Follow [Google’s verification requirements](https://support.google.com/cloud/answer/13464321) before wider distribution.

## Dropbox (about 3 minutes)

1. Go to dropbox.com/developers/apps → Create app → **Scoped access** → **Full Dropbox** → any unique name.
2. Permissions tab: tick `files.metadata.read`, `files.metadata.write`, `files.content.read`, `files.content.write`,
   `account_info.read` → Submit.
3. Settings tab: copy the **App key** (not the secret). No redirect URI is needed.
4. In Sorted: Add connection → Dropbox → paste the App key → Sign in → Allow in the browser → copy the code Dropbox
   shows → paste it into "Code from Dropbox" → Finish → Test → Save.

## OneDrive (about 5 minutes)

1. Go to entra.microsoft.com (or portal.azure.com) → App registrations → New registration.
2. Name "Sorted"; Supported account types: **Accounts in any organizational directory and personal Microsoft accounts**.
3. Redirect URI: platform **Public client/native (mobile & desktop)** → `com.shigarui.sorted://oauth/onedrive` → Register.
4. Copy the **Application (client) ID** from the Overview page.
5. In Sorted: Add connection → OneDrive → paste the client ID → Sign in with Microsoft → sign in → Accept → you come back to
   Sorted signed in → Test → Save.

Work or school accounts: your organisation may require an admin to approve "Files.ReadWrite.All" before you can sign in.

## How it behaves

- Deletes go to each service's trash / deleted files, so they can be restored there.
- Google Docs, Sheets and Slides show as `.docx`, `.xlsx`, `.pptx` and download as those Office files; uploading a file
  with the same name replaces its content rather than making a duplicate.
- Only "My Drive" (Google) and your own files are shown; "Shared with me" and shared drives aren't included yet.
- Sign-ins are stored encrypted on the phone (Android Keystore). If a provider says to sign in again, edit the connection
  and press "Sign in again".
