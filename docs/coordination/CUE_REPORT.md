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
- APK تحویلی از artifact نهایی CI است؛ 67,397,557 بایت، SHA-256 `42075e97170e0765dfd41a8e68f60a65132ccaa640a6e3b2913bd0c1beb3e4e4`.

## تست و بازبینی

- متخصص Android گزارش کرده است: `assembleDebug` موفق؛ `testDebugUnitTest` موفق با ۵۳ تست؛ `lintDebug` موفق با ۰ خطا و ۲۳ هشدار پروژه؛ native build برای `arm64-v8a`، `armeabi-v7a`، `x86` و `x86_64` موفق.
- این build در محیط متخصص Android اجرا شد؛ در محیط Cue، Android SDK 36، Build Tools و NDK/CMake حاضر نیستند و build مستقل از این clone ممکن نبود. GitHub Actions `Android`، run `50327442764`، روی commit نهایی `044f6323a325d2f317bd0bbb82691ceaeb421c4a` موفق شد: verify/build/tests/lint، release/ABI buildها و Android integration job همگی پاس شدند. Actions هشدار نگهداری برای Node.js 20 و `setup-java@v4` داد؛ تست را مسدود نکردند.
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
- `app/src/main/java/com/voidlysmart/TunnelService.kt`
- `app/src/test/java/com/voidlysmart/TraceRoutePolicyTest.kt`
- `docs/TRACEROUTE_API.md`
- `docs/TRACEROUTE_TEST_REPORT.md`
- `docs/coordination/CUE_REPORT.md`

## موانع و گام بعدی

- در مخزن Android، Issue باز یا تخصیص‌یافتهٔ مرتبط پیدا نشد؛ بنابراین Issue تازه ساخته نشد و کامنت Issue ثبت نشده است.
- شاخهٔ اختصاصی push شده و Draft PR به `feature/traceroute` ساخته شده است: https://github.com/hamidnz2/voidly-smart-vpn/pull/2 . هیچ Issue مرتبطی پیدا نشد. Merge بدون تأیید مالک انجام نمی‌شود.
