# Avatar disk cache

This folder contains only the persistence layer for real profile photos. Row binding,
the RAM cache, and Telegram downloads remain in `com.mx.gingergram.AvatarLoader`.

## Current contract

- `AvatarDiskCache` uses the private `getCacheDir()/avatars` directory: it requires no permissions,
  and Android may delete it when storage is low.
- The key is `DialogSummary.avatarKey`, which is Telegram's `photo_id`. The file name is
  `<photo_id-in-hexadecimal>.jpg`.
- An unchanged `photo_id` reuses the file; a new `photo_id` causes a miss and a new download;
  `avatarKey == 0` continues to show the placeholder.
- Old files are not searched after a photo change. The cache retains at most 256 files and,
  after a write exceeds the limit, removes the least recently used one based on
  `lastModified`.
- The bytes already received from Telegram are saved to disk without recompressing the bitmap.
- Reads, decoding, writes, and cleanup are called only from dedicated `HandlerThread`s owned by
  `AvatarLoader` or `TelegramService`. No disk operation may be moved to the main thread.
- Writes use a `.tmp` file followed by `renameTo`. Cache errors are best-effort: they must not
  turn a successfully downloaded photo into a UI or MTProto error.

## Flow

1. `AvatarLoader.bind` checks the 20-bitmap RAM cache.
2. The worker checks `AvatarDiskCache`.
3. On a miss, it publishes the `stripped_thumb`, if present, and starts the existing download.
4. After a valid download, it saves the bytes to disk and publishes the bitmap to RAM/the UI.

Notifications read the same cached `photo_id` on the service's notification worker. A cache miss
shows the placeholder; notifications never use `stripped_thumb`.

Invalidation occurs when a fresh Telegram response updates `avatarKey`. Today this happens
for `messages.getDialogs` calls that actually run and are passed to `DialogsParser`; the service may
instead return its own RAM list without using the network. `updateUserPhoto` is not yet interpreted:
do not claim immediate live invalidation until that path exists in the code and has been verified.

## Why nothing else

We do not use SQLite BLOBs, external storage, Glide, the Support Library, or a copy of `DiskLruCache`:
for 36x36/48x48 thumbnails and a 256-file limit, they would add more code, dependencies, and failure modes.

Official references:

- https://developer.android.com/topic/performance/graphics/cache-bitmap
- https://developer.android.com/training/data-storage/app-specific
- https://core.telegram.org/constructor/userProfilePhoto
- https://core.telegram.org/constructor/updateUserPhoto

## Verification

```sh
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew :app:assembleDebug
adb logcat -s TGGB:*
```

On the first visit, `diskWrites` should increase; after returning to the list or reopening the process,
`diskHits` should increase without new downloads for the same `photo_id` values. After a fresh response
containing a new `photo_id`, only that photo should be downloaded again.

This README must remain synchronized with the actual behavior of `AvatarDiskCache`,
`AvatarLoader`, and `TelegramService`.
