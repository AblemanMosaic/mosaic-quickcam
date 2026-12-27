# Publishing an Android release

After the first signed release is published, replace the README's APK status with a download button linking to `https://github.com/AblemanMosaic/mosaic-quickcam/releases/latest/download/MosaicQuickCam.apk`. Keep that exact repository name and asset name on each published stable release. The release workflow creates a **draft** release; publishing the draft is a separate human review step.

## One-time setup

1. Create a public GitHub repository from this exported source tree. Do not push the MosaiCOS development repository or its history; that repository contains internal notes and earlier debug APKs.
2. Generate and securely back up a dedicated Android release keystore. Keep the same key for every future release. For example, with JDK 17:

   ```sh
   keytool -genkeypair -v -keystore quickcam-release.jks -alias quickcam -keyalg RSA -keysize 4096 -validity 10000
   ```

3. Add four GitHub Actions repository secrets: `QUICKCAM_KEYSTORE_BASE64` (base64 encoding of the keystore file), `QUICKCAM_STORE_PASSWORD`, `QUICKCAM_KEY_ALIAS`, and `QUICKCAM_KEY_PASSWORD`. Do not commit the keystore or passwords. The public `.gitignore` excludes common keystore extensions.
4. Run the `Android checks` workflow on the public repository's `main` branch. It builds a debug APK and runs core checks and lint without signing secrets.

## Each release

1. Increase `versionCode` and set `versionName` in `app/build.gradle`.
2. Push a tag matching the version name, for example `v0.12.2`. The `Android release draft` workflow builds and verifies a signed release APK, attaches `MosaicQuickCam.apk` and `SHA256SUMS.txt`, and creates a draft GitHub Release.
3. Review the draft assets, install the APK on a test phone, confirm capture and review, then publish the draft. The README download link then points to that latest stable release.

A release-signed APK cannot update an installation signed with QuickCam's earlier debug key. Existing debug testers should export any media or project backup they need before replacing the debug installation. Future public updates must retain the same release key, application ID, and increasing `versionCode`.
