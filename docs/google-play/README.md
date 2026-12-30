# Publishing on Google Play: what it takes

Status: postponed by the owner on 2026-12-30. The app is published as an APK on GitHub instead. Nothing has been submitted to Google Play or bought. The license is decided (GPL-3.0). The next step would be the name; "Markfold" was suggested. The Google pages were read on 2026-12-30.

## The main question: access to Drive

The app needs the `drive` scope. The narrower `drive.file` does not show files that were created on the computer (experiment E1 in the specification), so it is no alternative.

| Question | What Google says | Meaning for this app |
|---|---|---|
| May a notes app use `drive`? | Restricted scope. Permitted types include "productivity and education" apps, with "note-taking" as an example ([scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)) | the type of app fits; Google still decides after a review |
| Is a security assessment needed? | Needed "if you store or transmit restricted scope data on servers", and for apps that can access the data "from or through a third-party server" ([verification](https://developers.google.com/identity/protocols/oauth2/production-readiness/restricted-scope-verification)) | the app has no server, so probably not. No page says so outright: **ask Google during the verification** |
| How often? | At least every 12 months, if it is needed. No price on the pages that were read | a yearly cost would hardly make sense for a free app |
| How long does it take? | "Can potentially take several weeks" | start before the closed test ends |
| Without verification? | A warning at sign-in and at most 100 new users in the lifetime of the project ([audience](https://support.google.com/cloud/answer/15549945)) | enough for a closed test and for a small release on GitHub, not for Google Play |

The Personal project of the owner's build cannot be converted. The APK on GitHub has an [External project](../google-cloud-setup.md), which is in production but not verified. Google Play needs a verified one, with a new OAuth client for the key that Play signs with. Whether that can be the same project is not decided.

## What has to exist

| What | Who | State |
|---|---|---|
| Developer account | owner | missing. For personal accounts created after 13 November 2023: a [closed test](https://support.google.com/googleplay/android-developer/answer/14151465) with at least 12 testers for 14 days in a row |
| Own domain, verified in Search Console, with a home page and the privacy policy | owner | would be bought after the name is chosen. The verification asks for both on a domain of our own, and developers report that `github.io` is [not always accepted](https://discuss.google.dev/t/google-oauth-domain-not-found-for-verified-github-pages-domain/404025). On 2026-12-30 the console took `artemiuss.github.io` as an authorized domain without a proof of ownership. That says nothing about the verification |
| Name of the app | owner | open. "Notes" alone cannot be found in the store |
| License of the source code | owner | GPL-3.0, decided on 2026-12-30 |
| External project in Google Cloud with an OAuth client | owner | [exists](../google-cloud-setup.md) for the APK on GitHub, not verified. A client for the key of Play is missing |
| Reasons for the scope and a demo video with the sign-in in English | can be prepared | after the name is chosen |
| [Privacy policy](https://artemiuss.github.io/notes-android/privacy.html) | published for the release on GitHub | would need the new name and a page on the own domain |
| [Store texts](store-listing.md) in English and Russian | draft | name is missing |
| Screenshots, icon 512 × 512, feature graphic 1024 × 500 | can be prepared | after the name is chosen |
| App bundle (`.aab`) signed with an upload key | can be prepared | `./gradlew :app:bundleRelease` |

## Data safety form

The form and a link to a privacy policy are required for every app, also for one that collects nothing ([help](https://support.google.com/googleplay/android-developer/answer/10787469)). For Google, "collect" means sending data off the device. The app sends the notes to the user's own Google Drive and nowhere else. Whether that has to be declared as collection of user files is **not settled** and has to be checked against the wording in the Play Console before the form is filled in.

Facts for the answers: no server of our own, no analytics, no advertising, no crash reporting. Requests go to Google over HTTPS and, only if the user checks for a new version or updates the app, to GitHub, without any data about the user. **A version for Google Play must be built with `-Pnotes.noSelfUpdate`,** because Google Play forbids apps that update themselves. This leaves out the look at GitHub, the update and its two permissions. The notes and the e-mail address of the account are stored on the phone. Notes can be deleted in the app, in Drive, and by uninstalling it.

## Recommended order

1. The owner decides about the name and buys the domain.
2. The final review (stage 5). The two weeks on a copy of real notes (stage 4) were dropped by the owner; the closed test takes their place.
3. Home page and privacy policy on the own domain, then the verification with the question about the assessment.
4. Closed test, then the public release. Testers can use the app without connecting Google Drive. If Google insists on a yearly assessment, stay with the personal version or offer the APK on GitHub.
