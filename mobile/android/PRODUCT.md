# Outward Android product context

## Platform

android

Kotlin/Jetpack Compose application, Android 10/API 29 and later. Networking runs in VpnService with the pinned sing-box/libbox, not in the Activity or widget. Windows remains a separate client in the same repository.

## Purpose and operating context

People import their own server profiles, choose one and connect their device. A home-screen power widget connects the selected profile or disconnects the active session. The app does not provide servers or require an account.

## Confirmed direction

Use the approved Graphite light/dark world and compact, iPhone-like grouped composition requested by the user. Main destinations are Connection, Profiles and Settings. No oversized app/page headings or status dots beside Connected. Android Back, system insets, permissions and accessibility stay native. At large font sizes, values move below row titles; bottom navigation keeps visible labels and full accessibility names, shortening Connection to VPN.

The widget occupies one launcher cell: icon only, gray when off and green when a connection is verified. It must not optimistically claim connected when a command has merely been submitted.

## Current implementation boundary

A1–A4 provide the VPN runtime, explicit profile contracts, an encrypted profile collection, a process-owned session coordinator and the three-tab UI. Profiles support search, selection, revision-safe editing, renaming, deletion, optional country labels and local import from text, camera QR, QR images and UTF-8 files. Import and save never connect automatically. Draft source stays in ViewModel memory, outside Activity saved state; camera results cross no Intent payload.

Settings include live Graphite/system theme, RU/EN, literal custom DNS, widget instructions and safe current-process diagnostics. Session duration, the last HTTPS check and monthly native traffic counters are measured; the monthly ledger persists locally. A5 adds actual Pixel Launcher acceptance, explicit immutable widget intentions, one-use cold-start tickets, synchronized copies and setup/error/cancel/reboot handling. A cached green frame after arbitrary process death reconciles on its next tap; Android Force Stop disables widgets until the app is explicitly opened. Network recovery, physical-camera and TalkBack acceptance, other OEM launchers, battery/network-device acceptance and public signing/licensing remain A6–A7 work. Connected screenshots bearing fixture in their filename contain synthetic demonstration data, never networking proof.

## Evidence

See ../../docs/plans/mobile-android.md, ../../docs/plans/mobile-ui-spec.md, ../../docs/plans/android-profile-contract.md and ../../docs/validation/android-a4.md. Concept images are design references, not native-render or networking evidence. Validation reports distinguish JVM checks, engine syntax checks, emulator networking and remaining physical-device checks.
