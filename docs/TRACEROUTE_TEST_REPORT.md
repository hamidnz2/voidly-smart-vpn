# گزارش تست موتور Traceroute

## نتیجهٔ Build و آزمون‌ها

| مورد | نتیجه |
|---|---|
| CI verify — run `50339959522`, commit `223d2ad894f1143e5f2f651d95b82dc0a63acefc` | موفق؛ build، تست واحد، lint و بررسی APK |
| Release builds در همان run | موفق |
| Emulator integration در همان run | ناموفق؛ `DeviceTest` در `libam-go.so` با signal 11 crash کرد |
| CI push run `50339949247` | ناموفق؛ نصب NDK با `Archive is not a ZIP archive` متوقف شد |
| Focused standalone suite فعلی | موفق؛ ۲۴ از ۲۴، جدا از Gradle و بدون پوشش device |
| Android Gradle فعلی | موفق؛ `:app:testDebugUnitTest` برابر ۸۶ از ۸۶، صفر failure/error/skip؛ `:app:assembleDebug` نیز موفق |
| `TraceRoutePolicyTest` | ۴ تست موفق برای مسیر IPv4/IPv6 و Hop بی‌پاسخ |
| کامپایل native | موفق برای `arm64-v8a`، `armeabi-v7a`، `x86` و `x86_64` |

ردیف‌های CI و artifact بالا مربوط به commit تاریخی `223d2ad...` هستند. در آن زمان standalone 13/13 با Kotlin 2.0.21، Android API 34 و coroutines 1.10.2 اجرا شد؛ برای وابستگی‌های اپ از stub استفاده کرد و `TunnelService.kt` را کامپایل نکرد، پس build کامل سرویس محسوب نمی‌شود. اجرای کامل Gradle فعلی و standalone 24/24 جداگانه در بخش مورخ زیر ثبت شده‌اند.

## محیط ساخت

- OpenJDK/JDK: `21.0.13.1`؛ `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` و مسیر `$JAVA_HOME/bin` در `PATH` قرار گرفت.
- Gradle Wrapper: `8.11.1`؛ اجرا با JDK 21 تأیید شد.
- Android Gradle Plugin: `8.10.1`؛ بدون تغییر.
- Android SDK/compileSdk: `36`.
- NDK: `27.2.12479018`؛ CMake: `3.22.1`.
- دستور اعتبارسنجی: `./gradlew assembleDebug testDebugUnitTest lintDebug --no-daemon --console=plain`.

## APK آزمایشی

فایل: `Voidly-Smart-VPN-debug.apk`، خروجی verify موفق run `50339959522` برای commit `223d2ad894f1143e5f2f651d95b82dc0a63acefc`
اندازه: 67,413,941 بایت
SHA-256: `f0873861f80a3bbf957600757ffc3e1574bf8e3327f7b023b45c7ffaef1970d9`

SHA-256 فایل دانلودشده با `SHA256SUMS.txt` همان artifact تطبیق داده شد.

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

هیچ دستگاه یا emulator به Sandbox محلی متصل نبود (`adb devices` خالی بود)، بنابراین رهگیری واقعی روی دستگاه اجرا نشد. CI emulator integration در run `50339959522` اجرا شد اما `DeviceTest` در `libam-go.so` با signal 11 crash کرد. امکان دریافت پاسخ ICMP به کرنل اندروید، سازنده، اپراتور، firewall، VPN peer و تنظیمات split-tunnel وابسته است؛ این موارد برای WireGuard و AmneziaWG هنوز باید روی دستگاه واقعی آزموده شوند. در صورت پشتیبانی‌نکردن error queue، موتور خطای سوکت یا Hop بی‌پاسخ واقعی گزارش می‌کند و پاسخ ساختگی نمی‌سازد.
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

این بخش اصلاحات نهایی روی commit `223d2ad894f1143e5f2f651d95b82dc0a63acefc` را ثبت می‌کند؛ نتایج CI و APK بالا نیز مربوط به همین commit هستند.

- Hybrid DNS اضافه شد: API 29+ از `DnsResolver` محدود به `Network` با `CancellationSignal` استفاده می‌کند؛ API 24–28 از یک worker یگانه با صف صفر استفاده می‌کند. timeout DNS پنج ثانیه است و IP عددی مستقیم وارد مرحلهٔ DNS نمی‌شود.
- لغو، timeout یا تغییر Network، نتیجهٔ دیررس DNS را کنار می‌گذارد. در API 24–28 لغو worker را interrupt می‌کند و Flow سریع برمی‌گردد، اما خود resolver مسدودکننده ممکن است تا بازگشت طبیعی در پس‌زمینه بماند؛ تست جدید اشغال worker واحد و جلوگیری از انباشت را پوشش می‌دهد.
- DIRECT هنگام VPN فعال فقط وقتی مجاز است که session خود برنامه متصل و Lockdown خاموش باشد؛ API 30+ علاوه بر آن تطابق مثبت owner UID را می‌خواهد. در API 24–28 bypass مستقیم هنگام VPN فعال fail-closed است. حالت `VPN` نیز اکنون سرویس فعال همان برنامه و Session/موتور منطبق را لازم دارد و در API 30+ owner UID را تطبیق می‌دهد؛ `VPN` همچنان هرگز `protect()` نمی‌کند.
- پیش از بازکردن socket و هر probe، Network، route، session و سیاست مالکیت دوباره بررسی می‌شوند. هر اجرا یک gate دارد که علامت‌گذاری callback تغییر شبکه، بررسی نهایی Network/route و ارسال probe را سری می‌کند. در `DIRECT` با VPN فعال، ارسال همچنین با قفل lifecycle سرویس از stop/revoke/teardown سری می‌شود. دو تست هم‌زمانی این ترتیب‌ها را می‌سنجند؛ `onRevoke()` و stop فوراً `stopping` و teardown پیش از native close مقدار `tearingDown` را ثبت می‌کنند؛ socket در `finally` بسته می‌شود.
- مستندات و تست‌ها قرارداد UI را روشن می‌کنند: UI باید state محلی `CANCELLED` را پیش از لغو collector Job تنظیم کند؛ Flow snapshot نهایی `CANCELLED` نمی‌دهد.
- موتور، helperها و تست‌های متمرکز با Kotlin compiler 2.0.21، Android API 34 و coroutines 1.10.2 کامپایل شدند؛ ۱۳ تست پاس شد، از جمله DNS/cancellation/late answers، bypass و مالکیت VPN، بستن سوکت، و دو تست هم‌زمانی برای تغییر شبکه و stop. harness برای وابستگی‌های اپ از stub موقت استفاده کرد؛ خود `TunnelService.kt` در آن کامپایل نشد، پس این نتیجه تست helper/policy است نه build کامل سرویس Android. اجرای کامل Gradle در Sandbox پیش از compile با نبود Android SDK (`ANDROID_HOME` یا `sdk.dir`) متوقف شد. در مقابل، CI verify روی همان commit، build، تست واحد و lint را پاس کرد و release builds هم موفق شدند؛ emulator integration crash کرد و run جداگانهٔ push با خطای آرشیو NDK متوقف شد. APK و SHA-256 بالا از verify موفق همان commit است.


## بررسی پس از تست گوشی — تشخیص و regressionهای 2026-12-18

- **تشخیص مسیر:** محلی engine فقط آدرس hop و RTT اندازه‌گیری‌شده را می‌فرستد و location را جعل نمی‌کند. در integration commit `bc090339a3fe73a676d1914cb1c239791d4e566a`، `Dashboard`، `TraceScreen` را بدون `locate` صدا می‌زند، ولی `TraceScreen` یک پیش‌فرض `TraceGeo.locate` دارد و آن را به `TraceController` وصل می‌کند؛ پس در همین commit مسیر offline GeoIP در سورس برقرار است. مکان‌یابی بر پایهٔ کشور و centroid آن تقریبی است؛ IP خصوصی/ناشناخته بی‌مکان می‌ماند. چون hash/build ref APK نصب‌شده موجود نیست، نسخهٔ روی گوشی و رابطه‌اش با commit فعلی قابل اثبات نیست.
- **Hop/RTT/status:** پاسخ‌های ICMP error queue آدرس responder و RTT سنجیده‌شده از send تا receive را می‌دهند. hop بی‌پاسخ با آدرس و RTT تهی حفظ می‌شود، پاسخ مقصد معتبر `REACHED` است، اتمام max hops بدون پاسخ مقصد `UNCONFIRMED` می‌ماند و خطای واقعی `FAILED` با enum خطا می‌شود. Flow ابتدا `RUNNING` و snapshotهای کامل تجمعی می‌فرستد؛ هنگام cancellation UI باید `CANCELLED` را پیش از لغو collector تنظیم کند.
- **IPv6 header regression:** C قبلاً marker طول 6 را برای پاسخ IPv6 هجده‌بایتی می‌نوشت، در حالی که parser شانزده‌بایتی لازم می‌دانست؛ در نتیجه پاسخ‌های IPv6 به `NETWORK_ERROR` می‌رسیدند. اکنون marker برابر 16 است و parser داخلی مشترک این قرارداد را enforce می‌کند. پنج تست decoder، IPv4/IPv6 intermediate و destination/reached و رد marker قدیمی را می‌پوشانند.
- **Privacy logs:** formatter فقط enumها، شمارنده‌های aggregate (hop/answered/silent/route-location) و مدت را چاپ می‌کند. تست regression نمونه‌های IP، hostname، شهر و مختصات را بررسی می‌کند؛ هیچ متن خام هدف، پروفایل یا exception وارد لاگ نمی‌شود. تداوم/اتمام/لغو ثبت می‌شوند بدون تغییر در semantics جریان.
- **اجرای فعلی:** شش تست متمرکز standalone پاس شدند (5 decoder + 1 diagnostics privacy); `git diff --check` پاک است. تلاش Gradle برای `:app:testDebugUnitTest --tests com.voidlysmart.TraceReplyParserTest --offline` قبل از compile به‌علت نبود Android SDK (`ANDROID_HOME`/`sdk.dir`) fail شد. CI قدیمی برای commit `223d2ad...`، hash APK آن و emulator crash بالاتر ثبت شده‌اند, و runهای مربوط به commit جدید در بخش «نتیجهٔ نهایی CI» ثبت شده‌اند. تست end-to-end روی دستگاه و تعیین APK نصب‌شده تا دریافت hash/build ref باز هستند.


## نتیجهٔ نهایی CI برای commit `e739a3d9fe862f3c8ff8f5273e517e26ad4761e4`

دو run مربوط به همین commit موفق شدند: push `50351006778` و pull request `50351017061`. هر دو `verify`، `release-build` و Android integration را پاس کردند؛ مجموع checkهای PR برابر 6 موفق از 6 است. این نتایج build و آزمون CI فعلی را تأیید می‌کنند؛ آزمون گوشی واقعی انجام نشده است. گزارش پیشین در زمان pending بودن runها نوشته شده بود. اجرای محلی Gradle همچنان به‌علت Android SDK مفقود (`ANDROID_HOME`/`sdk.dir`) پیش از compile متوقف می‌شود. hash/build ref APKای که روی گوشی نصب شده دریافت نشده، پس نمی‌توان آن را به artifact یا commit خاصی نسبت داد.


## پیگیری CI پس از commit گزارش‌ها `f462a9f9c2ebedd3f9e941aa2ef026676fcf765e`

این commit فقط گزارش‌ها را تغییر داده است. push run `50352152891` هر سه check را پاس کرد. PR run `50352161714`: `verify` و `release-build` موفق، Android device integration ناموفق؛ `DeviceTest` با پیام «Process crashed» پایان یافت. Retry همان job نیز شکست را تکرار کرد؛ خروجی امن retry signal/module را مشخص نکرد، اما تلاش اولیه signal 11 در `libam-go.so` ثبت کرده بود. در مقابل، commit کد موتور `e739a3d9fe862f3c8ff8f5273e517e26ad4761e` هر شش check را در runهای push و PR پاس کرد. پس وضعیت فعلی PR برای head گزارش‌محور یک check ناموفق دارد؛ شواهد موجود آن را به تغییر گزارش‌ها نسبت نمی‌دهد. اجرای محلی Gradle هنوز پیش از compile به‌علت نبود Android SDK در Sandbox متوقف می‌شود.

این نتیجه وضعیت زمان head `f462a9f` را توصیف می‌کند؛ وضعیت head بعدی در بخش زیر آمده است.


## نتیجهٔ CI برای commit گزارش‌ها `554a2395ccce1f4ad547cb06f196f2f069d2b323`

run push `50353752731` و run PR `50353760152` هر دو verify، release-build و Android device integration را پاس کردند؛ همان head شش check سبز از شش داشت. شکست DeviceTest در head گزارش‌محور پیشین `f462a9f` در این اجراهای بعدی تکرار نشد و علت آن شکست قبلی قطعی نشده است. این commit فقط گزارش‌ها را تغییر داده؛ نتیجهٔ 6/6 تست standalone decoder/diagnostics و محدودیت اجرای محلی Gradle به‌علت نبود Android SDK تغییری نکرده است. تست واقعی روی گوشی و تعیین دقیق APK نصب‌شده هنوز به hash/build ref نیاز دارد.


## CI result for report-only head `7aae2349e9f7b05ea5c7082ecaac60efd5753f1c`

Push run `50354964151`: `verify` and `release-build` passed; Android device integration failed when `DeviceTest` crashed (signal 11, `libam-go.so`). PR run `50354970884` passed `verify`, `release-build`, and device integration (3/3 jobs, 6/6 PR checks). The failure did not occur in the simultaneous PR run, so the push/PR emulator discrepancy remains unexplained; no source code changed after the fully green engine commit `e739a3d`. Focused standalone regression tests remain 6/6; full local Gradle execution is blocked before compilation by the unavailable Android SDK. The installed APK/build cannot be identified without its hash or build reference.

## نتیجهٔ اجرای فعلی Cue و هماهنگی — 2026-12-19

- **Engine/API commit:** `f714f8e0434041157931612c0f2a25f100e25444` روی `feature/cue-trace-engine`. تغییرهای engine/API/native/regression tests commit شده‌اند؛ گزارش‌ها در همین شاخه به‌روز می‌شوند. رابط، globe/map، main و شاخهٔ Muse تغییر نکرده‌اند.
- **Android Gradle:** اجرا با `ANDROID_HOME=/workspace/.android-sdk ANDROID_SDK_ROOT=/workspace/.android-sdk ./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon --console=plain` موفق شد. XML خروجی: ۱۸ فایل، ۸۶ تست، صفر failure، صفر error و صفر skipped؛ `assembleDebug` موفق. APK دیباگ محلی ساخته شد، اما روی دستگاه نصب/آزمایش نشد.
- **Standalone:** focused suite جداگانه ۲۴/۲۴ با Kotlin 2.0.21 و JUnit 4.13.2 پاس شد. این نتیجه مستقل از اجرای Gradle است و جایگزین تست واقعی گوشی نمی‌شود.
- **CI روی PR #4 head `975bcec6c779dc01392df9de25a386babee732d1`:** PR run `50388864550`، verify/release-build/device هر سه موفق؛ push run `50388855900` در verify هنگام دریافت `junit:junit:4.13.2` از Maven Central با HTTP 429 متوقف شد، release-build موفق و device به‌علت verify skipped شد. در head قدیمی‌تر `26261ff`, run `50384698476` یک assertion نامرتبط profile-render در `CoreTest.kt:130` شکست داد و run هم‌SHA push `50384687878` موفق بود؛ علت اختلاف run از شواهد موجود معلوم نیست.
- **Integration dependency:** PR #4 هنوز Remote را با `measure()` نهایی جمع می‌کند و target خالی را رد می‌کند؛ Cue API در `f714f8e` Flow تجمعی `trace()/replay()`، replay فقط GET، consent برای probe جدید، validation و timing پیش‌فرض هم‌راستا با Windows را فراهم می‌کند. Muse مسئول collect کردن Flow و UI است؛ blank target به exit IPv4 واقعی از session فعال VPN وابسته است.
- **محدودیت و وضعیت GitHub:** تست end-to-end روی گوشی و hash/build APK نصب‌شده در دسترس نیست؛ رفتار runtime و علت دقیق screenshot با این نتایج اثبات نمی‌شود. PR #2 و #4 باید OPEN/Draft بمانند. Watcher جدید Cue test درخواست نکرده و watcher مربوط به `VOIDLY-ACK-02-MUSE` فقط برای Muse است؛ ACK تکراری ارسال نمی‌شود. هیچ merge، release، publish یا tag انجام نشده است.
