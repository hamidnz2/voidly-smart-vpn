# گزارش تست موتور Traceroute

## نتیجهٔ Build و آزمون‌ها

| مورد | نتیجه |
|---|---|
| `assembleDebug` | موفق |
| `testDebugUnitTest` | موفق؛ ۵۳ تست، ۰ شکست، ۰ خطا، ۰ مورد ردشده |
| `lintDebug` | موفق؛ ۰ خطا و ۲۳ هشدار در کل پروژه |
| `TraceRoutePolicyTest` | ۴ تست موفق برای مسیر IPv4/IPv6 و Hop بی‌پاسخ |
| کامپایل native | موفق برای `arm64-v8a`، `armeabi-v7a`، `x86` و `x86_64` |

۲۳ هشدار lint در فایل‌ها و پیشنهادهای وابستگیِ ازپیش‌موجود پروژه هستند؛ هیچ هشدار lint از فایل‌های تازهٔ موتور Traceroute گزارش نشد. نسخهٔ Gradle، AGP، Kotlin یا وابستگی‌های برنامه برای رفع هشدارها تغییر داده نشدند.
نتایج محلی بالا از اجرای متخصص Android است؛ در محیط بررسی Cue، Android SDK 36، Build Tools و NDK/CMake موجود نیستند و امکان تکرار مستقل build در همان محیط فراهم نبود. GitHub Actions `Android`، run `50328893476`، روی commit `41a5428f9b9e0e2d28c8ee7f8d5c86d43b79370f` موفق شد: verify/build/tests/lint، release/ABI buildها و Android integration job همگی سبز بودند.

## محیط ساخت

- OpenJDK/JDK: `21.0.13.1`؛ `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` و مسیر `$JAVA_HOME/bin` در `PATH` قرار گرفت.
- Gradle Wrapper: `8.11.1`؛ اجرا با JDK 21 تأیید شد.
- Android Gradle Plugin: `8.10.1`؛ بدون تغییر.
- Android SDK/compileSdk: `36`.
- NDK: `27.2.12479018`؛ CMake: `3.22.1`.
- دستور اعتبارسنجی: `./gradlew assembleDebug testDebugUnitTest lintDebug --no-daemon --console=plain`.

## APK آزمایشی

فایل تحویلی: `Voidly-Smart-VPN-debug-ci.apk`، خروجی run `50328893476` روی commit `41a5428`
اندازه: 67,397,557 بایت (حدود 64 MiB)
SHA-256: `2c7ae1f99f083c54470e5b25d330a0a989f31920d97c9949cefdccae1e6e6080`

وجود `libvoidlytrace.so` در هر چهار ABI داخل APK بررسی شد.

## بررسی رفتار و ایمنی

- **API 24 تا 36:** کد با `minSdk 24` و `compileSdk 36` build شده و lint موفق است؛ سازگاری APIها از روی سطح API و guardها بازبینی شده، اما ماتریس اجرا روی دستگاه/شبیه‌ساز API 24 تا 36 انجام نشده است. route type فقط از API 33 و با guard استفاده می‌شود.
- **عدم خروج ناخواسته از تونل:** حالت VPN فقط وقتی نشست Voidly متصل و Android شبکهٔ VPN را فعال گزارش کند probe می‌فرستد؛ سوکت صریحاً به همان Network bind می‌شود و این مسیر `protect()` را فراخوانی نمی‌کند. حالت مستقیم، در صورت فعال‌بودن VPN خود برنامه، تنها با انتخاب شبکهٔ فیزیکی و `protect()` به‌صورت عمدی از تونل خارج می‌شود. خطای bind باعث توقف می‌شود و default-network fallback وجود ندارد.
- **قطع VPN/تغییر شبکه:** عوض‌شدن Network پیش‌فرض Android، از دست‌رفتن Network انتخاب‌شده، حذف route یا ناسازگاری وضعیت نشست باعث پایان با `NETWORK_CHANGED` می‌شود. موتور برای ادامه روی شبکهٔ دیگری مهاجرت نمی‌کند. اگر Android همان Network VPN و default Network را هنگام جابه‌جایی شبکهٔ زیرین حفظ کند، سوکت به همان VPN Network می‌ماند.
- **Split Tunneling:** اگر ترافیک این برنامه از VPN عبور نکند، حالت VPN رد می‌شود؛ مقصد پیش از ارسال probe با routeهای Network سنجیده می‌شود.
- **WireGuard/AmneziaWG:** موتور فعال از نشست موجود خوانده و در `tunnelEngine` درج می‌شود؛ probeها از Network اندروید همان VPN عبور می‌کنند و مسیر start/stop یا تنظیم خود تونل را تغییر نمی‌دهند.
- **لغو:** لغو Flow به `CancellationException` تبدیل می‌شود؛ `finally` سوکت native را می‌بندد و Network callback را unregister می‌کند. انتظار native حداکثر ۱۰۰ ms است.
- **DNS و IPv4/IPv6:** DNS فقط از Network انتخاب‌شده resolve می‌شود؛ آدرس‌های DNS با family درخواستی و route موجود فیلتر می‌شوند. پیاده‌سازی native برای TTL IPv4 و hop limit IPv6 موجود است.
- **Hop بی‌پاسخ:** فقط `address=null` و `rttMillis=null` ثبت می‌شود؛ هیچ Hop یا RTT تخمینی تولید نمی‌شود.

## مقایسه با پیاده‌سازی Windows

در شاخهٔ Windows `init`، `GeoTrace.cs`/`RouteTools.cs` برای رهگیری محلی IPv4 از ICMP Echo و `IcmpSendEcho2Ex` استفاده می‌کنند؛ DIRECT با `Ping` و مسیر پیش‌فرض است، و VPN با آداپتر `Voidly…` و source IPv4 آن. `RemoteTrace.cs` جداگانه از Globalping عمومی با رضایت صریح استفاده می‌کند. این مسیر Windows، IPv6 یا بررسی صریح split route را نشان نمی‌دهد.

موتور Android در عوض UDP TTL/hop-limit و صف خطای ICMP کرنل (`IP_RECVERR`/`IPV6_RECVERR`) دارد، DNS و socket را به `Network` منتخب bind می‌کند و route را پیش از probe می‌سنجد. فایل‌های Windows فقط خوانده شدند و تغییری در آن مخزن انجام نشد.

## محدودیت تست دستگاه

هیچ دستگاه یا emulator به این محیط متصل نبود (`adb devices` خالی بود)، بنابراین رهگیری واقعی و رفتار ICMP error-queue روی دستگاه اجرا نشد. امکان دریافت پاسخ ICMP به کرنل اندروید، سازنده، اپراتور، firewall، VPN peer و تنظیمات split-tunnel وابسته است؛ این موارد برای WireGuard و AmneziaWG باید روی دستگاه واقعی آزموده شوند. در صورت پشتیبانی‌نکردن error queue، موتور خطای سوکت یا Hop بی‌پاسخ واقعی گزارش می‌کند و پاسخ ساختگی نمی‌سازد.
سناریوهای قطع VPN، جابه‌جایی Wi‑Fi/Mobile Data، split-tunnel، لغو وسط انتظار native، IPv4/IPv6 و ادامهٔ سلامت اتصال اصلی VPN از روی کد بازبینی شدند، اما هنوز اجرای end-to-end روی گوشی واقعی ندارند.

## فایل‌های تغییرکرده

- `app/build.gradle.kts`
- `app/src/main/cpp/CMakeLists.txt`
- `app/src/main/cpp/trace_engine.c`
- `app/src/main/java/com/voidlysmart/LocalTracerouteEngine.kt`
- `app/src/main/java/com/voidlysmart/Session.kt`
- `app/src/main/java/com/voidlysmart/TraceModels.kt`
- `app/src/main/java/com/voidlysmart/TraceNative.kt`
- `app/src/main/java/com/voidlysmart/TraceDns.kt`
- `app/src/main/java/com/voidlysmart/TraceSafetyPolicy.kt`
- `app/src/main/java/com/voidlysmart/TunnelService.kt`
- `app/src/test/java/com/voidlysmart/TraceRoutePolicyTest.kt`
- `app/src/test/java/com/voidlysmart/TraceDnsTest.kt`
- `docs/TRACEROUTE_API.md`
- `docs/TRACEROUTE_TEST_REPORT.md`

هیچ فایل رابط گرافیکی یا نقشه تغییر نکرد. این گزارش نتیجهٔ build و unit test را تأیید می‌کند؛ تست واقعی مسیر/ICMP روی دستگاه هنوز انجام نشده است.


## اصلاحات پس از artifact مربوط به CI

این بخش تغییرهای فعلی در working tree را ثبت می‌کند؛ نتایج build و APK بالا همچنان مربوط به commit `41a5428f9b9e0e2d28c8ee7f8d5c86d43b79370f` هستند و شامل تغییرهای زیر نیستند.

- Hybrid DNS اضافه شد: API 29+ از `DnsResolver` محدود به `Network` با `CancellationSignal` استفاده می‌کند؛ API 24–28 از یک worker یگانه با صف صفر استفاده می‌کند. timeout DNS پنج ثانیه است و IP عددی مستقیم وارد مرحلهٔ DNS نمی‌شود.
- لغو، timeout یا تغییر Network، نتیجهٔ دیررس DNS را کنار می‌گذارد. در API 24–28 لغو worker را interrupt می‌کند و Flow سریع برمی‌گردد، اما خود resolver مسدودکننده ممکن است تا بازگشت طبیعی در پس‌زمینه بماند؛ تست جدید اشغال worker واحد و جلوگیری از انباشت را پوشش می‌دهد.
- DIRECT هنگام VPN فعال فقط وقتی مجاز است که session خود برنامه متصل و Lockdown خاموش باشد؛ API 30+ علاوه بر آن تطابق مثبت owner UID را می‌خواهد. در API 24–28 bypass مستقیم هنگام VPN فعال fail-closed است. حالت `VPN` نیز اکنون سرویس فعال همان برنامه و Session/موتور منطبق را لازم دارد و در API 30+ owner UID را تطبیق می‌دهد؛ `VPN` همچنان هرگز `protect()` نمی‌کند.
- پیش از بازکردن socket و هر probe، Network، route، session و سیاست مالکیت دوباره بررسی می‌شوند. هر اجرا یک gate دارد که علامت‌گذاری callback تغییر شبکه، بررسی نهایی Network/route و ارسال probe را سری می‌کند. در `DIRECT` با VPN فعال، ارسال همچنین با قفل lifecycle سرویس از stop/revoke/teardown سری می‌شود. دو تست هم‌زمانی این ترتیب‌ها را می‌سنجند؛ `onRevoke()` و stop فوراً `stopping` و teardown پیش از native close مقدار `tearingDown` را ثبت می‌کنند؛ socket در `finally` بسته می‌شود.
- مستندات و تست‌ها قرارداد UI را روشن می‌کنند: UI باید state محلی `CANCELLED` را پیش از لغو collector Job تنظیم کند؛ Flow snapshot نهایی `CANCELLED` نمی‌دهد.
- موتور، helperها و تست‌های متمرکز با Kotlin compiler 2.0.21، Android API 34 و coroutines 1.10.2 کامپایل شدند؛ ۱۳ تست پاس شد، از جمله DNS/cancellation/late answers، bypass و مالکیت VPN، بستن سوکت، و دو تست هم‌زمانی برای تغییر شبکه و stop. harness برای وابستگی‌های اپ از stub موقت استفاده کرد؛ خود `TunnelService.kt` در آن کامپایل نشد، پس این نتیجه تست helper/policy است نه build کامل سرویس Android. اجرای `./gradlew testDebugUnitTest --no-daemon --console=plain` پیش از compile با خطای نبود Android SDK (`ANDROID_HOME` یا `sdk.dir`) متوقف شد؛ full Gradle suite، lint و APK تازه هنوز اعتبارسنجی نشده‌اند. APK موجود و SHA-256 بالای گزارش مربوط به CI قبلی است و این تغییرهای محلی را ندارد.
