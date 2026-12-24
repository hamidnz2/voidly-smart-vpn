# Voidly Smart VPN

[Download APKs](https://github.com/hamidnz2/voidly-smart-vpn/releases/latest) · [فارسی](#فارسی) · [Android CI](https://github.com/hamidnz2/voidly-smart-vpn/actions/workflows/android.yml) · [Release workflow](https://github.com/hamidnz2/voidly-smart-vpn/actions/workflows/release.yml)

An independent Android client by **hamidnz2** for WireGuard and AmneziaWG. Manage subscriptions, view server countries offline, choose which apps use the VPN and inspect handshake events in English or Persian. This project has no official affiliation with Voidly or Amnezia.

## Version 0.6.6

- Tap **Connect** with an empty library to request Voidly profiles. The first valid profile starts the Android permission flow while the remaining profiles download. Cancel the batch to stop fetching additional regions. **Servers** has manual downloads and search. New installations default to AmneziaWG. Existing engine preferences are preserved.
- Home displays the public exit IP when available, transfer totals, elapsed time and the last 30 speed samples. Tap the public address to copy it. Activity displays the tunnel address locally. Reports omit addresses, profile names, credentials and keys.
- **The Home map** estimates the origin while disconnected using Cloudflare and local GeoIP. The origin request is bound to the active non-VPN network. A sample can be reused on that network for five minutes. After a verified handshake, the app checks the VPN exit independently. Tap the reply count to inspect each hop. If a trace fails or has no mapped transit hops, the app can retry once. The orange ring represents the exit. Intermediate dots come from UDP probes to the actual peer IP over the pre-tunnel network, subject to Android VPN ownership and lockdown checks. Android 7–9 cannot verify lockdown and may show only locations. Routers can stay silent and paths can differ by protocol. The path within the provider between peer and exit is unknown. This automatic view does not submit public measurements.
- The map is drawn offline using public-domain Natural Earth country boundaries. The Home map draws an estimated path between mapped positions. Solid green sections cross land and dashed blue sections cross water on this map. White rings indicate approximate shore crossings. Fainter links bridge missing replies or connect to the independently measured exit. These lines cannot identify the physical fiber, cable landing stations or actual path inside the provider. Activity includes retry timing, network type, DNS server count, handshake timing and the number of trace responses.
- Hop mapping uses local country tables. In Settings you can import the December 2026 Windows GeoIPv4.bin index for approximate cities. [DB-IP City Lite](https://db-ip.com/db/download/ip-to-city-lite) data by DB-IP.com, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), adapted to an IPv4 binary index with rounded coordinates. The app checks its size and SHA-256 before use.
- **Settings → About** includes optional daily update checks and email feedback. The mail app opens a draft without profiles or logs. Downloads and installations are manual.

## [Version 0.6.5](https://github.com/hamidnz2/voidly-smart-vpn/releases/tag/v0.6.5)

- Returning from Settings keeps the last successful tunnel latency visible. **Last** identifies an older reading after a timeout. **No reply** means no probe has succeeded on this connection.
- Use the engine dropdown, tap the appearance button to cycle themes, or turn off connection details in notifications. Android retains its basic VPN service notice.
- If an update check fails over VPN, you can retry directly. This shares your network IP with GitHub for that check and download.

## Choose an installer for the published v0.6.5 release

[**Universal APK for Android 7.0 and newer**](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-universal-android7plus.apk) is the safest choice if you are unsure about your CPU. Install just one file. ARMv7 and ARMv8 refer to CPU architectures. Android 7 and 8 refer to the operating system.

| APK for v0.6.5 | Android | Intended use |
|---|---|---|
| [universal-android7plus](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-universal-android7plus.apk) | 7.0+ | All four supported ABIs |
| [universal-android8plus](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-universal-android8plus.apk) | 8.0+ | All four ABIs with minimum API 26 |
| [arm64-v8a](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-arm64-v8a.apk) | 7.0+ | 64-bit ARM, including Samsung Galaxy A55 |
| [armeabi-v7a](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-armeabi-v7a.apk) | 7.0+ | 32-bit ARM |
| [x86_64](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-x86_64.apk) | 7.0+ | 64-bit Intel devices and emulators |
| [x86](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-x86.apk) | 7.0+ | 32-bit Intel devices and emulators |

All packages have the same application ID, release certificate and features. Minimum SDK indicates install eligibility. Hardware, OS and network behavior still need testing on each device. Use `adb shell getprop ro.product.cpu.abilist` to check supported ABIs. Compare your download against [SHA256SUMS.txt](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/SHA256SUMS.txt) with `sha256sum` or PowerShell `Get-FileHash`.

**Release certificate SHA-256** `3324cd4ad7550aa3e4c3e7dbdf0c59a1f03d11064cb8ceca46fcbfc13d2230bf`

**Migrating from debug builds** Android rejects an in-place update signed by a different key. Export each required profile as an encrypted `.vsmart` file and save your subscription sources separately before uninstalling any debug build. Uninstalling deletes local data. Backups exclude settings and feed URLs. Keep the existing installation until you have a recoverable backup.

## In-app updates

Open **Settings → About → Check for updates**. The preview also checks GitHub when opened, once a day after a successful check, unless you turn this off. If the Releases API is unreachable or rate limited, the checker tries the public release page over the same route. After a VPN network error you can explicitly retry this check and download outside the tunnel. This exposes your network IP to GitHub. Android lockdown may block that retry. A newer stable version offers the first matching CPU build or the Android 7+ universal APK. Tap Download to fetch it. The app checks the GitHub SHA-256 digest, application ID, Android compatibility, version code and pinned signing certificate before handing the file to the Android installer. On Android 8+, allow installation from Voidly Smart if prompted and tap Install again. Installing interrupts the VPN. Reconnect afterwards. If GitHub is unreachable, use a working connection or the direct downloads above.

## First connection

1. Open **Servers → Add servers**. Import a file, paste a profile, scan a QR code, choose a QR image or enter an HTTPS subscription. A GitHub file link is converted to the raw URL. Only use sources you trust. A provider can retain the private keys it distributes.
2. Alternatively tap **Get all Voidly profiles**. The client generates each key pair locally and sends the public key, region and setup preferences to the [Voidly web generator](https://voidly.ai/vpn). Requests run sequentially with a six-second pause. The client skips recognized unexpired profiles, preserves completed imports on cancellation and stops on authentication or rate limits. The website integration can change. Starting in 0.6.2, **Settings → Auto-renew Voidly** is enabled by default. WorkManager checks about every four hours when connected, starting renewal 24 hours before expiry. Android can delay jobs. The active tunnel uses the new key on its next connection.
3. Pick a server and tap the power button. Accept the Android VPN prompt. Green means a fresh peer handshake. Confirm actual internet access separately. Rates and totals come from the tunnel counters.
   To switch profiles while connecting, reconnecting or connected, select a different row in Servers and confirm **Switch and connect**. Cancelling leaves the current attempt or tunnel unchanged. Switching briefly interrupts VPN protection while the old engine closes and the next starts.
4. **Auto** matches the profile. **WireGuard** disables AWG. **AmneziaWG** can try a standard peer with client-side compatibility settings. Custom padding and headers require a matching server. See [AmneziaWG documentation](https://docs.amnezia.org/documentation/amnezia-wg/). The app cannot change server settings.

### Renewal and upgrades

Version 0.6.2 records the exact expiry and region returned by the service. When upgrading, previous generated labels matching a known region and UTC date are treated as managed profiles. The legacy date is interpreted as midnight UTC. New manual imports and feeds are excluded. A valid same-region replacement with a later expiration keeps the saved selection and favorites. Legacy duplicate entries with the same peer key are merged on successful renewal. Failed requests, malformed responses and conflicting regions leave the old credentials in place.

## Servers and routing

- Use one interface and one peer per profile with an IPv4 address, endpoint, full IPv4 route and usable DNS. Multiple profiles may be concatenated or separated with `---`. Feeds may be Base64 encoded. Limits are 1 MiB and 64 profiles per feed. Redirects, scripts, proxy sections and partial IPv4 routes are rejected.
- In **Servers → Telegram channel**, enter a public channel link or handle and tap **Import from Telegram**. The prefilled example is WireVpnGuard. Use the refresh icon next to a channel to update it in one tap, including while connected. Importing does not switch the active profile.
- Each update requests one public preview page from Telegram, reads up to 20 posts and keeps at most 10 distinct profiles per channel including selected and active entries. No pagination or links to other feeds are followed. If no compatible profiles are found, the existing set is kept. Old unselected rows may leave the rolling list.
- Supported posts contain inline WireGuard configuration text or wireguard:// links. File-only posts require manual import. Links without DNS use 1.1.1.1 and 1.0.0.1 unless overridden. The installed engines do not support the WARP reserved parameter, so some profiles may not connect. Treat public client credentials as shared and untrusted.
- Server groups follow subscription IDs. Use the pencil to name a group. Multi-select removes marked profiles and deletes a feed when its last entry is removed. Refresh can restore removed entries from an existing feed. Remove on a single row deletes only that profile. The confirmation warns if it is the last profile in the subscription. While connected, connecting or retrying you can delete other profiles. Select all and group selection skip the active attempt.
- After the handshake, the connected profile shows TCP connection time to a VPN DNS resolver on port 53. It refreshes every 30 seconds and retries after 10 seconds on failure. If a later probe times out, the last successful reading is marked “Last” until another reply arrives. Reconnecting clears the reading. Some resolvers block these probes. If split routing excludes this app, the probe does not use the physical network.
- Settings lets you cycle system, light and dark appearance, choose the engine from a dropdown and toggle live connection details in the Android foreground notification.
- Measure host latency while disconnected. A missing probe response is inconclusive. The fastest choice uses available measurements. Failover can switch providers. In this preview, auto reconnect keeps trying after transport failures with a delay capped at 60 seconds. Disconnect or revoke the VPN permission to stop it. Auto-refresh schedules subscriptions every six hours through WorkManager.
- **Separate apps** supports Disabled (all apps), Include (only selected apps) and Exclude (all except selected apps). Changes apply on reconnect. An empty Include selection is rejected. Imported application lists are stripped. Configure DNS with comma-separated IP addresses. IPv6 requires compatible addresses and routes.
- **Kill Switch** opens Android VPN settings. After connecting once, select the gear next to Voidly Smart and enable both Always-on VPN and Block connections without VPN. Excluded apps may lose internet access. Check behavior after reboot, network changes and tunnel failure before depending on it. [Android VPN guide](https://developer.android.com/develop/connectivity/vpn)

## Privacy and troubleshooting

Android Keystore protects AES-GCM keys for profiles and subscription URLs. Room stores labels, favorites and health separately. The app keeps the latest 100 events in memory. Use **Activity** to copy or save diagnostics. Review reports before posting them.

**QR codes, clipboard links and shared .conf files contain the private key.** Anyone receiving them can use the credential. Use encrypted export for backups. The temporary file grant expires after two minutes or a new share. Recipients may retain copies. For standard profiles use **Copy for v2rayNG** and import from clipboard. Check DNS and routing in the receiving app.

- No handshake within 20 seconds can indicate an unreachable peer, expired credentials, UDP restrictions or incompatible AWG parameters. Check the engine and endpoint with your provider.
- A handshake with no browsing calls for checking DNS, routes, IPv6 and per-app settings. Android lockdown can prevent traffic outside the VPN.
- Location estimates use bundled IPv4 and IPv6 server-country tables from [sapics/ip-location-db](https://github.com/sapics/ip-location-db) under [PDDL](https://opendatacommons.org/licenses/pddl/1-0/). The endpoint country can differ from the exit. Hostname and label hints are approximate. Rebuild with `python tools/country_index.py server-country-ipv4.csv server-country-ipv6.csv`.

## فارسی

در نسخهٔ آزمایشی، اگر کانفیگی ندارید دکمهٔ اتصال در خانه دریافت خودکار از Voidly را شروع می‌کند. پس از دریافت اولین کانفیگ، مجوز اندروید را تأیید کنید. دریافت بقیه را می‌توانید متوقف کنید. دریافت دستی و جست‌وجو در بخش سرورهاست.

در خانه آی‌پی خروجی، سرعت، حجم کل و زمان اتصال و در رویدادها آی‌پی داخلی تونل نمایش داده می‌شود. برنامه برای تخمین مبدأ پیش از اتصال و برای تشخیص خروجی داخل تونل از Cloudflare استفاده می‌کند. بررسی روزانهٔ نسخه را از تنظیمات خاموش کنید. برای ارسال بازخورد همان‌جا برنامهٔ ایمیل را باز کنید. هیچ کانفیگ یا گزارشی به ایمیل پیوست نمی‌شود.

بعد از اتصال، نقشهٔ صفحهٔ اصلی خودکار مسیر تا سرور را از شبکهٔ قبل از اتصال می‌سنجد. مبدأ و خروجی تقریبی‌اند. حلقهٔ نارنجی خروجی است و نقطه‌های میانی گام‌های مسیرند. روترهای بی‌پاسخ، مسیر داخل شبکهٔ ارائه‌دهنده و مسیرهای مسدودشده در حالت قفل VPN قابل تأیید نیستند.

در رویدادها می‌توانید زمان تأیید اتصال، نوع شبکه، تأخیر تلاش مجدد و خطاها را ببینید. آی‌پی‌ها، نام کانفیگ و کلیدها در گزارش کپی‌شده یا ذخیره‌شده نمی‌آیند.

**توسعه‌دهنده — hamidnz2** · [انتشار ۰٫۶٫۵](https://github.com/hamidnz2/voidly-smart-vpn/releases/tag/v0.6.5) · [دانلود عمومی اندروید ۷ به بالا](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-universal-android7plus.apk) · [دانلود ARM64](https://github.com/hamidnz2/voidly-smart-vpn/releases/download/v0.6.5/Voidly-Smart-VPN-v0.6.5-arm64-v8a.apk)

در نسخهٔ ۰٫۶٫۵، پس از بازگشت از تنظیمات، آخرین تأخیر موفق همان اتصال حفظ می‌شود. عدد کنار «آخرین» مربوط به سنجش قبلی است. برنامه هر ۳۰ ثانیه زمان اتصال TCP به DNS تونل را می‌سنجد و در صورت خطا پس از ۱۰ ثانیه دوباره تلاش می‌کند. «بدون پاسخ» یعنی از شروع این اتصال هنوز سنجش موفقی ثبت نشده است.

در تنظیمات، موتور اتصال را از منوی یک‌ردیفی انتخاب کنید. با زدن دکمهٔ نمای برنامه بین حالت سیستم، روشن و تاریک جابه‌جا شوید. با خاموش کردن نمایش وضعیت، اعلان پایهٔ سرویس اندروید باقی می‌ماند.

اگر بررسی نسخه از داخل تونل ناموفق بود، گزینهٔ «تلاش مجدد خارج از VPN» را می‌توانید انتخاب کنید. در این صورت GitHub برای همین بررسی و دانلود، IP واقعی شبکهٔ شما را می‌بیند.

اگر معماری گوشی را نمی‌دانید، فایل **universal-android7plus** را بگیرید. برای گوشی‌های ۶۴ بیتی ARM مانند A55، فایل **arm64-v8a** کوچک‌تر است. برای گوشی‌های ۳۲ بیتی ARM فایل **armeabi-v7a** مناسب است. عدد ۷ یا ۸ در نام معماری با نسخهٔ اندروید فرق دارد.

برای بررسی نسخهٔ جدید به «تنظیمات ← دربارهٔ برنامه ← بررسی به‌روزرسانی» بروید. در صورت نیاز اجازهٔ نصب را در اندروید بدهید و دوباره روی نصب بزنید. پس از نصب VPN را دوباره وصل کنید.

**قبل از مهاجرت از Debug** از هر کانفیگ مورد نیاز خروجی رمزگذاری‌شده بگیرید و نشانی اشتراک‌ها را جداگانه نگه دارید. امضای انتشار با نسخهٔ آزمایشی فرق دارد. حذف برنامه داده‌های آن را پاک می‌کند.

۱. از «سرورها ← افزودن سرور» فایل، اشتراک HTTPS، کلیپ‌بورد یا QR را وارد کنید. برای دریافت گروهی از دکمهٔ «دریافت همهٔ کانفیگ‌های Voidly» استفاده کنید. محدودیت سرویس ممکن است دریافت را متوقف کند.

۲. سرور را انتخاب کنید و مجوز VPN اندروید را بدهید. رنگ سبز یعنی تبادل اولیه با همتا تأیید شده است. در صورت مشکل، وضعیت DNS، مسیر برنامه‌ها و صفحهٔ رویدادها را بررسی کنید.

از نسخهٔ ۰٫۶٫۲، «تمدید خودکار Voidly» در تنظیمات به‌صورت پیش‌فرض روشن است. برنامه با دسترسی به شبکه تقریباً هر چهار ساعت بررسی می‌کند و از ۲۴ ساعت مانده به انقضا، کانفیگ تازه را جایگزین می‌کند. در صورت خطا اطلاعات قبلی حفظ می‌شود. کلید تازه در اتصال بعدی به کار می‌رود. اندروید ممکن است اجرای کار پس‌زمینه را عقب بیندازد.

۳. برای قطع اضطراری، در تنظیمات VPN اندروید «VPN همیشه روشن» و «مسدود کردن اتصال‌ها بدون VPN» را فعال کنید. در این حالت ممکن است اینترنت برنامه‌های خارج از تونل قطع شود.

۴. کد QR، لینک و فایل کانفیگ شامل کلید خصوصی هستند. آن‌ها را در مخزن عمومی یا گزارش خطا منتشر نکنید.

## Build and release

Use JDK 21, Android SDK 36, Build Tools 35.0.0, NDK 27.2.12479018, CMake 3.22.1 and the checked-in Gradle wrapper. For a separate install use `./gradlew assembleDebug -Ppreview`. It has its own app data and shows the official release page for updates. To include offline cities in a debug build, pass `-PcityAssets=/path/to/directory` pointing to a dedicated folder containing only GeoIPv4.bin and GeoIP-LICENSE.txt. Open the repository root in Android Studio. On Windows replace `./gradlew` with `.\gradlew.bat`.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
./gradlew assembleRelease -PreleaseAbis=true
# Copy the five APKs from app/build/outputs/apk/release/ before the next build
./gradlew assembleRelease -Pandroid8=true
```

[Android CI](.github/workflows/android.yml) runs local tests, builds unsigned packages and exercises native backends against a disposable WireGuard peer on an Android emulator. Downloadable debug artifacts use a temporary signer. The public APKs use a separate offline release key.

For maintainers, sign the six APKs offline with Android Build Tools, verify their certificate, and stage them in a draft for the exact main commit SHA with the names above. Run [Publish Android release](.github/workflows/release.yml) on main with the draft ID. It checks CI, package identity, minimum SDKs, architectures, alignment and the pinned certificate before adding checksums and publishing. Never commit signing material or VPN credentials.

Built with Kotlin, Jetpack Compose, Room, WorkManager, Coroutines, [WireGuard Android](https://git.zx2c4.com/wireguard-android/), [AmneziaWG Android fork](https://central.sonatype.com/artifact/com.zaneschepke/amneziawg-android/2.3.7) and [ZXing](https://github.com/journeyapps/zxing-android-embedded). See [architecture notes](docs/ARCHITECTURE_FA.md) and [development roadmap](ROADMAP.md) for historical context.
