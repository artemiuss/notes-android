# Google Cloud project of the public app

For the owner: what was set up on 2026-12-30, and what must stay as it is. The public app needs this project, or nobody can connect Google Drive. The project of the personal app (Personal mode) is a different one.

## What exists

| Where | Value |
|---|---|
| Project | `Notes public`, with the Google Drive API enabled |
| [Branding](https://console.cloud.google.com/auth/branding): app name | `Notes` |
| User support email and developer contact | the Google Group `notes-apk-support@googlegroups.com` |
| Application home page | `https://artemiuss.github.io/notes-android/` |
| Application privacy policy link | `https://artemiuss.github.io/notes-android/privacy.html` |
| Authorized domain | `artemiuss.github.io` |
| App logo, terms of service | empty |
| [Audience](https://console.cloud.google.com/auth/audience): user type, status | **External**, **In production** |
| [Data Access](https://console.cloud.google.com/auth/scopes): the only scope | `https://www.googleapis.com/auth/drive` (restricted) |
| [Clients](https://console.cloud.google.com/auth/clients): `Notes APK`, type Android | package `io.github.artemiuss.mdnotes`, SHA-1 `13:3B:73:2C:38:EC:8C:05:C2:90:2C:FA:1B:53:FE:FB:56:CC:1C:4B` |

The app contains no ID or key of the project. Google recognizes it by the package name and the signing key.

## What the console said

- **Before the two addresses were entered,** "Publish app" was not active: "Valid app name, support email, homepage url, and privacy policy url are required for switching the app to external production mode."
- **The domain** was accepted without a proof of ownership.
- **The confirmation:** "Push to production? Your app will be available to any user with a Google Account. If your app's configuration has more than 10 domains, has a logo, or requests sensitive or restricted scopes, you will need to submit for verification."
- **Afterwards:** "Your app requires verification." and "Your branding is not being shown to users." The limit is shown as "0 users / 100 user cap".
- **The client:** there was no message that the package name with this signing key is already in use.

No verification was requested. The two messages can stay. They mean that users see a warning, and that at most 100 people can connect Drive.

**What users see** (sign-in with the public build on Android 16, 2026-12-30): "Google hasn't verified this app" with the support address, **Go to Notes (unsafe)**, then "Notes wants access to your Google Account" with the right to see, edit, create and delete all Drive files, and **Continue**. So the name of the app is shown, although [Google's help](https://support.google.com/cloud/answer/15549049) says otherwise. Afterwards, a note was synced in both directions.

## Do not change

- **The branch `gh-pages` and the addresses of its two pages.** Branding points to them.
- **Package name, SHA-1 and the signing key.** Without them, nobody can sign in, and with another key the app cannot be updated.
- **User type and status.** In **Testing**, only listed test users can sign in, and only for 7 days at a time.
- **The scope.** `drive.file` and `drive.readonly` look similar but are not enough.
- **No logo and no other scopes.** Do not press **Verify Branding** or **Prepare for verification** either: the verification is a [separate decision](google-play/README.md).
- **The project itself.** The limit of 100 people belongs to it and cannot be reset or moved.
- **The Google Group.** Everybody must be able to write to it, and only the owner may read it, because the privacy policy promises that.
- **The project of the personal app.** It cannot be made public, and the personal app needs it.

## To look at from time to time

- The messages in the Google Group, also those from Google. Google may delete clients that are not used for a long time; a deleted one can be restored within 30 days.
- The number of users on the **Audience** page. Each account that connects takes one of the 100 places for good, probably also the owner's.

## Sources

- [Audience, status and the limit of 100](https://support.google.com/cloud/answer/15549945), [branding](https://support.google.com/cloud/answer/15549049), [clients](https://support.google.com/cloud/answer/15549257), [data access](https://support.google.com/cloud/answer/15549135), [unverified apps](https://support.google.com/cloud/answer/7454865)
- [Create a project](https://developers.google.com/workspace/guides/create-project), [enable an API](https://developers.google.com/workspace/guides/enable-apis), [consent screen](https://developers.google.com/workspace/guides/configure-oauth-consent), [Android client](https://developers.google.com/workspace/guides/create-credentials)
