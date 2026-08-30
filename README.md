# Telegram for Gingerbread

Java core for Android API 10, without TDLib or runtime dependencies.

## MTProto

See the [MTProto implementation README](app/src/main/java/com/mx/gingergram/mtproto/README.md) for the protocol flow, package responsibilities, boundaries, and minimal API.

The minimum build command is:

```sh
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew :app:assembleDebug
```

## Tools

See [tools/README.md](tools/README.md) for the Gingerbread VM setup and usage.

## Attribution

`ic_contact_picture.png` comes from the AOSP Android 2.3.7 Mms app and is distributed under the Apache 2.0 license.
