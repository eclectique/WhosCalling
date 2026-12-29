# Changelog

Release notes per version.

## v0.12.8

- In-app updates work again: the releases repository was renamed, and earlier versions could no longer read it. Versions up to 0.12.7 cannot see this update, so install it by hand once.
- A second call that rings during a conversation and is missed or declined is now reported as missed instead of being recorded as answered (needs call-log access).
- Tapping a widget or a "Resume" button that still showed an expired pause no longer switches protection off for another hour. The widget now redraws when the pause ends.
- A blocklisted number that still rings because the caller-ID role is missing gets its warning card and history entry again.
- CSV import skips numbers that a spreadsheet turned into scientific notation ("3.80956E+11") instead of blocking a wrong number. Digits in the host part of internet-call addresses are no longer added to the number.
- Importing a settings backup starts or stops the daily update check and the weekly summary at once, without reopening the app.
- Call-log scan ratings keep the date they were checked, so automatic blocking treats old and new ratings correctly. Reopening one result no longer makes a whole saved scan look new.
- The "Block" button stays "Blocked" when the on-call card is folded and unfolded. A number search no longer waits for an update download.
- Phones without one of the system settings screens no longer crash when that screen is opened.

## v0.12.7

- On Android 13 and later, the in-app language picker follows the Android app-language setting. Existing choices migrate on upgrade, and the protection widget and tile refresh their text.
- Added a themed launcher icon with the same shield and handset for standard and round launchers.
- Scan summaries now use the correct English and Ukrainian number forms. Truncated comments preserve emoji and accented characters. Proxy refresh dates follow the app language.
- Updated the Gradle build tool to 9.9.3 with its published checksums and security fixes. Live caller-ID tests can run alongside offline tests without sending the offline tests' numbers to the directory.

## v0.12.6

- Repeated calls no longer extend the lifetime of an old spam rating. A failed lookup in history keeps the saved rating.
- Repeat callers are recognized even when Android reports a new call without reporting the end of the previous one.
- Settings backups restore number lists over 2,000 entries within the 512 KiB file limit. CSV and call-history imports report how many entries were added or skipped.
- Language, theme, pause status and block suggestions refresh when returning to their screens.
- Call-log scans now honor rate limits even when the service responds with a CAPTCHA page.
- Concurrent update downloads keep separate APKs. Failed installs release their staging session. Blocked notification channels no longer consume update notices or weekly summaries.

## v0.12.5

- Block or remove a number from the blocklist directly in call-history details and manual caller-ID results.
- The shared Block/Unblock action also works in scan details, repeat-caller suggestions and statistics. Details stay open so an accidental block can be undone immediately.
- Blocking stays available while loading, offline or after a failed lookup, and always targets the displayed number rather than an edited search field. Hidden callers and service codes have no number-blocking action.
- Missing Caller ID role access is explained and offered when available; saving a number does not depend on accepting the role prompt.
- Same signing key, existing data, exceptions and automatic blocking settings are preserved.

## v0.12.4

- Phone-book failures no longer trigger automatic blocking or send possible contacts to caller-ID lookups when contact ignoring is enabled.
- Caller-ID and APK downloads validate every HTTPS redirect; oversized, stalled or cancelled responses fail safely.
- Update metadata must match the exact version, filename and repository URL. Deeply nested backup/update JSON is rejected safely.
- Call-log scans filter incoming calls before applying the row limit and handle provider failures without crashing.
- Updated Gradle to 9.8.2 to address published security advisories; signing files are stored outside the project with private Windows permissions.
- Same signing key and update compatibility. Added security regressions and release-variant lint checks.

## v0.12.3

- Fixed unwanted incoming-call popups for saved contacts: redacted duplicate phone-state events are no longer mistaken for hidden callers.
- A late contact number clears the provisional hidden-number card and history entry; answering also cancels a pending hidden-number popup.
- Saved numbers without a display name are now recognized as contacts for ignoring, automatic blocking and call-log scanning.
- "Ignore phone book" now requests Contacts access when enabled and shows a warning with an Allow button if access is missing. Same signing key; existing data and settings are preserved.

## v0.12.2

- Proxy settings moved from a separate screen into Settings → App, as their own card between Updates and Backup.
- The proxy card now uses the app's design: switch rows with descriptions, the standard input fields, and the same pill buttons as the rest of the settings ("Refresh now" saves first, then refreshes the list).
- The status line turns amber when the list could not be refreshed or no proxy address is available.
- Same signing key; installs over v0.12.x and keeps existing data and proxy settings.

## v0.12.1

- Long-press a number or comment to copy it, including the full text of shortened comments. In-app cards also have a Copy link action.
- Updated Ukrainian interface wording and localized danger labels in comments.
- Removed the separate city-number blocking switch: enabled legacy settings and older backups migrate to area codes in the blocked-code list.
- Same signing key; installs over v0.12.0 and keeps existing data.

## v0.12.0

- Optional HTTP CONNECT proxies for number and comment lookups: your own IPv4/IPv6 addresses, with optional alternation between lookups.
- Optional public GitHub proxy-list refresh every hour in the background, plus manual refresh; validated downloads keep the previous list on failure.
- Proxy settings are included in the settings backup. Direct fallback is disabled while proxy mode is enabled; scan pacing and rate-limit cooldowns still apply.

## v0.11.2

- The call-log scan is much gentler on the site: a random pause before each number, 5–10 s by default, with longer ranges to choose from (10–20, 20–40, 30–60 s); it can never be shorter than 5 s.
- The pause applies only to the call-log scan; a number that is calling is still looked up at once.
- After a rate limit the scan switches itself off for an hour, so it stops sending requests to a site that turned it away.
- Same signing key; installs over v0.10.x and v0.11.x and keeps all data.

## v0.11.1

- Compact manual check: a smaller search field with a round search button instead of the wide "Check" button.
- The result card is smaller (finer type, shorter comment list) and sits under the search field, without the double frame and the dark band at its bottom.
- Comments now scroll inside the card on the home screen; a faded edge shows there are more, and once the list ends the page scrolls on.
- No change to blocking or lookups; same signing key, installs over v0.10.x and v0.11.0 and keeps all data.

## v0.11.0

- New, much shorter home screen: status, a number search at the top, tiles for history, statistics, call-log scan and diagnostics, and the demo.
- Settings are grouped into five categories, each on its own page: Blocking (blocklist, automatic rules, exceptions), Call card, Notifications, Access and permissions, App (language, theme, updates, backup).
- Each category row shows a short summary, such as how many numbers and rules are active or which permissions are still missing.
- The setup checklist stays on the home screen only while something essential is missing.
- No change to blocking or lookups; same signing key, installs over v0.10.x and keeps all data.

## v0.10.2

- Fixes in-app updates on Android 9 and 10: the updater could not read the downloaded file's signing certificate there and refused every update with "WRONG_SIGNER" (seen on a Galaxy S9).
- On Android 9/10, install this version by hand once (over the installed app, it keeps all data); the updater in v0.10.0/v0.10.1 cannot install it. Later versions then update from inside the app.
- Android 11 and newer were not affected by this bug.
- Same signing key as before; no other changes.

## v0.10.1

- Security and reliability fixes from an audit; no new features. Installs over v0.10.0 (same signing key) and keeps all data.
- Wildcard patterns in the code list are now matched in linear time: a hostile pattern (for example from an imported backup) can no longer stall an incoming call.
- The call decision always answers the system in time: one time budget covers contacts, call log and the site, and a watchdog lets the call ring if anything is still slow.
- One request per call again: when the screening check gives up waiting, the call card reuses that same request instead of sending a second one.
- Stopping a call-log scan or leaving the screen no longer saves a late answer; the home-screen widget is no longer callable by other apps.

## v0.10.0

- New "Silence" action: each automatic rule can silence a call instead of rejecting it; the call still shows and stays in the missed calls.
- Faster verdicts: a number already rated dangerous in your history is blocked without asking the site, and repeat callers are offered for the blocklist.
- Numbers show their type and region (Mobile · Kyivstar, City · Kyiv, Foreign · Poland); wildcard patterns such as 044*123 in the code list; blocklist import/export as CSV.
- New Statistics screen (what the rules did, most frequent numbers) with an optional weekly summary.
- A new version is announced once in the background, and a "What's new" dialog follows an update.
- Launcher shortcuts and a home-screen widget to pause protection; crash log in Diagnostics.

## v0.9.0

- In-app updates: the app checks GitHub Releases once a day (switch in the new Updates section, or "Check" on demand), shows what's new, and downloads the file after your tap.
- Before anything is installed the file is verified: SHA-256, exact size, package name, newer version and the same signing certificate as the installed app. Android then asks you to confirm; nothing is installed silently.
- Releases are now also published to a public GitHub releases repository, where the app looks for them.
- Install this version by hand once; later versions can update from inside the app (allow "Install unknown apps" for it when asked).

## v0.8.2

- New filter: block Ukrainian city (landline) numbers - every regional code such as 044, 032, 056 - while mobile, toll-free and foreign numbers pass.
- Single regions or operators can be blocked too: type 044 (or +380 44) in the code list; the list now shows such codes as typed.
- Same exemptions as the other automatic rules: contacts, exceptions and numbers you called are never blocked, the rule can be paused, and it fails open without the Contacts permission.
- Blocked calls name the reason (notification, history, diagnostics); the setting is included in the settings backup.

## v0.8.1

- Signed with the original key again, so it installs over v0.7.x and keeps all data. Use this instead of v0.8.0, which was signed with a new key and cannot be installed over earlier versions.
- Same features as v0.8.0 (automatic blocking, notification buttons, diagnostics); no other changes.

## v0.8.0

- Automatic blocking: 1-hour pause (also a quick-settings tile), contacts-and-exceptions-only mode with night schedule, blocked country codes, and rejecting numbers the site rates dangerous.
- All automatic rules spare contacts and exceptions and fail open (no Contacts permission or a slow site: the call rings).
- Block/Allow/Unblock buttons on notifications; Block button on the call card.
- New Diagnostics screen: status, site health, last decisions.
- New release signing key: v0.8.0 cannot be installed over v0.7.x (export settings, uninstall, install, import).
- Cloud backup and device transfer explicitly disabled.

## v0.7.2

- Compact centered language/theme/period controls and Export/Import buttons with icons.
- Call-log scan results are kept until the next scan.
- New option: block calls not from contacts or exceptions (hidden numbers optional).

## v0.7.1

- Card dialogs show every comment in full, loading further site pages, with a centered Close button that always fits the screen.
- Notification when a blocked number is rejected (can be switched off).
- Blocklist and exceptions are shown 10 per page.
- Export/import of settings as a JSON file.
