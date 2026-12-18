# MediaLab

Android companion app for importing media that the user is allowed to share or access.

## Current features
- Appears in Android's Share menu for shared files (including media shared from Telegram).
- Select media using Android's document picker.
- Stream-copy files in 1 MB buffers to `Download/MediaLab`; it does not load entire files into memory.
- Handles multiple selections in the UI (current import action saves the first selected item; batch import is next).

## Important limitation
Telegram's server-side upload/download limits are controlled by Telegram and cannot be raised by a third-party app. This app does not bypass paid/protected media or access another app's private cache.

## Build
JDK 17, Android SDK 35, Gradle 8.9.
