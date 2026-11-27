# MuChi Admin

Android administration app for the MuChi service. Uses Supabase Auth and a privileged Supabase Edge Function; no service-role key is included in the APK.

## Build
Open with Android Studio or run `gradle assembleDebug` with Gradle 8.9 and JDK 17.

## Admin access
Sign in using a Supabase Auth account whose `app_metadata.role` is set to `admin`. Never grant admin privileges through user-editable metadata.
