# Fityoub Scale

An independent Android and iPhone app for compatible IVCONN Bluetooth scales. Its main features are **Apple Health and Google Health integration** and a **Caucasian / Asian formula selector** for body composition. The selector uses a different calculation model so you can choose a better fit for your measurements. These are estimates, not clinical measurements.

[**Download the Android APK**](https://github.com/mad-gooze/fityoub-client/releases/latest/download/Fityoub-Scale.apk) · [Release notes and SHA-256](https://github.com/mad-gooze/fityoub-client/releases/latest) · [Privacy](PRIVACY.md)

## Compatibility

| Device | Requirements |
| --- | --- |
| Scale | An IVCONN-compatible Bluetooth LE scale that works with the original Fityoub app. The scale must expose service `FEE0` and characteristics `FEE2` and `FEE4`. If it advertises a Bluetooth name, it must start with `IVC`. The original app's name on the packaging alone does not guarantee compatibility. |
| Android | Android 8.0 or later, Bluetooth LE, ARM64 or ARMv7. |
| iPhone | iOS 16 or later. Build from source with Xcode; there is no prebuilt iPhone download. |

## Get started

### Android

1. Download and open the APK. If Android asks, allow installation from the app you used to open it.
2. Turn on Bluetooth, grant the requested permission, and step on the scale. **No Google account is needed to weigh.**
3. For body composition, open **Body composition profile** and set your sex and preferred formula. Age and height are prefilled from Google Health when available; you can enter or override them manually. The scale must also supply impedance data. Heart rate is displayed on models that report it.
4. To export weight and available body fat, grant access when prompted at launch and tap **Save to Google Health** after weighing. You can dismiss the prompt and connect later from the app. This uses Google Health directly, not Health Connect. It requires Google Play services and an eligible Google Health account. Google has not yet verified this integration; some accounts may be unable to connect. This does not affect local weighing.

If Android refuses to update an older sideloaded build signed with a different certificate, uninstall that build before installing this one. Uninstalling clears Fityoub Scale's local settings.

### iPhone

Open `ios/Fityoub.xcodeproj` in Xcode, select your team under **Signing & Capabilities**, and run on your iPhone. Choose a unique bundle identifier if Xcode cannot register the default one. Allow Bluetooth and Apple Health access, make sure the Health app has your sex set, then choose a formula and step on the scale. After weighing, use the in-app button to save supported measurements to Apple Health.

## Original Fityoub app

The original app is published by IVCONN (Dongguan Yiweikang): [Samsung Galaxy Store](https://galaxystore.samsung.com/detail/com.ivconn.Fityoub?cntyCd=RUS) · [Apple App Store](https://apps.apple.com/us/app/fityoub/id6733221719). This project is not affiliated with IVCONN.

## Build Android from source

Install JDK 17 or 21 and Android SDK 35. Point `ANDROID_HOME` at the SDK or set `sdk.dir` in `android/local.properties`.

```sh
cd android
./gradlew :app:testReleaseUnitTest :app:assembleRelease
```

The unsigned APK is at `app/build/outputs/apk/release/app-release-unsigned.apk` relative to `android/`. Sign it before installing. Keep your signing key and password outside Git. A self-signed build can weigh offline; Google Health recognizes only package and certificate pairs registered with its OAuth project.
