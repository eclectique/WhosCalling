# Who's calling (Android) · Хто дзвонить

An Android caller-ID and call-blocking app for Ukrainian numbers. While the phone is still ringing, it looks the number up in the
public directory [telefonnyjdovidnyk.com.ua](https://www.telefonnyjdovidnyk.com.ua) and shows a card over the call screen: how
dangerous the caller is, who owns the number and what other people wrote about it.

**[Download the latest APK](https://github.com/eclectique/whoscalling-releases/releases/latest)** · [Changelog](CHANGELOG.md) · [Українською](#українською)

- Android 10 or newer, about 400 KB, interface in Ukrainian and English
- No ads, no accounts, no analytics, no third-party libraries in the app
- This repository holds the source code and the signed releases; the app checks its own updates here

| Dangerous caller | Home screen | Automatic blocking | Call history |
| --- | --- | --- | --- |
| ![Card over a call](docs/screenshots/call_dangerous.png) | ![Home screen](docs/screenshots/home.png) | ![Automatic blocking](docs/screenshots/auto_block.png) | ![Call history](docs/screenshots/history.png) |

*Screenshots are rendered from the app's own screens with made-up numbers and comments.*

## Features

**Caller ID**
- A card over the incoming call: danger level and percentage, owner, number of ratings, latest comments, type of number and region or operator.
- The card can be dragged, folded to one line, made translucent and scaled; it disappears when the phone stops ringing.
- A missed-call notification says who it was, with "Block" and "Add to exceptions" buttons.
- Calls to an extra line that arrive with the service prefix `818` are looked up under the real number.

**Blocking**
- Your own blocklist, with CSV import and export.
- Optional automatic rules: only contacts and exceptions (always or on a schedule), hidden numbers, country and area codes, and numbers whose rating reaches a threshold you choose.
- Each automatic rule can reject the call or only silence it.
- Contacts, exceptions and (optionally) numbers you called in the last 14 days are never touched by the automatic rules.
- Pause for one hour from the app, a quick-settings tile, a home-screen widget or a launcher shortcut.

**Everything else**
- Call history (last 100 calls), statistics of rejected and silenced calls, and an optional weekly summary.
- Manual number check, and a careful scan of the call log for numbers that were never checked.
- Settings backup to a JSON file, light and dark themes, a diagnostics screen, optional HTTP proxies.
- In-app updates: an update is installed only if its version, package, SHA-256 and signing certificate match, and Android asks you to confirm.

## Installation

1. Download `AntiSpam-Android-vX.Y.Z.apk` from [Releases](https://github.com/eclectique/whoscalling-releases/releases/latest) and open it. Android asks you to allow installs from the browser or file manager. On Samsung phones, *Auto Blocker* may have to be off during the installation.
2. Open the app and follow the setup list:

| Access | Needed for |
| --- | --- |
| Display over other apps | The card over the call screen |
| Caller ID & spam app (system role) | Blocking and silencing calls, and the most reliable source of the number |
| Phone and call log | Knowing when a call is answered or missed; the call-log scan |
| Contacts | Leaving saved contacts alone and never looking them up |
| Notifications | Missed and blocked call notifications |
| Unrestricted battery use | Reliable work in the background |

If a switch is greyed out as a "restricted setting", open the app's system page, tap *⋮* and choose *Allow restricted settings*.

Each release page lists the SHA-256 of its APK. The signing certificate's SHA-256 is in [`tools/release-cert.sha256`](tools/release-cert.sha256).

## Privacy

- The only thing about a call that leaves the phone is the number itself, in the request to the directory site. With optional proxies switched on, that request goes through your proxy.
- Saved contacts (with the Contacts permission and "Ignore phone book" on) and numbers on the exceptions list are not sent at all.
- History, scan results, statistics and settings stay in the app's private storage and are excluded from Android's cloud backup and device transfer. Comment texts are never stored.
- The other connections are to GitHub: the update check and, if you set one up, your proxy list.

## About the data source

This project is not affiliated with telefonnyjdovidnyk.com.ua. The ratings and comments are written by that site's visitors and may be wrong.

The site's terms do not allow automated bulk collection of its data, so the app is built to stay light: about one request per incoming call,
a short in-memory cache, an honest `User-Agent`, and scans that run only on your tap, with pauses and a limit of 50 numbers. It never solves
or bypasses the site's CAPTCHA and stops when the site refuses requests. The site can limit or block access at any time.

## How it works

| Part | Source |
| --- | --- |
| Call screening (caller-ID role): number, rejecting, silencing | [`WhoCallsScreeningService.kt`](app/src/main/kotlin/ua/antispam/whocalls/WhoCallsScreeningService.kt) |
| Blocking rules and their order | [`CallPolicy.kt`](app/src/main/kotlin/ua/antispam/whocalls/CallPolicy.kt) |
| Ringing, answered and ended events | [`PhoneStateReceiver.kt`](app/src/main/kotlin/ua/antispam/whocalls/PhoneStateReceiver.kt) |
| One call from first ring to hang-up | [`CallMonitor.kt`](app/src/main/kotlin/ua/antispam/whocalls/CallMonitor.kt) |
| Lookup and page parsing | [`LookupClient.kt`](app/src/main/kotlin/ua/antispam/whocalls/LookupClient.kt), [`PageParser.kt`](app/src/main/kotlin/ua/antispam/whocalls/PageParser.kt) |
| The card and its window | [`ResultCardView.kt`](app/src/main/kotlin/ua/antispam/whocalls/ResultCardView.kt), [`CallOverlay.kt`](app/src/main/kotlin/ua/antispam/whocalls/CallOverlay.kt) |
| Call history | [`History.kt`](app/src/main/kotlin/ua/antispam/whocalls/History.kt) |
| Updates | [`UpdateChecker.kt`](app/src/main/kotlin/ua/antispam/whocalls/UpdateChecker.kt), [`UpdateInstaller.kt`](app/src/main/kotlin/ua/antispam/whocalls/UpdateInstaller.kt) |

The app is written in Kotlin with plain Android views. The automatic rules fail open: if a permission is missing or the site does not answer in time, the call rings.

## Building

You need JDK 17 or newer and the Android SDK (platform 37). The Gradle wrapper downloads Gradle and checks its SHA-256;
the first test run also downloads the Android images that Robolectric simulates.

```
gradlew assembleDebug        debug APK, signed with your own debug key
gradlew testDebugUnitTest    unit tests on the JVM, no phone needed
gradlew lint                 Android lint
```

### Signing

Signing keys are not part of the repository, and a release build stops with an error without them. To build your own release, create a
folder outside the project (`.antispam-signing` in your home directory, or the folder named by `ANTISPAM_SIGNING_DIR`), put your keystore
there and add a `keystore.properties`:

```
active=true
storeFile=my-release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Then run `gradlew assembleRelease`. An APK signed with your key cannot be installed over an official one: Android requires the same certificate.

On Windows, `BUILD_APK.bat` runs the full release check (tests, lint, build, certificate, version, alignment). It compares the certificate
with `tools/release-cert.sha256`, so put the SHA-256 of your own certificate there first.

## Limitations

- Tested mainly with unit tests on simulated Android 10 and 15; behaviour can differ between phone makers.
- On some phones the card may not appear over the lock screen.
- Blocking works only while the app holds the caller-ID role. Android does not let other apps write to the system blocklist.
- Short service numbers such as 112 are neither looked up nor blocked. Hidden numbers cannot be looked up.
- The app is distributed here, not on Google Play.

## Українською

**«Хто дзвонить»** — Android-додаток, який ще до того, як ви візьмете слухавку, перевіряє номер у публічному довіднику
[telefonnyjdovidnyk.com.ua](https://www.telefonnyjdovidnyk.com.ua) і показує картку поверх дзвінка: ступінь небезпеки, власника номера й
останні коментарі.

- Власний чорний список та автоматичні правила: лише контакти й винятки, приховані номери, коди країн і міст, небезпечний рейтинг. Дзвінок можна відхиляти або лише заглушати.
- Пауза захисту на годину з додатка, плитки, віджета чи ярлика.
- Історія дзвінків, статистика, сканування журналу, резервна копія налаштувань, оновлення з цього репозиторію.
- Без реклами, облікових записів і аналітики. Телефон залишає лише сам номер у запиті до довідника; контакти й винятки не надсилаються.

**Встановлення:** завантажте APK з [останнього релізу](https://github.com/eclectique/whoscalling-releases/releases/latest), відкрийте його й
пройдіть список кроків у додатку. Потрібен Android 10 або новіший. На Samsung на час встановлення може знадобитися вимкнути *Auto Blocker*.

Проєкт не пов'язаний із сайтом-довідником; оцінки й коментарі пишуть його відвідувачі, тож вони можуть бути хибними.
