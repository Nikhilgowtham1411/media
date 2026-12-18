# Media Lab (Android)

A test app for handling large, user-selected media files without imposing an arbitrary app-level size or duration cap.

## Current scope
- Pick a video or image using Android's system Photo Picker / document picker.
- Inspect MIME type, size, and video duration where available.
- Copy the selected file to the app's own MediaStore collection using a buffered stream.
- Report progress and errors instead of loading the entire file into memory.

## Important boundary
This app works with media the user selects or is otherwise authorized to access. It does not extract Telegram private-cache files or unlock paid/protected media.

## Build
Open this project in Android Studio (JDK 17, Android SDK 35) and sync Gradle.