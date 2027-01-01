# Google Play listing

Everything to copy into [Play Console](https://play.google.com/console) for Handily.

## Store listing

**App name** (30 characters at most)

> Handily: File Share & Transfer

**Short description** (80 characters at most)

> Send files over Wi-Fi to Android, iPhone and computers. No account or ads.

**Full description** (4,000 characters at most)

> Handily sends files over your Wi-Fi, from one Android phone to another and to or from an iPhone or computer. It doesn't use mobile data, and the files don't go through any website on the internet.
>
> How it works
> 1. On your phone, tap Send and pick your files. Handily shows a code.
> 2. On the other phone, tap Receive and scan the code. No camera? Type it instead.
> 3. Tap Save. The files are in the Handily folder in your Downloads.
>
> Good to know
> • Photos and videos keep their original quality.
> • If the connection drops, Handily reconnects by itself and carries on where it stopped.
> • Transfers that stopped can continue from History for up to a week.
> • Several phones can receive the same files at once.
> • It works on Android 7 and newer, also on small and older phones.
>
> Private
> • There is no account, there are no ads, and nothing is tracked.
> • Between two phones with Handily, the files go straight across and the connection is encrypted.
> • A code works for 10 minutes and stops after 5 wrong tries.
>
> iPhone, iPad, Mac or PC
> They don't need the app. Handily shows a QR code and a short address that open a page in their browser, to download your files or to send you some. This page is not encrypted, so use it at home or on your own hotspot, not on public Wi-Fi.
>
> Both devices have to be on the same Wi-Fi. No Wi-Fi around? Turn on the hotspot on one phone and connect the other one to it.

**Pictures**

- App icon: `icon.png`
- Feature graphic: `feature-graphic.png`
- Phone screenshots: `screenshot-1.png` to `screenshot-8.png`, in that order

**Category:** Tools

**Privacy policy:** https://github.com/bilalraza61/Handily/blob/master/PRIVACY.md

## App content

- **App access:** everything works without an account.
- **Ads:** no.
- **Data safety:** Handily doesn't collect or share data in the sense of the form. The files only go where the person sends them, which the form doesn't count. If it asks whether all data is encrypted in transit, the answer is no: the page for browsers uses plain HTTP. Read the questions before answering, because the developer is responsible for the answers.
- **Foreground service, connected device:** choose the use case "Continuous data transfer to an external device".
  - What it does: *The person picks files and shows a code, or scans a code and taps Save, or allows a browser on the same Wi-Fi to connect. The service then keeps the direct Wi-Fi connection to the other device open until the files have arrived. A notification shows while it runs, if the person allows notifications.*
  - If it is interrupted: *The transfer stops, and the person has to continue it from History with a new code.*
  - Video: Google asks for a link to one. It has to show someone sending a file: picking it, scanning the code on the other phone, and the progress.
