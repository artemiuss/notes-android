# Google Cloud project for the public app

For the owner. The public app needs a Google Cloud project of its own, or nobody can connect Google Drive. The names of pages and buttons come from Google's help pages, read on 2026-12-30. The steps were carried out on 2026-12-30 up to the last one; where the console differed, the text says so. If a link below does not lead to the right page, use the menu path.

> [!WARNING]
> **If a page demands a verified domain or a verification before you can go on: stop, leave everything as it is, and write down what the page says.** Do not press **Verify Branding** or **Prepare for verification**. The app works without Drive in the meantime.

## What other people will see

| Field | Who sees it |
|---|---|
| User support email | **every user,** on Google's consent screen |
| App name | Google shows it only after a verification. What stands there instead is not confirmed |
| Developer contact information | Google only, for messages about the project |
| Name of the OAuth client | only you, in the console |
| Project name and project ID | not confirmed. Choose them as if everybody could see them |

The support email can only be the address of the account you are signed in with, or of a Google Group that you manage. **If you do not want to show your own address, create a Google Group first,** or use a separate Google account for the project. Choose the account well: the 100 places belong to this project and cannot be moved.

## Steps

Do not change the project of the personal app (Personal mode). It cannot be made public, and the personal app needs it.

### 1. Project

1. Open [Create a Project](https://console.cloud.google.com/projectcreate) (Menu > **IAM & Admin** > **Create a Project**).
2. **Project Name:** for example `Notes public`. Look at the project ID below it. **Edit** changes it, but only now, not later. No real name in either.
3. Click **Create**, wait, and select the new project at the top of the page. Check this name again at every step below.

### 2. Google Drive API

Open the [Google Drive API](https://console.cloud.google.com/apis/library/drive.googleapis.com) (Menu > **APIs & Services** > **Library**) and click **Enable**.

### 3. Branding and audience

1. Open [Branding](https://console.cloud.google.com/auth/branding) (Menu > **Google Auth platform** > **Branding**) and click **Get Started**.
2. **App name:** `Notes`. **User support email:** see above. **Next**.
3. **Audience:** **External**. **Next**. Not Personal: that cannot be changed later.
4. **Contact Information:** an address that you read. **Next**.
5. Agree to the user data policy, **Continue**, **Create**.
6. On the Branding page, enter the addresses, because **Publish app** does not work without them:
   - **Application home page:** `https://artemiuss.github.io/notes-android/`
   - **Application privacy policy link:** `https://artemiuss.github.io/notes-android/privacy.html`
   - **Authorized domains:** `artemiuss.github.io`. Whether Google accepts it is not confirmed yet.

   The pages are in the branch `gh-pages`, which must not be deleted. Leave **App logo** and the terms of service empty. A logo needs a verification.

### 4. Permission for Drive

1. Open [Data Access](https://console.cloud.google.com/auth/scopes) (Menu > **Google Auth platform** > **Data Access**) and click **Add or Remove Scopes**.
2. Find this scope in the table, or enter it under **Manually add scopes**:

   ```
   https://www.googleapis.com/auth/drive
   ```

   Not `drive.file` or `drive.readonly`, which look similar.
3. Click **Update**, and **Save** if the page has that button; Google's pages name both. The scope should now be in the table of restricted scopes.

The page may ask for a justification and a video. They belong to the verification: leave them empty.

### 5. Android client

1. Open [Clients](https://console.cloud.google.com/auth/clients) (Menu > **Google Auth platform** > **Clients**) and click **Create Client**.
2. **Application type:** **Android**. **Name:** for example `Notes APK`.
3. **Package name:**

   ```
   io.github.artemiuss.mdnotes
   ```
4. **SHA-1 certificate fingerprint:**

   ```
   13:3B:73:2C:38:EC:8C:05:C2:90:2C:FA:1B:53:FE:FB:56:CC:1C:4B
   ```
5. Click **Create**. Nothing has to be downloaded or copied into the app: Google recognizes it by these two values. Verifying the ownership of the app is optional; skip it.

If the console says that these values are already in use, they are registered in another project. Stop and write down the message.

### 6. In production

1. Open [Audience](https://console.cloud.google.com/auth/audience) (Menu > **Google Auth platform** > **Audience**). **User type** must be **External**.
2. Under **Publishing status**, click **Publish app** and confirm. What the confirmation says is not described in Google's help.
3. The status must now be **In production**. If it stays **Testing**, only listed test users can sign in, and only for 7 days at a time.

Without the addresses from step 3, the button is grey, and the console says: "Valid app name, support email, homepage url, and privacy policy url are required for switching the app to external production mode."

A note that the app needs verification is expected and can stay. It means the warning for users and the limit of 100 people.

## Check it before the release

1. Google says that changes can take from 5 minutes to a few hours.
2. Install the APK that will be published on a phone and tap **Connect Google Drive**. Use a folder with copies of notes, not the real one.
3. Google should show the warning and let you continue. Write down what the screens say, and which name and address they show.
4. Sync a note in both directions.
5. If possible, repeat the sign-in with a second Google account. It shows that the app is not limited to the owner.

Each account that connects takes one of the 100 places for good; probably that includes your own. The **Audience** page shows how many are used.

## Later

- Read the messages that Google sends to the contact address. It may delete clients that are not used for a long time; a deleted one can be restored within 30 days.
- Do not add other scopes or a logo.

## Sources

- [Create a project](https://developers.google.com/workspace/guides/create-project), [enable an API](https://developers.google.com/workspace/guides/enable-apis), [consent screen](https://developers.google.com/workspace/guides/configure-oauth-consent), [Android client](https://developers.google.com/workspace/guides/create-credentials)
- [Audience, status and the limit of 100](https://support.google.com/cloud/answer/15549945), [branding](https://support.google.com/cloud/answer/15549049), [clients](https://support.google.com/cloud/answer/15549257), [data access](https://support.google.com/cloud/answer/15549135), [unverified apps](https://support.google.com/cloud/answer/7454865)
