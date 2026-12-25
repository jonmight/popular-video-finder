# Popular Video Finder

Native **Android app** and a separate local Streamlit prototype. Both collect public video metadata from listing pages you supply; filter by title/tag and export CSV. No video downloads or playback. Results cover only your supplied pages, not the whole internet; view counts may be absent and aren't necessarily comparable between sites.

## Android APK

Open the [Actions tab](https://github.com/jonmight/popular-video-finder/actions), select **Build Android APK**, and download the `popular-video-finder-debug-apk` artifact from a successful run. Unzip it to get `app-debug.apk`, then install it on an Android device (you may need to allow installs from your browser/files app). This is a **debug build**, not a Play Store release. The workflow needs to complete successfully before an APK is available; it has not been verified on a device.

To build locally, install Android SDK platform 35, JDK 17, and Gradle 8.7, then run `cd android && gradle assembleDebug`.

## Desktop prototype

Run `python -m pip install -r requirements.txt` followed by `streamlit run app.py`.

Use only sites that permit automated retrieval. The Android app attempts a robots.txt check and does not bypass authentication or anti-bot protections. The app is intended for **local use**; do not deploy the prototype as a public URL-fetching service without SSRF defenses and access controls.
