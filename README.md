# SpotDNS for Android

SpotDNS is an experimental, non-root companion for Spotify on Android. It combines best-effort DNS filtering with optional Accessibility-based ad muting and skip attempts. It is not a full BlockTheSpot port and cannot guarantee that Spotify ads are blocked or skipped.

## Download the APK

1. Open the [SpotDNS Releases page](https://github.com/Gray-cm/spotdns-android/releases).
2. Open the latest release and download `app-debug.apk`.
3. On the OnePlus 13, open the downloaded APK and follow Android's install prompt. If asked, allow the app you used to download the APK to **Install unknown apps**. OxygenOS menu names vary; search Settings for “Install unknown apps.”
4. Open SpotDNS after installation.

If there is no release on that page yet, a release build has not completed. A `v*` tag starts a GitHub Actions build and release. If GitHub holds the push-triggered run, open **Actions → Build Android APK → Run workflow** and select the version tag; the workflow will build and publish the APK.

## Install from a source checkout

To build it yourself instead of downloading a release:

1. On the GitHub project page, choose **Code → Download ZIP**, then extract the archive. Alternatively, clone it:

   ```sh
   git clone https://github.com/Gray-cm/spotdns-android.git
   cd spotdns-android
   ```

2. Install Android Studio and JDK 17. In Android Studio's SDK Manager, install **Android SDK Platform 35** and **Build-Tools 35.0.0**.
3. Open the extracted project folder in Android Studio and allow Gradle sync to finish. Gradle must be able to download dependencies from Google Maven and Maven Central.
4. Build using **Build → Build Bundle(s) / APK(s) → Build APK(s)**, or run:

   ```sh
   ./gradlew --no-daemon assembleDebug
   ```

   On Windows, run `gradlew.bat --no-daemon assembleDebug`.
5. Find the APK at `app/build/outputs/apk/debug/app-debug.apk`, transfer it to the phone, and install it. If you connect the phone with USB debugging enabled, you can install it with:

   ```sh
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## Use on the OnePlus 13

1. Make sure the official Spotify app is installed. SpotDNS currently expects its package name to be `com.spotify.music`.
2. Open SpotDNS and tap **Start DNS filter**. Approve Android's VPN connection prompt. Disconnect any other VPN first; Android only permits one active VPN at a time.
3. The starter blocked hostname is `ads-fa.spotify.com`. Use **Add domain** to add a hostname, **Remove** to delete one, or **Restore starter domain** to reset the list. Matching hostnames and their subdomains receive DNS `NXDOMAIN`; avoid broad Spotify/CDN hostnames because they can break playback or other features.
4. Optional ad muting and skip attempts require Accessibility access. Tap **Configure ad mute assist**, find SpotDNS in Android's Accessibility settings, and enable **Spotify ad mute helper**. Android will show an approval warning; confirm only if you want to enable it.
5. Keep Spotify visible for the best chance of detection. If the screen exposes an ad label, SpotDNS attempts to tap an explicitly labeled **Skip ad** or **Skip advertisement** control. If no such control is available, it mutes device media volume while an ad label remains visible, then attempts to restore the prior level. Other media audio is affected during the mute.
6. To stop DNS filtering, return to SpotDNS and tap **Stop DNS filter**. To turn off ad muting, disable **Spotify ad mute helper** in Android's Accessibility settings.

## Important limitations

- DNS blocking is hostname-based and does not inspect encrypted traffic. Cached answers, Android Private DNS, DNS-over-HTTPS, IP-literal connections, and changing or shared Spotify endpoints can bypass it or cause playback problems.
- The default hostname is only a starting point, not a confirmed or complete Spotify ad endpoint list.
- Accessibility detection depends on Spotify exposing labels such as “Advertisement,” “Sponsored,” or “Ad 1 of 2.” It may miss ads, especially when Spotify is in the background. Skip attempts only work when Spotify exposes an explicit skip control; they do not bypass non-skippable ads or Spotify's playback rules.
- Muting temporarily changes the device-wide media volume, not Spotify alone. The helper restores the previous volume when it sees the ad label disappear, when the service stops, or after a 90-second safety timeout. If the helper or phone stops unexpectedly while muted, reopen SpotDNS or toggle the Accessibility service to trigger recovery.
- Unblocked DNS requests are sent to Cloudflare DNS (`1.1.1.1`). SpotDNS does not store DNS-query logs.
- GitHub release APKs are debug-signed for sideloading, not Play Store distribution. Future APKs built on fresh GitHub runners may have a different signing key; Android may require uninstalling the old version before installing an updated release, which removes SpotDNS's local settings.

## Troubleshooting

- **VPN won't start:** disconnect another VPN and verify Spotify is installed.
- **No ad mute or skip action:** confirm the Accessibility service is enabled, bring Spotify to the foreground, and note that only exposed ad labels and skip controls are recognized.
- **Spotify loses connectivity:** stop SpotDNS and remove any recently added broad hostnames.
- **APK won't install over an older SpotDNS build:** uninstall the previous build, then install the new APK. Uninstalling clears saved domains.
- **Gradle sync/build fails:** verify JDK 17, SDK Platform 35, Build-Tools 35.0.0, and access to Google Maven/Maven Central.
