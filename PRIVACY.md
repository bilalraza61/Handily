# Handily: File Share & Transfer privacy policy

In effect since 2 January 2027.

This policy is about the Android app Handily: File Share & Transfer. Its developer is Apptech4d ([bilalraza61 on GitHub](https://github.com/bilalraza61)), who doesn't receive any information from the app. Handily has no accounts, no ads and no servers. Its QR code reader is made by Google and sends [technical reports to Google](#reports-to-google-from-the-qr-code-reader).

## What the app uses, and why

- **The files you choose to send.** They go straight from your phone to the phones that use your code, over your Wi-Fi or hotspot. The connection is encrypted. Before anything is sent, both phones prove that they know the code. If you use the page for an iPhone or computer instead (from version 1.3 on), the files go straight to that browser, and the connection is **not encrypted**. Someone who can listen in on the same network could read them, so use it at home or on your own hotspot and not on public Wi-Fi. Handily only reads files that you pick, or that you share to it from another app.
- **Your phone's name.** The other phone in a transfer sees it, so that people know who they are sending to or receiving from.
- **The camera.** It is only used to scan the code on the other phone. Handily doesn't save or send pictures from the camera. You can type the code instead.
- **What kind of device a browser is on**, such as iPhone. Handily shows it when that device asks to connect, and in the history.
- **Your phone's address on the local network.** It is part of the code, because the other phone needs it to connect.
- **Storage, on Android 9 and older.** Handily asks for it the first time you save files you received.
- **Notifications, on Android 13 and newer.** Handily asks for them before the first transfer. They only show that a transfer is running. Transfers work without them too.

## Reports to Google from the QR code reader

Handily reads QR codes with ML Kit, which is made by Google and built into the app. It does this on your phone. Pictures from the camera and the codes themselves don't go to Google.

But when someone uses the scanner, ML Kit also sends technical reports about its own work to Google. They contain:

- the maker and model of the phone, and its Android version
- its language, country, time zone and kind of network, including the mobile operator
- the name and version of this app, and a random number for this installation of it
- technical details about the reader, such as its speed, its settings and errors

Google [says](https://developers.google.com/ml-kit/android-data-disclosure) that it uses these reports for diagnostics and usage analytics, that they are encrypted on the way, and that the random number isn't meant to identify a person or a phone. [Google's privacy policy](https://policies.google.com/privacy) applies to them. The developer of Handily can't see them, and the app has no setting to turn them off.

## Who else gets this information

Only the phones that use the code you show them, and the browsers that you allow. Anyone who sees the code can receive your files while it works, so only show it to people who may have them. Handily gives nothing to the developer or to advertisers. The only thing that goes to another company is the reports to Google described above.

## What stays on your phone, and how to delete it

- **Files you received** are saved in the folder Download/Handily. They stay there until you delete them, even if you remove the app.
- **The history** lists the names of the files, the other phone and the time of each transfer. It is only stored on your phone and isn't part of Android's backups. If sending stopped, Handily also remembers which files it was sending, so that you can continue. To delete the history, open it and tap **Clear history**, or remove the app.
- **Unfinished files.** If receiving stopped, Handily keeps what has arrived for up to a week, so that you can continue. Other apps can't see it as a finished file. To delete it sooner, open History and tap **×** next to that transfer, or tap **Clear history**.

Files you sent are stored on the other phone. Only the person who has that phone can delete them there.

## Children

Handily is meant for people aged 13 and over. It doesn't ask anyone for their name, age or contact details.

## Changes and questions

If this policy changes, the new version appears on this page with a new date. Every earlier version stays visible in [its history](https://github.com/bilalraza61/Handily/commits/master/PRIVACY.md).

If you have a question about privacy, [open an issue](https://github.com/bilalraza61/Handily/issues). Issues are public, so please don't include private information.
