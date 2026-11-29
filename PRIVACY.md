# Privacy

Fityoub Scale connects directly to compatible scales over Bluetooth LE. It reads weight and, when the scale supplies the data, heart rate and impedance. The scale receives the profile fields required by its Bluetooth protocol. Body composition estimates are calculated on the device. The project does not operate a server that collects your measurements or Google credentials.

## Android

- Bluetooth access is required to find the scale. Android 8–11 uses the location permission for Bluetooth scanning; Fityoub Scale does not request your location coordinates.
- Body composition profile fields you save are stored in the app's local settings. Android backup is disabled for this app. You can remove the settings by clearing the app's data or uninstalling it.
- The app offers to connect Google Health at launch. You can decline and still weigh. After you authorize access, the app reads your Google Health age, height and latest weight. It uses supported age and height values to fill in profile fields that do not have a local override. The app keeps the access token in memory while running.
- When you tap **Save to Google Health**, the app sends the measurement time, weight and, when available, body fat to Google. Available lean mass, muscle and water estimates are included as notes on the weight record. Heart rate is not sent to Google Health. You can revoke access in your Google Account and manage uploaded records in Google Health. Uninstalling Fityoub Scale does not remove those records.

## iPhone

The app requests access to Apple Health to read profile and weight information and, when you choose to save, to write weight, heart rate, body fat, lean body mass and BMI as available. The selected formula is stored in local app settings. You can manage permissions and delete records in the Health app.

For privacy questions, contact the maintainer through the [GitHub repository](https://github.com/mad-gooze/fityoub-client). Do not post personal health information in public issues.
