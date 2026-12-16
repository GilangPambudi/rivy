# Rivy

Rivy ("re-ivy") is the owner's personal rebrand of Ivy Wallet. This repository
is a fork of `andhikadk/ivy-wallet`, which is itself a fork of
`Ivy-Apps/ivy-wallet`.

## Current focus

Small, incremental changes the owner asks for one at a time. Every UI change
starts with a mockup the owner approves before any code. A full UI redesign
is off the table.

## Branches

| Branch | State |
| --- | --- |
| `main` | Same as upstream. Never commit here directly. |
| `develop` | Integration branch. All work lands here. |
| `rivy/branding` | Branding work, fully contained in `develop`. |

The sync server, Gmail forwarder and the rejected navbar redesign branches
(`rivy/dev`, `rivy/sync-server`, `rivy/navbar-nama-warna`, `rivy/icon`) were
deleted from GitHub on 2026-11-26 at the owner's request.

## Decisions already made

- App name: `Rivy`. Debug build: `Rivy Debug`.
- Application ID: `dev.pambudi.ivy.wallet`, so it installs next to Ivy Wallet.
- The code package stays `com.ivy`. Do not rename it; small diffs keep
  upstream mergeable.
- Icon: the "orbit" mark. Ring `#9C86FF`, dot `#F1EEFA`, background `#15111F`.
  On a 108 x 108 grid the ring is
  `M80.888 46.19 A28 28 0 1 1 61.81 27.112 A13.5 13.5 0 0 0 57.762 34.356 A20 20 0 1 0 73.644 50.238 A13.5 13.5 0 0 0 80.888 46.19 Z`
  and the dot is a circle at (71, 37) with radius 7.5.
- Colors: keep purple, no green. Preferred font: Figtree, not applied yet.
- Firebase is removed, because its config file belonged to the old
  application ID. Crash reporting calls are no-ops and polls are switched off.
- Ivy's Play Store, Telegram and review buttons are removed; the
  open-source card credits Ivy Wallet. The Home more-menu has "Share Rivy",
  which shares this repository's GitHub link.
- Settings has navbar styles (classic and pill variants, tab order by
  long-press drag, auto-hide), a color palette option, and a version label
  linking to this repository. Settings "Product" is removed.
- In pill styles the active indicator slides with the swipe between tabs. The
  + button stays on Reports and Settings but is grayed out and disabled.
- "Perfect navbar actived" (Sheesh reference, 2026-12-12): every pill style
  (Pill, Pill + label, Pill center) gives each tab an equal slot
  (`weight(1f)`), and the indicator (primary at 18%) fills the whole slot,
  bar height minus 6 dp, keeping its size while it slides. The bar has a
  1 dp `UI.colors.medium` border at 65% plus the shadow. Active icon and
  label share `UI.colors.primary`, label medium weight (not bold); inactive
  is gray. Ripple is clipped to the slot capsule. Pill and Pill + label now
  look the same; Classic is unchanged.
- Amount keypad bottom row for IDR: `000`, `0`, backspace.

## Drive export

Settings has "Auto export to Drive". The owner picks two files once through
the system file picker: `rivy.csv` (all transactions) and `rivy-terbaru.csv`
(the last three periods). Rivy rewrites both about a minute after any change
to transactions or accounts, once a day, and when the owner taps the Home
strip or pulls the transaction list down. Files are UTF-8 with plain numbers
and start with one `BALANCE` row per account. The owner's Claude project reads
them through the Google Drive connector. Code:
`temp/legacy-code/.../driveexport/DriveExport.kt`, Home strip in
`feature/home/.../DriveStrip.kt`.

## Bank notifications

Settings has a "Bank notifications" section: a switch, a Home display
choice (Strip, the default, or Card) and the apps to read, each linked to one
Rivy account. Rivy reads notifications from those apps only, and only ones
that contain an amount (`Rp`/`IDR`). Each becomes a suggestion, never a
transaction on its own: Add opens the normal add-transaction screen already
filled in, and the owner saves it. It is separate from planned payments.
"Fill in from Gmail" reads Gmail notifications only to add a merchant name
to an existing suggestion with the same amount (within 30 minutes); it never
creates suggestions. Gmail notifications show only the start of an email, so
BCA's details may not reach it; reading full emails would need the Gmail API.
Turning the switch off or reading no apps hides everything.

Samsung and RAM cleaners stop the notification listener silently while access
still shows "allowed". Rivy asks Android to reconnect it whenever the app
starts or comes to the front and when the listener disconnects, and on
reconnect it reads the bank notifications still in the shade. Notifications
already turned into suggestions are remembered across restarts
(`bank_notif_seen`), so an added or skipped one does not come back.

When a new suggestion arrives Rivy posts one quiet notification (channel
"Detected transactions", no sound or vibration): title "N new transactions",
text "Detected from your bank notifications. Tap to review.", N being all
suggestions not reviewed yet, so the owner can review them
at night. It updates as suggestions are added or skipped, disappears at zero,
is never posted just because the app started, and opens Rivy. Rivy asks for
the Android 13+ notification permission once, when bank notifications are on.

Suggestions never copy the notification into the description; it stays
empty. The merchant comes from bank-specific places first (Jago "membayar
... ke X" and the email "Ke X <account>", BCA "Payment to", blu "bluAccount X
Order ID"), then a generic "ke/dari/at" search that skips boilerplate such as
Jago's footer "Dari nabung, ...". Title and category are guessed without AI
(`BankNotifGuess`): first what the owner saved before for the same merchant
and time of day, then past titles that name the merchant ("Makan Malam - Pak
Di" for "SOTO PAK DI SAWOJAJAR"), then a strong habit on the same account
around the same time of day, else the tidied merchant name with no category. Meal prefixes follow the time: Sarapan
before 10:30, Makan Siang before 16:00, Makan Malam after. The owner decided
on 2026-11-30 not to add AI for now; the guess is learned on device, never
from a file in this public repository. Code:
`temp/legacy-code/.../banknotif/` (parser, store, listener service), Home in
`feature/home/.../BankNotifUi.kt` and `BankNotifsScreen.kt`.

Transfers (2026-12-16, from the listener log): a suggestion can be a
Transfer. Rivy makes one in three cases, never guessing a title or category
for it and never learning from it:

- a Jago pocket move ("menarik ... dari Kantong X", "ke Kantong Y"): the named
  pocket is matched to a Rivy account by name ("Belanja" -> "Jago
  Belanja"), the main pocket is the linked account, an unknown pocket stays
  empty for the owner to pick;
- a pair: money out of one linked account and the same amount into another
  within 10 minutes (Jago out, blu in) becomes one Transfer suggestion instead
  of two;
- a name that was on both ends of such a pair (the owner's own name, kept in
  `bank_notif_self`): seeing it again means a transfer, and anything learned
  for it is forgotten.

The card shows a transfer as "Jago Utama → Blu" with an unsigned amount, and
Add opens the transfer screen with both accounts filled. Learned titles keep
money in apart from money out (keys ending in `|in`), so a meal title never
lands on incoming money. Income and expense words match whole words only
("Termasuk" is not "masuk"), and "dana masuk" / "menerima" always mean
income. blu QRIS is read from the push ("Transaksi di X Rp") and from the
email ("bluAccount" then the merchant on the next line).

## Listener log

Settings, Import / Export, "Listener log backup" keeps a diary of the bank
notification listener so the owner can hand it to Claude when studying wrong
suggestions (started 2026-12-15, for one to two weeks of data). It lives only
in the app's private storage (`files/bank-notif-log.jsonl`), runs whenever
bank notifications are on and has no size limit or expiry. Settings,
"Listener log backup" connects a file the owner picks once
(`rivy-listener-log.jsonl` in the Drive "Rivy" folder); the whole log is
copied there about a minute after new lines arrive, and tapping the row backs
up at once. Gmail is logged only for emails with an amount. Raw text is kept
unmasked on purpose; the file must never be committed. One JSON object per line with `at` (UTC),
`local` and `event`:

- `listener_connected` / `listener_disconnected`
- `notification`: every field of a notification from a linked bank app or
  Gmail (title, text, big text, sub text, lines, ...), `from` posted or
  shade, and `skipped` when the listener ignored it
- `paired`, `transfer`, `self_names`: transfer detection (see Bank
  notifications)
- `dropped`: why a notification made no suggestion (`no_amount`,
  `duplicate_of`, `already_seen`, `disabled`, `gmail_off`)
- `suggestion`: the parse result plus `explain` (the expense and income words
  found, which name rule matched)
- `gmail`: the merchant search and whether it matched a suggestion
- `guess`: which `BankNotifGuess` step produced the title and category
- `opened`, `saved`, `skipped`, `skipped_all`: what was prefilled and what
  the owner finally saved (type, title, category, amount, accounts)

Code: `temp/legacy-code/.../banknotif/BankNotifLog.kt`.

## Update app

Settings, Other, "Update app" shows the current version and checks
`releases/latest` of this repository only when tapped (no check on app
start). If the release's version code (number after the last `-` in the tag)
is higher, a modal shows "Version X available", the trimmed notes and
Update / Later. Update asks once for "install unknown apps" permission,
downloads the APK with a percentage, checks it against the `Rivy.apk.sha256`
asset and hands it to `PackageInstaller`. Debug builds only report. Code:
`feature/settings/.../update/` (Updater, UpdateViewModel, UpdateReceiver),
receiver and `REQUEST_INSTALL_PACKAGES` in the app manifest.

## Building

CI (`.github/workflows/apk.yml`) builds on every push to `main`, `develop` or
`rivy/**`, about 10 minutes. Changes to Markdown files alone do not.

Builds happen only on GitHub: commit, push to `develop`, then download the
APK from the run. No local builds; on the owner's laptop they were slower than
CI. The owner installs APKs on the phone. Never run builds or `adb install`.

A push whose head commit message contains `[release]` also publishes the APK
as a GitHub Release (tag `v<date>-<count>`) with `Rivy.apk` and
`Rivy.apk.sha256`. Other pushes only build. A manual run with the `release`
input does the same; its optional `notes` input replaces the generated notes.

The version label is set from git: name = date of the last commit, code =
number of commits. CI checks out the full history (`fetch-depth: 0`) for
that.

```sh
gh run list --branch develop --limit 3
gh run watch <run id>
gh run download <run id>
```

The workflow produces one of two files:

- `Rivy.apk`: release build signed with the owner's key. Built when the
  repository secrets below exist (they do).
- `Rivy-test-key.apk`: the `demo` build type signed with `debug.jks`, only
  when the secrets are missing.

Secrets for the release build: `SIGNING_KEYSTORE` (keystore, base64 on one
line), `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` (`rivy`),
`SIGNING_KEY_PASSWORD`. The keystore is `~/rivy-release.jks` and its password
`~/rivy-release-password.txt` on the owner's Linux laptop. Never commit either
or a link to them; `sign.jks` is not gitignored. Android only installs an
update signed with the same key, so the owner must keep a backup of both.

## Open items

- The import screen lists "Ivy Wallet" with Ivy's logo on purpose, as another
  app to import from.
- `docs/` is still upstream's.
