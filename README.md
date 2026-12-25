# Wi-Flyly for Android

Local file and clipboard transfer over Wi-Fi or hotspot (protocol v1).

## Build with GitHub only

1. Create an empty repository.
2. Unzip the project. On the repository page choose **Add file > Upload files**, drag in everything *inside*
   `Wi-Flyly-Android` (the `app` and `gradle` folders and the loose files), then commit.
3. Folders that start with a dot are skipped or hidden, so add the workflow by hand: **Add file > Create new file**,
   type `.github/workflows/build.yml` as the name (each `/` makes a folder), paste the contents of that file, commit.
4. Open the **Actions** tab, pick the latest run, and download **Wi-Flyly-apk**. It arrives as a zip; the APK is inside.

## Keeping one signing key (needed to update without uninstalling)

On any computer with a JDK:

    keytool -genkeypair -keystore wiflyly.jks -alias wiflyly -keyalg RSA -keysize 2048 -validity 10000 -dname CN=Wi-Flyly
    base64 -w0 wiflyly.jks

Under **Settings > Secrets and variables > Actions**, add `KEYSTORE_BASE64` (the output) and `KEYSTORE_PASSWORD`.
Keep the `.jks` file private and never commit it.

## Interoperability notes for the Windows app

- `fpA` and `fpB` in the pairing hashes are the raw 32-byte SHA-256 digests, not their base64 text.
- `nA`, `nB`, `commit` and device IDs are base64url without padding. `sha256` for files is lowercase hex.
- Every request uses `Content-Length`; chunked encoding is rejected. One request per connection.
- Test vectors are in `app/src/test/java/com/wiflyly/ProtocolTest.kt`.

## Behavior to know about

- A device you pair without **Trust** must have each incoming batch accepted.
- Outgoing transfers can be resumed after a network drop, but not after Android ends the app's process.
- The browser page is plain HTTP. Uploads are verified with SHA-256; browser downloads are not.
