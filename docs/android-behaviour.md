# Slipstream Android behaviour checklist

Checked items link to automated coverage. Open items are hands-on checks. Use a parked
bike for switchgear and device checks. Record the phone, Android version, device
and result when checking a release. Change the expectation here when a decision changes.

Run `just slipstream-unit-test` for the JVM checks and `API=33 just slipstream-emulator-test`
for both emulator suites. Use 33, 34, 35, 36 or 37.2. GitHub runs the JVM suite once and
both emulator suites on Android 13–17 before building a release. The emulator tests use
a disposable Google APIs image and reinstall Slipstream.

## Setup and reconnect

- [x] A fresh install distinguishes Developer options off, wireless debugging off and a missing
  pairing. Android 17 hides the developer setting. Only the applicable server issue appears.
  [SetupTest]
- [x] Allow requests the required permissions. Android 14+ can grant limited photo access; the
  warning stays until photo access is usable. Without it, home falls back to the built-in wallpaper.
  A connected server grants permissions without a dialog. [SetupTest], [ServerTest]
- [x] Pair opens Developer options and the pairing dialog. Slipstream pairs with Android, starts
  the server and connects again after stopping both processes. [WirelessPairingTest]
- [x] A failed code allows another attempt. A second code during pairing is ignored. The manual
  path offers notification input. [PairingTest]
- [x] An update keeps the server. Clearing data or reinstalling refuses the previous server.
  [ServerTest]
- [x] Slipstream listens for devices with full or selected photo access, and again after an update
  without being opened. [ListeningServiceTest], [ListeningTest]
- [x] Home, the notification and the tile only say Ready to connect while both Bluetooth services
  are up. Until then they say it's starting, or list the setup issue in the way.
  [HomeStateTest], [NoticeTest]
- [x] Failing to start, stopping by itself or failing to register with Bluetooth for 10 s is an
  error, not a setup issue: a card on home with the reason, Retry and Report issue, an alerting
  notification, and Error on the tile. A failed connection uses the same card. [ListeningTest],
  [ErrorCardTest], [HomeStateTest]
- [x] Where Android denies Slipstream's service INJECT_EVENTS, or refuses a touch or key, home warns
  that touch and buttons are blocked and still says Ready to connect. [HomeStateTest]
- [ ] **HyperOS phone** The warning shows with USB debugging (Security settings) off, and goes once
  it's on.
- [ ] **Phone** On a fresh install check the accessibility consent flow and manual notification
  reply separately. Enter a wrong code, then a fresh valid one. Reboot, reconnect to Wi-Fi
  and verify the service comes back without another pairing.

The automatic pairing scenario grants notification and secure settings permissions so the app
can enable its reader. Android supplies the pairing dialog and performs the pairing. The runner
opens the classic ADB port before instrumentation because restarting adbd interrupts the test.
The process restart check does not exercise a phone reboot.

## D-pad and focus on home

- [x] Arrows move to the nearest target in the direction pressed, preferring targets in line.
  Next and Previous step through panes, then along the navbar. [HomeNavigationTest]
- [x] The first arrow highlights the first target. Moving from a pane to the navbar lands on
  the first taskbar entry, or Apps if empty. [HomeNavigationTest], [HomeKeysTest]
- [x] Select or a touch enters a pane. Touching the navbar or the gap leaves the entered
  pane unchanged. [HomeKeysTest]
- [x] An entered app receives keys. Other docked apps cannot take them. Entering a widget
  routes keys to home. [DockingTest], [HomeNavigationTest], [HomeKeysTest]
- [x] Home leaves an entered pane. Back leaves a widget, goes to an entered app, or clears
  the highlight when nothing is entered. [HomeKeysTest], [HomeNavigationTest]
- [x] A Back that reaches home leaves it open. [HomeKeysTest]
- [x] A fullscreen app or open drawer gets the d-pad and clears the highlight.
  [HomeNavigationTest]
- [x] Highlighting leaves the neighbour unchanged. Entering keeps focus and dims the other pane.
  Covering home suppresses both effects. [HomeLayoutTest]
- [ ] **Device** Enter a widget and move to each boundary. Focus must stay inside it.
  Check the highlighted outline and light wash, the outline without wash after entry, dimmed
  neighbours, faded navbar and circular taskbar focus rings.

## Long-press middle

- [x] Holding the middle for about 0.6 s focuses Home, or Apps when already home. A tap sends
  Select on release. Arrows pass through as held for repeat. [PressesTest], [HomeKeysTest]
- [x] Left goes to Back, right along the taskbar and up into the panes on home.
  [HomeNavigationTest], [HomeKeysTest]
- [x] Select acts on the focused button. Back, another hold or 8 s idle restore the prior
  focus, including an entered pane. [HomeNavigationTest], [HomeKeysTest]
- [x] Apps can close the open drawer. Releases follow the destination of their presses.
  [HomeNavigationTest], [HomeKeysTest]
- [x] Focusing the navbar holds it open over an immersive app. [NavbarLookTest]
- [ ] **Switchgear** Repeat the tap, hold, arrow repeat and release checks on the bike while
  switching between an app, a widget and the drawer. Check that no key stays down.

## Taskbar, navbar and status bar

- [x] Favourites come first in slot order. Open favourites appear once. New apps join the end,
  existing entries keep their places and the least recent drop off at capacity. [TaskbarTest]
- [x] An entry identifies the app to open. Selecting a docked app makes it fullscreen.
  An existing task is raised. A launch less than 5 s old is left to start. [TaskbarTest],
  [DockingTest], [DockTest]
- [x] The drawer opens and closes over the current app. The launcher stays out of the list of
  recent apps used by the taskbar. [DockTest]
- [x] Home becomes Apps on home. Apps again or Home closes the drawer. [HomeKeysTest]
- [x] Auto places the bar at the bottom in portrait and left in landscape. Bottom, Left,
  Right and Top stay fixed. Turning the bar off removes its strip. [HomeLayoutTest]
- [x] Home uses the dock appearance. A fullscreen app uses the flat bar. A vertical or
  immersive flat bar is solid. [NavbarLookTest]
- [x] The status bar spans the top, above the navbar on any edge and above apps. Each bar has
  its size. [HomeLayoutTest], [DockTest]
- [x] Only one bar shows a module, spacers aside. Turning a bar off frees its modules. Turning
  the status bar back on drops the ones the navbar has. [BarModulesTest]
- [ ] **Device** Check the status bar's black corners meet the screen's edges, and its text
  reads at a glance.
- [ ] **Device** Open a favourite by touch, switch tasks and check the blue ring follows the
  top app. Return home without restarting home. With the navbar off, verify the taskbar is absent.
- [ ] **Device** Check that a horizontal bar floats over a non-immersive app and a side bar
  sits beside it. Check solid bars span the full edge.

## Immersive

- [x] An immersive fullscreen app collapses the unfocused, unrevealed bar. [NavbarLookTest]
- [x] The status bar hides with the navbar and leaves no grip. A swipe from the navbar's grip or
  down from the top shows both. [NavbarTouchTest]
- [x] On each edge, a swipe may start up to 32 dp inward of the grip and must travel 40 dp
  inward. Short, outward and sideways motion fail. The reveal lasts 5 s from the last use.
  [HomeLayoutTest]
- [ ] **Device** Tap the centred grip and swipe from each edge. The bar must overlay the app
  without resizing it.

## Home layout and docks

- [x] The split steps through 0, ¼, ⅓, ½, ⅔, ¾ and 1. Auto follows the long axis.
  Horizontal and Vertical override it. A single app tile fills the display. [HomeLayoutTest]
- [x] A docked app opens in its pane and returns there after Back even if Android keeps
  its task hidden. [DockingTest], [DockTest]
- [x] A task the docked app opens fullscreen goes in its pane too. [DockTest]
- [x] The launcher is excluded from the phone's recents. [HomeLayoutTest]
- [ ] **Phone and device** Check Auto uses the last connected device's orientation. Start a
  session with an app in front on the phone. It must stay there. Check recents after disconnect.

## Phone remote

- [x] Rows hold at most two modules. Navigation and favourites each occupy a separate row.
  Spare height is shared around and between rows. [PhoneRemoteTest]
- [x] The grid rejects overlap. Switching from d-pad to controller buttons allocates distinct
  mappings or refuses the change when full. Text, icons and colours survive saving.
  [PhoneRemoteTest]
- [x] Apps opens the phone drawer. Favourites use only the rows needed and page when full.
  Disconnect in the app bar asks first and Cancel keeps the session. [RemoteScreenTest],
  [PhoneRemoteTest]
- [x] Dimming and automatic brightness default on. After 10 s untouched, the idle setting is
  33% of active brightness by default. Touch restores brightness and restarts the timer.
  [PhoneRemoteTest], [RemoteDimTest]
- [x] Unconnected home stays awake for 2 minutes after the last touch. A live session keeps
  it awake. [PhoneRemoteTest]
- [x] Loading, failure and a loaded value are distinct. A pending setup check shows as loading.
  Stale results cannot overwrite a newer request. [HomeStateTest], [LoadableTest], [RefreshedTest]
- [x] Updates report download progress, ignore duplicate requests and return to idle after
  failure or installation. [UpdatesInstallTest]
- [ ] **Phone and device** Check system navigation stops growing at its maximum size and
  Home becomes Apps when home is shown. Check a round d-pad and a cross in button mode.
  Verify each mapped key produces one down and up on the virtual keyboard, including cancellation.
  Check Apps is first with several favourites and confirm Disconnect ends the session.
- [ ] **Phone** Delay updates, weather and drawer loading. Each shows progress until the result
  arrives. Check automatic dimming and touch recovery under changing ambient light.

## Devices and streaming

- [x] The waiting card offers every nearby disabled or unpaired device. Disabled devices have
  distinct notification identities and connect actions. [NearbyDevicesTest], [DeviceNoticeTest]
- [x] Block wireless Android Auto is off by default. With it on, Android Auto can't use Bluetooth while
  Slipstream listens in Slipstream mode, linked or not, even after Android resets its permissions. It
  can again as soon as Slipstream is disabled, or a minute after it dies or is uninstalled.
  [BlockAndroidAutoTest]
- [x] Where Android denies the shell MANAGE_APP_OPS_MODES, Android Auto is disabled as an app instead,
  so it doesn't work over USB either until unblocked. The setting says so. Android Auto that someone
  else disabled stays disabled. [AndroidAutoBlockTest], [ShellBlockTest]
- [x] Where Android refuses both, home warns that wireless Android Auto can't be blocked and still
  says Ready to connect. Turning the setting off hides it. [AndroidAutoBlockTest], [HomeStateTest]
- [ ] **ColorOS phone** With permission monitoring on, Android Auto is disabled while Slipstream
  listens, or the warning shows. With Disable permission monitoring on, only its Bluetooth is blocked.
- [ ] **Android Auto unblocked** Android Auto can use Bluetooth again once the switch is off or the
  profile is in Android Auto mode.
- [ ] **Android Auto allowed** With the block off, or refused by the phone, a linked disabled device that takes Android Auto is
  left to it, and Slipstream pauses.
- [x] A paused device stays eligible until its hold expires. Projection renews the hold and
  the stored hold survives an app restart. [HoldTest], [HoldStoreTest]
- [x] Session notices offer Disconnect. Failures offer retry and stop. [NoticeTest]
- [ ] **Device that can't sign** A device that answers the authentication challenge with an empty
  signature still connects if it sends its Wi-Fi details. After 10 s without them, or if it drops
  the link, the failed authentication error shows and it isn't reconnected until Retry.
- [x] The device is told the phone's real Bluetooth address, from the Bluetooth service, the
  settings or the last one read, whichever has it. A placeholder counts as not having it.
  [PhoneAddressTest]
- [ ] Without a real address, a failed authentication says the address couldn't be read.
- [x] The device is told the phone's real Wi-Fi address on its network, from the first source that
  has it. A placeholder counts as not having it. [MacLookupTest]
- [x] The phone's Wi-Fi switches over to the device's. Where Android won't let the shell do that, as
  on 13 and 14, Slipstream joins alongside the phone's network and Android asks to approve it.
  [PrimaryJoinTest], [AccessoryWifiTest]
- [ ] **Android 13 or 14 phone and device** The approval shows on the first connection only, and
  video holds up with both networks connected.
- [x] Available emulator encoders produce frames and exercise format fallback. [EncoderTest]
- [x] From Android 14, apps on the device's display keep drawing with the phone asleep, its
  always-on display included. [FrameRateTest]
- [x] An app that won't take its bounds is asked 8 times in a row, then every 5 s. [AttemptsTest]
- [x] Every 5 s a session logs frame rates, touches lost or slow, task resizes, heat and free
  memory, to Sentry too where reports are on. [StreamStatsTest], [ServerStatsTest]
- [x] At scale 1 Android Auto has a keyboard on any device. [AaPictureTest]
- [ ] **Android Auto keyboard** Tap Search in Maps at scale 1. The keyboard opens on the device.
  Repeat in the preview, where touches land where they're drawn. Raise the scale until it's too
  large for the keyboard. The device's settings warn, in Android Auto mode only.
- [ ] **Preview after a mode change** Switch a profile to Android Auto as its settings open. Its
  preview doesn't show Slipstream's home.
- [ ] **Two devices** Check each nearby device has its own button and each disabled device
  has a separate notification. Act on one and check the other stays available.
- [ ] **Phone and device** Connect, verify live video and input, disconnect and reconnect.
  Check the session display turns off between connections. Repeat after a phone reboot.

[AndroidAutoBlockTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/AndroidAutoBlockTest.kt
[ShellBlockTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/ShellBlockTest.kt
[AttemptsTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/AttemptsTest.kt
[BlockAndroidAutoTest]: ../slipstream-android/app/scenarios/io/github/cfraz89/slipstream/scenarios/BlockAndroidAutoTest.kt
[BarModulesTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/BarModulesTest.kt
[FrameRateTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/FrameRateTest.kt
[NavbarTouchTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/NavbarTouchTest.kt
[ServerStatsTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/ServerStatsTest.kt
[StreamStatsTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/StreamStatsTest.kt
[DockTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/DockTest.kt
[DockingTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/DockingTest.kt
[EncoderTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/EncoderTest.kt
[ErrorCardTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/ErrorCardTest.kt
[ListeningServiceTest]: ../slipstream-android/app/scenarios/io/github/cfraz89/slipstream/scenarios/ListeningServiceTest.kt
[ListeningTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/ListeningTest.kt
[HoldStoreTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/HoldStoreTest.kt
[HoldTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/HoldTest.kt
[HomeKeysTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/HomeKeysTest.kt
[HomeLayoutTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/HomeLayoutTest.kt
[HomeNavigationTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/HomeNavigationTest.kt
[HomeStateTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/HomeStateTest.kt
[AaPictureTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/aa/AaPictureTest.kt
[LoadableTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/LoadableTest.kt
[MacLookupTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/MacLookupTest.kt
[NavbarLookTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/NavbarLookTest.kt
[NearbyDevicesTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/NearbyDevicesTest.kt
[NoticeTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/NoticeTest.kt
[PairingTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/PairingTest.kt
[PhoneRemoteTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/PhoneRemoteTest.kt
[AccessoryWifiTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/AccessoryWifiTest.kt
[PrimaryJoinTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/PrimaryJoinTest.kt
[PressesTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/PressesTest.kt
[RefreshedTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/RefreshedTest.kt
[RemoteDimTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/RemoteDimTest.kt
[PhoneAddressTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/PhoneAddressTest.kt
[RemoteScreenTest]: ../slipstream-android/app/android-test/io/github/cfraz89/slipstream/RemoteScreenTest.kt
[ServerTest]: ../slipstream-android/app/scenarios/io/github/cfraz89/slipstream/scenarios/ServerTest.kt
[SetupTest]: ../slipstream-android/app/scenarios/io/github/cfraz89/slipstream/scenarios/SetupTest.kt
[TaskbarTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/TaskbarTest.kt
[DeviceNoticeTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/DeviceNoticeTest.kt
[UpdatesInstallTest]: ../slipstream-android/app/unit-test/io/github/cfraz89/slipstream/UpdatesInstallTest.kt
[WirelessPairingTest]: ../slipstream-android/app/scenarios/io/github/cfraz89/slipstream/scenarios/WirelessPairingTest.kt
