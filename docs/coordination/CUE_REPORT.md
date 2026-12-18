# [Cue] گزارش موتور Traceroute

تاریخ: 2026-12-18
شاخه: `feature/cue-trace-engine`
پایه: `feature/traceroute`، commit `f8c220afbda0d177d2c6dd2561e2857da663a9d9`
Commit نهایی پیاده‌سازی موتور: `223d2ad894f1143e5f2f651d95b82dc0a63acefc` (روی شاخه push شده).

## انجام‌شده

- قوانین مرکزی در `coordination/ai-team` خوانده شد؛ Cue مالک موتور و قرارداد API است. شاخهٔ موتور فقط در clone اختصاصی Cue تغییر کرده است.
- کد Windows در شاخهٔ `init` فقط خوانده شد: فایل‌های `GeoTrace.cs`، `RemoteTrace.cs` و `RouteTools.cs`. مقایسهٔ رفتاری در گزارش تست ثبت شده؛ سورس Windows یا دارایی‌هایش کپی نشده‌اند.
- پچ ۱۱ فایلی متخصص Android با SHA-256 `7e93b46c041f8bb53a43d47e066dfc55a36d4756a905ee9dc7260baa8c524723` دریافت و `git apply --check` روی پایهٔ موردنظر موفق شد؛ کد در commit `179e7c1` روی شاخهٔ Cue ثبت و push شد.
- قرارداد `Flow<TraceMeasurement>`، ورودی `TraceRequest`، IPv4/IPv6، خطا/وضعیت نهایی، لغو، fail-closed، split-tunnel و مالکیت فایل‌ها در `docs/TRACEROUTE_API.md` مستند شد.
- APK دیباگ از verify موفق CI run `50339959522` برای commit `223d2ad894f1143e5f2f651d95b82dc0a63acefc` دریافت شد؛ 67,413,941 بایت، SHA-256 `f0873861f80a3bbf957600757ffc3e1574bf8e3327f7b023b45c7ffaef1970d9`. هش دانلود با `SHA256SUMS.txt` همان artifact تطبیق داده شد.

## تست و بازبینی

- CI run `50339959522` روی commit نهایی، build، تست واحد، lint، بررسی امضای APK و release builds را پاس کرد. Android emulator integration در همان run شکست خورد: `DeviceTest` داخل `libam-go.so` با signal 11 crash کرد.
- CI push run `50339949247` پیش از تکمیل verify شکست خورد؛ نصب NDK خطای `Archive is not a ZIP archive` داد. این خطا نتیجهٔ مستقل run موفق PR را تغییر نمی‌دهد.
- در Sandbox، اجرای کامل Gradle پیش از compile به‌علت نبود Android SDK (`ANDROID_HOME`/`sdk.dir`) متوقف شد. مجموعهٔ متمرکز standalone با stubهای وابستگی اپ ۱۳ تست از ۱۳ تست را پاس کرد، اما `TunnelService.kt` را کامپایل نکرد.
- تست واقعی روی گوشی Android و مسیر ICMP error-queue هنوز انجام نشده است. رفتار emulator در CI هم به‌علت crash تأیید نشد؛ برای WireGuard/AWG، split-tunnel، IPv4/IPv6، لغو و تغییر Wi‑Fi/Mobile Data آزمون واقعی دستگاه همچنان لازم است.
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
- ۱۳ تست متمرکز با Kotlin compiler 2.0.21، Android API 34 و coroutines 1.10.2 پاس شدند؛ شامل DNS/cancellation/late answers، bypass و مالکیت VPN، cleanup سوکت و دو تست هم‌زمانی send-vs-stop و send-vs-network-change. harness برای وابستگی‌های اپ از stub استفاده کرد؛ خود `TunnelService.kt` در آن کامپایل نشد. اجرای کامل Gradle در Sandbox به‌علت نبود Android SDK (`ANDROID_HOME`/`sdk.dir`) پیش از compile متوقف شد؛ CI روی commit نهایی build، unit tests، lint و release builds را پاس کرد.
- نتیجهٔ commit، run IDها، مشکلات CI و fingerprint در PR #2 نیز با کامنت `[Cue]` ثبت شده است: https://github.com/hamidnz2/voidly-smart-vpn/pull/2#issuecomment-7847032374 . این commit گزارش‌ها فقط مستندات را به‌روز می‌کند؛ Draft PR #2 باید Draft بماند و هیچ merge انجام نمی‌شود. تست واقعی دستگاه همچنان pending است.


## پیگیری تشخیص مسیر روی کره و رفع IPv6 — 2026-12-18

- **علت ریشه‌ای در جریان مسیر:** موتور محلی عمداً `location=null` برای hopها می‌فرستد و فقط responder address و RTT اندازه‌گیری‌شده را گزارش می‌کند؛ کره برای رسم مسیر به locationهای hop نیاز دارد. بررسی منبع integration با commit `bc090339a3fe73a676d1914cb1c239791d4e566a` نشان می‌دهد `Dashboard` آرگومان `locate` را صریح نمی‌فرستد، اما `TraceScreen` در نبود آن `TraceGeo.locate` آفلاین را به `TraceController` وصل می‌کند. بنابراین در همین commit مسیر enrichment در سورس وجود دارد؛ حذف آرگومان صریح به‌تنهایی علت فعلی نیست. `TraceGeo` کشور را از جدول‌های محلی می‌گیرد و مختصات centroid کشور را به‌صورت تقریبی می‌دهد؛ IP خصوصی/ناشناخته بدون مختصات می‌ماند. چون hash و build ref APK نصب‌شده ارائه نشده، نمی‌توان تأیید کرد گوشی همین integration commit را اجرا کرده یا علت مشاهدهٔ همان نصب را قطعی دانست.
- **Hop، RTT و وضعیت:** پاسخ فقط از ICMP error queue خوانده می‌شود؛ hop پاسخ‌دار آدرس responder و RTT اندازه‌گیری‌شده از زمان ارسال تا دریافت را دارد. timeout یک hop فقط `address=null` و `rttMillis=null` ثبت می‌کند. پاسخ مقصد معتبر وضعیت `REACHED` می‌دهد؛ پایان سقف hopها بدون پاسخ مقصد `UNCONFIRMED` است؛ خطا با `FAILED` و error enum ثبت می‌شود. Flow ابتدا snapshot با `RUNNING`، سپس snapshotهای تجمعی هر hop و در پایان نتیجهٔ terminal می‌دهد. لغو collector عمداً به‌جای تضمین emission نهایی توسط Flow در UI به `CANCELLED` تبدیل می‌شود.
- **اصلاح IPv6:** `trace_engine.c` اکنون marker طول را 4 برای IPv4 و 16 برای IPv6 می‌نویسد. `LocalTracerouteEngine.parseReply()` از `TraceReplyParser.decode()` مشترک و قابل آزمون استفاده می‌کند؛ طول/marker/flag نامعتبر همچنان به `NETWORK_ERROR` نگاشت می‌شود. marker قدیمی IPv6 برابر 6 برای پاسخ 18‌بایتی رد می‌شود.
- **لاگ تشخیصی امن:** formatter فقط event/mode/status/error enum، تعداد hopهای واقعی، پاسخ‌دار/بی‌پاسخ، تعداد locationهای route و مدت را ثبت می‌کند؛ IP، hostname/target، شهر، مختصات، profile، شناسه و متن exception وارد لاگ نمی‌شوند. completion/failure/cancellation و lifecycle remote ثبت می‌شوند؛ معنای Flow/UI تغییر نکرده است.
- **آزمون‌ها و محدودیت:** standalone Kotlin/JUnit focused suite با Kotlin 2.0.21، JUnit 4.13.2 و stub موقت Android Log پاس شد: 6/6 (پنج تست decoder IPv4/IPv6 intermediate/destination و marker قدیمی، یک تست privacy formatter). `git diff --check` پاک است. اجرای مجدد Gradle `:app:testDebugUnitTest --tests com.voidlysmart.TraceReplyParserTest --offline` پیش از compile به‌علت نبود Android SDK (`ANDROID_HOME`/`sdk.dir`) متوقف شد؛ هنگام نگارش، runهای CI برای این commit هنوز pending بودند (نتیجهٔ نهایی در بخش به‌روزرسانی CI آمده است) و تست ICMP واقعی دستگاه نیز انجام نشده است. hash/build ref دستگاه لازم است تا نتیجهٔ گوشی را به build مشخصی نسبت دهیم.
- **مالکیت و پیگیری:** هیچ UI/map یا شاخهٔ Muse تغییر نکرد. Issue #1 همچنان متعلق به Muse است؛ گزارش فنی Cue در Draft PR #2 ثبت می‌شود. PR باید Draft بماند؛ merge، release و publish انجام نمی‌شود.


## به‌روزرسانی نتیجهٔ CI برای commit `e739a3d9fe862f3c8ff8f5273e517e26ad4761e4`

جملهٔ بخش آزمون‌ها دربارهٔ نبود CI برای این تغییرها پیش از تکمیل runها نوشته شد. پس از push، run شمارهٔ `50351006778` از نوع push و run شمارهٔ `50351017061` از نوع pull request هر دو موفق شدند: در هر run، verify، release-build و آزمون integration اندروید پاس شدند؛ مجموعاً هر 6 check مربوط به PR موفق است. این نتیجه اجرای CI را تأیید می‌کند، اما تست روی گوشی مالک را جایگزین نمی‌کند. اجرای محلی Gradle همچنان به‌دلیل نبود SDK در Sandbox ممکن نیست و hash/build ref APK نصب‌شده همچنان برای تطبیق با گوشی لازم است.


## به‌روزرسانی نهایی CI برای گزارش‌های commit `f462a9f9c2ebedd3f9e941aa2ef026676fcf765e`

این commit فقط دو گزارش را تغییر داد و کد موتور را دست نزد. run push شمارهٔ `50352152891` هر سه check را پاس کرد. در run PR شمارهٔ `50352161714`، `verify` و `release-build` موفق بودند اما آزمون Android دستگاه ناموفق شد؛ اجرای `DeviceTest` با «Process crashed» متوقف شد. تلاش مجدد فقط برای job ناموفق نیز همین شکست را بازتولید کرد؛ خروجی پاک‌سازی‌شدهٔ retry جزئیات signal/module را نداشت، در حالی که لاگ تلاش اولیه signal 11 در `libam-go.so` را نشان می‌داد. بنابراین commit کد `e739a3d` همچنان دو run کاملاً سبز دارد (هر 6 check)، ولی PR در head گزارش‌محور فعلی یک check ناموفق دارد. این خطای Android integration از تغییر گزارش‌ها ناشی نشده است. PR #2 باز و Draft می‌ماند؛ merge، release یا publish انجام نشده است.

این نتیجه وضعیت زمان head `f462a9f` را توصیف می‌کند؛ وضعیت head بعدی در بخش زیر آمده است.


## نتیجهٔ CI برای commit گزارش‌ها `554a2395ccce1f4ad547cb06f196f2f069d2b323`

run push `50353752731` و run PR `50353760152` برای این commit هرکدام هر سه job را پاس کردند؛ همان head شش check سبز از شش داشت. DeviceTest crash گزارش‌محور قبلی در اجرای بعدی تکرار نشد؛ علت آن crash قبلی از شواهد فعلی مشخص نشده است. این commit فقط گزارش‌ها را تغییر داده و هیچ تغییر کدی پس از commit موتور `e739a3d` ندارد.


## CI result for report-only head `7aae2349e9f7b05ea5c7082ecaac60efd5753f1c`

Push run `50354964151` passed `verify` and `release-build` but its Android `DeviceTest` failed with process crash, signal 11 in `libam-go.so`. PR run `50354970884` passed all three jobs, so the PR workflow itself is 6/6 green. The discrepancy between push and PR emulator runs is unresolved; the native crash has appeared in some CI runs but not others. This head changes only the two reports; engine code is unchanged from `e739a3d`, which passed both full CI workflows. PR #2 remains OPEN and Draft.

## Follow-up: device traceroute, globe labels, GeoIP and Windows comparison — 2026-12-18

- **برچسب کره «12»:** بازبینی تازهٔ شاخهٔ integration در commit `810c14be3cfb57780dc238d1835deff0b92a007c` نشان می‌دهد `TraceGlobe` نقاط واقع‌شده را با کلیدهای گرد‌شدهٔ مختصات (`round(lat*20)`, `round(lon*20)`) خوشه‌بندی می‌کند و برچسب هر خوشه را با `·` از شمارهٔ hopها می‌سازد؛ تک‌عضوی همچنان فقط «12» نشان می‌دهد. تست `TraceUiTest.sameCentroidHopsClusterWithoutMovingCoordinates` خوشه‌شدن hopهای 12/13 و حفظ مختصات اصلی را می‌آزماید. شاخهٔ Muse-only در `b9eaa9ccbbdae85a9caaf891e498ebd48907ba91` هنوز label جداگانهٔ هر hop را نشان می‌دهد. اسکرین‌شات فقط «12» دارد و `·13` دیده نمی‌شود؛ چون SHA/build APK نصب‌شده معلوم نیست و خوشهٔ تک‌عضوی در نسخهٔ جدید هم «12» نمایش می‌دهد، نمی‌توان تصویر را به نسخهٔ قدیم یا جدید نسبت داد. تفسیر برچسب تا دریافت شناسهٔ build/APK حل‌نشده می‌ماند. شاخهٔ integration در PR #4 باز و Draft است و 6/6 check موفق دارد: https://github.com/hamidnz2/voidly-smart-vpn/pull/4 .
- **Repeated positions:** integration `TraceGeo.locate` maps an address to its country and the country’s offline centroid (`TraceGeo.kt`, lines 46–53); same-country hops therefore intentionally receive identical coordinates and overlap. These are approximate country positions, not actual router coordinates. No offsets or synthetic coordinates were added. The screenshot lacks per-hop coordinates and the installed APK SHA/build reference, so actual runtime coordinates and the exact screenshot build cannot be compared yet.
- **Hop/order/RTT and completion:** `LocalTracerouteEngine` probes TTL 1 through `maxHops`, records one hop per probe in order, and includes silent hops with null address/RTT. Answered-hop RTT is elapsed monotonic time from probe send to reply. Native code marks a destination response only for the matching target’s expected ICMP port-unreachable reply (IPv4 type 3/code 3; IPv6 type 1/code 4); max-hop exhaustion returns `UNCONFIRMED` with a copy of every recorded hop. `UNCONFIRMED` is inconclusive, not success. No concrete Cue-engine routing, RTT, order, or false-success defect was found. Local Direct/VPN use the already documented network selection and fail-closed checks; no public fallback was found.
- **Origin:** the local engine starts with TTL 1; it does not emit a synthetic hop 0 or claim the device’s local interface as a route hop. The first responder is hop 1. Remote Globalping measurements have a separate hop 0 representing the probe location. Windows local trace also starts at TTL 1; Windows Remote adds a probe-origin row.
- **Incremental delivery:** Android local `TraceEngine` emissions are cumulative `Flow` snapshots, and the integration controller collects each snapshot. Remote is different: `RemoteTraceroute.measure()` polls until the provider reports `finished`, then returns one complete `TraceMeasurement`; the integration controller assigns that result once. The official [Globalping API guidance](https://globalping.io/docs/api.globalping.io) supports an `inProgressUpdates=true` option for partial results, but the current Android request does not set it and its UI callback is suspend-and-return. An additive motor-side Flow can preserve the existing method, but it will not show progressive hops until the UI controller collects it. No Cue-only change was made; coordinate a consumer contract with Muse/ChatGPT first. Windows Remote similarly waits for `finished` and then plays its rows back locally.
- **Windows comparison (read-only):** Windows Direct uses IPv4 ICMP Echo/Ping toward the selected saved endpoint over the default route; Windows VPN uses `IcmpSendEcho2Ex`, the active Voidly adapter’s IPv4 source, target `1.1.1.1`, TTL 1–30, and roughly 1.1 s per probe. RTT is measured with `Stopwatch`; timeout hops have no RTT; success is reported from `IPStatus.Success`. Windows Remote uses consent-based Globalping IPv4 and averages provider RTT samples. Windows GeoIP uses an IPv4 city-level database; Android’s current integration uses IPv4/IPv6 country centroids, so positions are coarser. No Windows source or asset was copied or changed.
- **Validation/coordination:** no new regression test or source fix was justified. Existing focused parser/privacy regressions were previously 6/6 on unchanged engine code. For report-only head `c736cc2e321b0a2febaefe9b5484d2163b920266`, PR run `50369722523` passed verify, release-build, and device; push run `50369717550` passed verify and release-build but its emulator integration job failed after boot/install when `com.voidlysmart.DeviceTest` reported “Process crashed.” The sanitized job log did not provide a class or signal detail, so the cause remains unknown; overall PR checks are 5 successful / 1 failing. `git diff --check` is clean. PR #2 remains OPEN and Draft. Runtime attribution still needs the installed APK SHA-256 or CI/build reference and, to compare GeoIP to rendering, that run’s per-hop index, answered/silent state, RTT and location coordinates (no raw IPs or endpoints are needed).


## Windows `init` parity audit — 2026-12-18

- Created the eight-area feature table in `docs/coordination/TRACEROUTE_WINDOWS_PARITY.md`, based on fresh read-only source review of Windows `init` commit `679c699dcb02070debdbdffb1e7b9cf41dd3d793`, Cue engine `beb41aea8394d879d1123931129ed6695b657ed8`, Android integration `810c14be3cfb57780dc238d1835deff0b92a007c`, and Muse UI `b9eaa9ccbbdae85a9caaf891e498ebd48907ba91`. The document separates source evidence from runtime validation and assigns follow-up owners.
- **Cue engine:** local Direct/VPN route intent, actual responder/RTT collection, ordered hops and `REACHED`/`UNCONFIRMED` semantics match Windows at the contract level. Android's UDP + kernel ICMP error-queue transport is the documented no-root platform adaptation to Windows ICMP Echo. The guarded Direct bypass is already owner-approved; no local-engine code change is supported by this source comparison. The uncovered engine/API capability is Remote `#ID` replay and blank-target VPN-exit targeting; blank-target support needs an agreed exit-IP source and consent-preserving contract, so coordinate the additive API through PR #2 and PR #4 before implementation.
- **ChatGPT / integration:** active integration still maps IPs to coarse country centroids, although the Cue engine has a reader for city-level records. The existing owner decision allows optional on-demand offline DB-IP City Lite only with license, attribution, integrity, version, size and source checks; no default bundling, IP upload or invented coordinates. Integration commit `810c14b` already has camera fit and clustering.
- **Muse / UI:** Muse branch `b9eaa9c` lacks automatic route fit and selectable waypoint detail cards, and has visual/animation differences from Windows. The table lists route/origin, cable/gap, colors/markers, head/trail, hop detail privacy/time formatting, and map controls. These are UI-owned; do not edit Muse's UI/map branch. Use Issue #1 and PR #4 for the coordination requests; PR #2 remains the engine report channel.
- No runtime/device or installed-APK attribution was performed. Existing source evidence does not establish that the supplied phone screenshot came from any listed commit. Owner validation still needs the installed APK SHA/build reference and a real-device Direct/VPN/Remote run; CI alone is not final acceptance.


## وضعیت آغاز تکمیل Windows parity پیش از تغییر موتور — 2026-12-19

این بخش، ارزیابی اولیهٔ بالا را با جزئیات هشت‌محوره و تصمیم جدید مالک تکمیل می‌کند. جدول نهایی در `docs/coordination/TRACEROUTE_WINDOWS_PARITY.md` هر اختلاف را با مسیر/خط سورس، علت، وضعیت، مسئول، دستهٔ ۱/۲/۳ و معیار پذیرش ثبت می‌کند. Direct bypass محدود و guardهای VPN/Lockdown بدون تغییر می‌مانند.

- **دسته‌ها:** ۱) اختلاف عمدی و تأییدشده: bypass محدود Direct و fail-closed؛ ۲) محدودیت فنی Android: UDP + ICMP error queue بدون root به‌جای Windows ICMP Echo؛ ۳) نقص نیازمند اصلاح: Remote replay/پاسخ، دقت GeoIP، metadata کیفیت مکان و تفاوت‌های globe/UI.
- **GeoIP:** Windows از DB-IP City Lite فقط برای IPv4 و مختصات تقریبی گرد‌شده به ۰٫۰۱ درجه استفاده می‌کند؛ `GeoIPv4.bin` در checkout ویندوز ۵۰٬۰۶۲٬۰۵۸ بایت است و مجوز CC BY 4.0 در `GeoIP-LICENSE.txt` ثبت شده. Android integration فعلی centroid کشور را برای IPv4 و IPv6 می‌دهد. Reader موجود در Cue، دادهٔ شهر را می‌خواند ولی active wiring ندارد. طبق تصمیم مالک، dataset فقط اختیاری/on-demand با license، attribution، integrity، version، size و source check؛ بدون bundle پیش‌فرض یا ارسال IP hop. هیچ مختصات GeoIP به‌عنوان موقعیت فیزیکی تأییدشده معرفی نشود؛ null یعنی نامشخص و مبدأ Globalping فقط گزارش probe است.
- **Remote:** Windows با `Health.cs:29-69,96-98` یک exit IP نگه می‌دارد؛ در Android sourceهای integration/engine هیچ exit-IP state پیدا نشد. بنابراین blank-target فقط وقتی به parity می‌رسد که integration یک IPv4 خروجی معتبر از منبع فعال VPN بدهد؛ lookup عمومی جدید یا fallback اضافه نمی‌شود. `RemoteTraceroute.kt:63-74` پاسخ hop را IPv4 اعتبارسنجی نمی‌کند و parity table این را به‌عنوان engine defect ثبت کرده است. Cue کار روی GET امن `#ID` replay و بررسی IPv4/نتیجه را ادامه می‌دهد؛ consent برای probe تازه باقی می‌ماند.
- **هماهنگی:** UI/نقشه از طریق Issue #1 و PR #4 به Muse و ChatGPT ارجاع می‌شود؛ PR #2 کانال گزارش و تغییرات موتور است. Muse منتظر عضویت گروهی نمی‌ماند و در branch/محیط خودش کار می‌کند. Cue UI/map یا شاخهٔ integration را تغییر نمی‌دهد.
- **وضعیت این لحظه:** جدول مستند و commit قبلی فقط اسناد را ثبت کرده؛ تغییر موتور در این تکمیل هنوز انجام و تست نشده است. APK نصب‌شده و شواهد run روی گوشی در دسترس نیست؛ پذیرش نهایی همچنان به build مشخص، اجرای Direct/VPN/Remote روی دستگاه و تأیید مالک نیاز دارد.

## وضعیت فعلی موتور، API، تست و هماهنگی — 2026-12-19

- **تغییر موتور:** commit `f714f8e0434041157931612c0f2a25f100e25444` روی `feature/cue-trace-engine`، ۱۳ فایل engine/API/test را تغییر می‌دهد. شامل timing policy با seam ساعت داخلی و default production ثابت، parser/native IPv4/IPv6 و terminal ICMP، timestamp واقعی، cumulative Remote `trace()/replay()` با GET-only replay، consent برای probe تازه، پاسخ سخت‌گیرانه، validation و plausibility جغرافیایی است. API عمومی حفظ شده؛ UI، map/globe، شاخهٔ main و شاخهٔ Muse تغییر نکرده‌اند.
- **نتیجهٔ build/test محلی:** `ANDROID_HOME=/workspace/.android-sdk ANDROID_SDK_ROOT=/workspace/.android-sdk ./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon --console=plain` موفق شد؛ XMLهای Gradle: ۱۸ فایل، ۸۶ تست، صفر failure، صفر error و صفر skipped؛ `assembleDebug` نیز موفق شد. standalone focused suite جداگانه ۲۴/۲۴ است و جایگزین Gradle نیست. `git diff --check` پاک بود. تست واقعی گوشی یا نصب APK انجام نشده؛ بنابراین رفتار runtime Direct/VPN/Remote روی دستگاه هنوز پذیرش نشده و hash/build APK نصب‌شده همچنان لازم است.
- **Integration وابسته به Muse:** PR #4 در head زنده `975bcec6c779dc01392df9de25a386babee732d1` هنوز Remote را با `measure()` نهایی می‌گیرد و target خالی را رد می‌کند؛ Cue به UI دست نزده است. PR #4 باید commit Cue را pin و `trace()/replay()` تجمعی را collect کند. blank VPN target فقط با exit IPv4 واقعی از session فعال VPN قابل پشتیبانی است. Merge قبلی `e739a3d` اصلاح IPv6 را در PR #4 دارد؛ commit جدید `f714f8e` هنوز باید از این شاخه به‌عنوان dependency مصرف شود.
- **CI discrepancy در PR #4:** روی head `975bcec`, pull-request run `50388864550` سه job verify/release-build/device را پاس کرد. push run `50388855900` هنگام دریافت `junit:junit:4.13.2` از Maven Central با HTTP 429 در verify متوقف شد؛ release-build موفق و device به‌علت verify skipped شد. در head قدیمی `26261ff`, run `50384698476` یک assertion رندر پروفایل در `CoreTest.kt:130` را شکست داد و push run هم‌SHA `50384687878` سبز بود؛ لاگ‌ها علت run اول را تعیین نمی‌کنند، پس علت را flaky یا Cue اعلام نمی‌کنیم. CI موفق runtime یا پذیرش مالک را ثابت نمی‌کند.
- **GitHub هماهنگی:** PR #2 و PR #4 باید OPEN و Draft باقی بمانند. PR #2 watcher فقط task صریح Cue را مجاز می‌داند و در این دور تست جدیدی درخواست نکرده؛ PR #4 watcher با token `VOIDLY-ACK-02-MUSE` صریحاً فقط برای Muse است. ACK تکراری یا ACK برای Muse ارسال نمی‌شود. نتیجهٔ تست/build و درخواست dependency در PRها با `[Cue]` ثبت می‌شود.
- **نسخهٔ ویندوز Voidly مرجع اصلی پیاده‌سازی Traceroute اندروید است.** تا تأیید مالک هیچ Merge به main، انتشار، publish یا tag انجام نمی‌شود.
