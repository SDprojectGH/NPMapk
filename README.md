# React Dist Builder

Android app that builds a React / Node.js site from a ZIP, right on your phone.

1. Pick a ZIP of the project.
2. The app installs the prerequisites in [Termux](https://f-droid.org/packages/com.termux/) (nodejs, unzip) on the first run.
3. It runs `npm i` and `npm run build`.
4. It saves the resulting `dist` folder into the folder you choose (`<folder>/dist`).

## Install

Download the latest APK from the **Releases** page. Every push to `main` builds a new release through GitHub Actions.

## One-time setup

- Install **Termux from F-Droid or GitHub** (the Play Store version does not work).
- In the app: tap **Copy Termux setup command**, paste it in Termux and press Enter (it allows external apps and storage access).
- In the app: tap **Grant permissions** (all-files access and "run commands in Termux").

## How it works

The app copies the ZIP to `ReactDistBuilder/work` in shared storage, writes a build script there and asks Termux to run it through the `RUN_COMMAND` intent. The script writes `log.txt` and `status.txt` in the same folder, which the app shows live.

Termux must be allowed to run commands from other apps (`allow-external-apps=true`, set by the setup command above).

## Build locally

```
./gradlew assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`

## Signing

Releases are signed with `signing/release.jks` (password `distbuilder`) so each release installs as an update over the previous one. This key is public in the repository, so do not reuse it for anything important.

---

# سازنده dist ری‌اکت

اپ اندروید برای ساخت سایت React / Node.js از روی فایل ZIP، مستقیم روی گوشی.

1. فایل ZIP پروژه را انتخاب کنید.
2. در اجرای اول، پیش‌نیازها (nodejs و unzip) خودکار در Termux نصب می‌شوند.
3. دستورهای `npm i` و `npm run build` اجرا می‌شوند.
4. پوشه `dist` در مسیری که انتخاب کرده‌اید ذخیره می‌شود (`<پوشه>/dist`).

## نصب

آخرین APK را از صفحه **Releases** دانلود کنید. با هر push روی `main` یک ریلیز جدید توسط GitHub Actions ساخته می‌شود.

## راه‌اندازی (فقط یک بار)

- **Termux** را از F-Droid یا GitHub نصب کنید (نسخه Play Store کار نمی‌کند).
- در اپ، **کپی دستور آماده‌سازی Termux** را بزنید، در Termux Paste کنید و Enter بزنید.
- در اپ، **دادن مجوزها** را بزنید (دسترسی به همه فایل‌ها و مجوز اجرای دستور در Termux).
