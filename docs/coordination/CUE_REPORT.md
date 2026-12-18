# [Cue] گزارش موتور Traceroute

تاریخ: 2026-12-18
شاخه: `feature/cue-trace-engine`
پایه: `feature/traceroute`، commit `f8c220afbda0d177d2c6dd2561e2857da663a9d9`
Commit اجرای موتور: `179e7c1cc3eb1837b5131dd22131ca8941feadcd`.

## انجام‌شده

- قوانین مرکزی در `coordination/ai-team` خوانده شد؛ Cue مالک موتور و قرارداد API است. شاخهٔ موتور فقط در clone اختصاصی Cue تغییر کرده است.
- کد Windows در شاخهٔ `init` فقط خوانده شد: فایل‌های `GeoTrace.cs`، `RemoteTrace.cs` و `RouteTools.cs`. مقایسهٔ رفتاری در گزارش تست ثبت شده؛ سورس Windows یا دارایی‌هایش کپی نشده‌اند.
- پچ ۱۱ فایلی متخصص Android با SHA-256 `7e93b46c041f8bb53a43d47e066dfc55a36d4756a905ee9dc7260baa8c524723` دریافت و `git apply --check` روی پایهٔ موردنظر موفق شد؛ کد در commit `179e7c1` روی شاخهٔ Cue ثبت و push شد.
- قرارداد `Flow<TraceMeasurement>`، ورودی `TraceRequest`، IPv4/IPv6، خطا/وضعیت نهایی، لغو، fail-closed، split-tunnel و مالکیت فایل‌ها در `docs/TRACEROUTE_API.md` مستند شد.
- APK نهاییِ CI روی head کد `41a5428f9b9e0e2d28c8ee7f8d5c86d43b79370f`، از run `50328893476` است؛ 67,397,557 بایت، SHA-256 `2c7ae1f99f083c54470e5b25d330a0a989f31920d97c9949cefdccae1e6e6080`. فایل تحویلی با همین artifact جایگزین شد.

## تست و بازبینی

- متخصص Android گزارش کرده است: `assembleDebug` موفق؛ `testDebugUnitTest` موفق با ۵۳ تست؛ `lintDebug` موفق با ۰ خطا و ۲۳ هشدار پروژه؛ native build برای `arm64-v8a`، `armeabi-v7a`، `x86` و `x86_64` موفق.
- این build در محیط متخصص Android اجرا شد؛ در محیط Cue، Android SDK 36، Build Tools و NDK/CMake حاضر نیستند و build مستقل از این clone ممکن نبود. GitHub Actions `Android`، run `50328893476`، روی head `41a5428f9b9e0e2d28c8ee7f8d5c86d43b79370f` موفق شد: verify/build/tests/lint، release/ABI buildها و Android integration job همگی پاس شدند. Actions هشدار نگهداری برای Node.js 20 و `setup-java@v4` داد؛ تست را مسدود نکردند.
- تست گوشی واقعی، emulator و مسیر ICMP error-queue روی Android انجام نشده است. برای WireGuard/AWG و حالت‌های split-tunnel، IPv4/IPv6، لغو و تغییر Wi‑Fi/Mobile Data هنوز آزمون دستگاه لازم است.
- بازبینی کد و مستندات: route/socket به Network انتخاب‌شده مقید است؛ مسیر VPN از `protect()` استفاده نمی‌کند؛ تغییر Network پیش‌فرض Android، فقدان route و قطع Network انتخاب‌شده در میانهٔ کار خطای `NETWORK_CHANGED` می‌دهد و هیچ مهاجرتی به شبکهٔ دیگر انجام نمی‌شود. این guard در دور نهایی بازبینی به کد اضافه و قرارداد هم‌راستا شد؛ بررسی از روی سورس است، نه آزمون runtime.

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
- `docs/coordination/CUE_REPORT.md`

## موانع و گام بعدی

- Issue باز #1 متعلق به UI موز است؛ Issue اختصاصی موتور پیدا نشد، پس Issue نامرتبطی ساخته نمی‌شود. نتیجهٔ فنی موتور در PR #2 ثبت می‌شود.
- Draft PR #2 به `feature/traceroute`: https://github.com/hamidnz2/voidly-smart-vpn/pull/2 . تصمیم‌های مالک دربارهٔ استثنای DIRECT و Hybrid DNS ثبت و اجرا شده‌اند؛ PR باید Draft بماند و بدون تأیید جداگانه merge نشود.


## پیگیری پس از تصمیم مالک دربارهٔ Hybrid DNS و bypass

تصمیم مالک ثبت شد: Hybrid DNS، timeout پنج‌ثانیه‌ای، حذف DNS برای IP مستقیم، نادیده‌گرفتن پاسخ دیررس پس از لغو/timeout/تغییر شبکه، و حفظ قرارداد قبلی `protect()`/fail-closed. تغییرهای محلی در موتور، تست و `docs/TRACEROUTE_API.md` پیاده‌سازی شدند؛ UI/map متعلق به Muse دست‌نخورده است. `DIRECT` در API 24–28 هنگام VPN فعال fail-closed می‌شود؛ API 29 نیازمند session متصل و Lockdown خاموش است؛ API 30+ تطابق مثبت owner UID را هم الزام می‌کند.

- Hybrid DNS، owner/Lockdown guardها، لغو پاسخ دیررس و gate اتمی برای تغییر شبکه طبق تصمیم مالک پیاده‌سازی شدند. بازبینی مستقل race میان stop/revoke/teardown و DIRECT send را پیدا کرد؛ ارسال با قفل lifecycle سری شد. بازبینی بعدی race callback تغییر شبکه را هم یافت؛ `TraceNetworkChangeGate` اکنون callback invalidation را با validation و probe send سری می‌کند. بازبین deadlock ناشی از قفل‌ها پیدا نکرد؛ تماس‌های شبکه/Lockdown زیر قفل می‌توانند در صورت کندی چارچوب Android، توقف را کمی عقب بیندازند. UI/map متعلق به Muse دست‌نخورده است.
- ۱۳ تست متمرکز با Kotlin compiler 2.0.21، Android API 34 و coroutines 1.10.2 پاس شدند؛ شامل DNS/cancellation/late answers، bypass و مالکیت VPN، cleanup سوکت و دو تست هم‌زمانی send-vs-stop و send-vs-network-change. harness برای وابستگی‌های اپ از stub استفاده کرد؛ خود `TunnelService.kt` در آن کامپایل نشد. `./gradlew testDebugUnitTest --no-daemon --console=plain` پیش از compile به‌علت نبود Android SDK (`ANDROID_HOME`/`sdk.dir`) متوقف شد؛ full Gradle suite، lint و APK تازه هنوز اعتبارسنجی نشده‌اند.
- تغییرها هنوز در working tree هستند و پس از push باید CI همین نسخه را بسازد؛ APK و SHA گزارش‌شدهٔ بالا متعلق به head قبلی است. Commit، run ID، نتیجه و fingerprint تازه در این گزارش و کامنت `[Cue]` PR #2 ثبت می‌شوند. PR Draft می‌ماند و هیچ merge انجام نمی‌شود؛ تست واقعی دستگاه همچنان pending است.
