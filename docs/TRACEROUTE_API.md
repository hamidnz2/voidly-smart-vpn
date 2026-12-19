# قرارداد API رهگیری مسیر محلی Voidly

## رابط مصرف‌کننده

موتور محلی یک Flow سرد ارائه می‌کند؛ رهگیری فقط هنگام collect شروع می‌شود و هر collect اجرای مستقلی می‌سازد:

```kotlin
LocalTracerouteEngine(context).trace(request: TraceRequest): Flow<TraceMeasurement>
```

Flow یک snapshot آغازین با `RUNNING` و فهرست خالی می‌فرستد، پس از هر hop یک snapshot تجمعی تازه از تمام hopهای دیده‌شده می‌دهد و در پایان یک snapshot نهایی با `REACHED`، `UNCONFIRMED` یا `FAILED` می‌فرستد. لیست هر snapshot کپی شده است و نباید برای تغییر موتور نگه داشته شود.

## مدل‌های مشترک

تعریف مرجع این مدل‌ها در `app/src/main/java/com/voidlysmart/TraceModels.kt` است:

```kotlin
enum class TraceMode { DIRECT, VPN, REMOTE }
enum class TraceAddressFamily { ANY, IPV4, IPV6 }

data class TraceRequest(
    val mode: TraceMode,
    val maxHops: Int = 30,
    val timeoutPerHopMillis: Int = 1_200,
    val addressFamily: TraceAddressFamily = TraceAddressFamily.ANY
)

data class TraceLocation(
    val city: String,
    val latitude: Double,
    val longitude: Double
)

data class TraceHop(
    val index: Int,
    val address: String?,
    val rttMillis: Double?,
    val location: TraceLocation? = null
)

enum class TraceStatus { RUNNING, REACHED, UNCONFIRMED, CANCELLED, FAILED }
enum class TraceTunnelEngine { WIREGUARD, AMNEZIAWG }

enum class TraceError {
    NO_NETWORK, NO_VPN, NO_SERVER, TARGET_NOT_ROUTED, DNS_FAILURE, SOCKET_UNAVAILABLE,
    NETWORK_CHANGED, NETWORK_ERROR, INVALID_MODE, INVALID_TARGET, INVALID_OPTIONS, TIMEOUT
}

data class TraceMeasurement(
    val mode: TraceMode,
    val target: String,
    val hops: List<TraceHop> = emptyList(),
    val status: TraceStatus = TraceStatus.RUNNING,
    val remoteOrigin: String? = null,
    val tunnelEngine: TraceTunnelEngine? = null,
    val error: TraceError? = null
)
```

`TraceLocation` اختیاری است و طول/عرض جغرافیایی آن باید داخل محدودهٔ معتبر باشد. موتور محلی فقط آدرس و RTT اندازه‌گیری‌شده را گزارش می‌کند و برای hopها مختصات حدس نمی‌زند؛ enrichment اختیاری با دیتابیس آفلاین مجاز بر عهدهٔ UI است و برای IP خصوصی یا ناشناخته، `location` باید خالی بماند. `remoteOrigin` فقط مختصات probe راه‌دور است، نه یک hop در مسیر. `tunnelEngine` برای snapshotهای رهگیری داخل VPN می‌تواند `WIREGUARD` یا `AMNEZIAWG` باشد.

درخواست محلی مقصد دلخواه نمی‌گیرد تا UI نتواند مقصد ناخواسته‌ای را به موتور تحمیل کند. `DIRECT`، host مربوط به endpoint پروفایل VPN انتخاب‌شده را می‌گیرد. `VPN` مقصد ثابت IPv4 برابر `1.1.1.1` را می‌گیرد. `REMOTE` متعلق به `RemoteTraceroute` است و در `LocalTracerouteEngine` با `INVALID_MODE` رد می‌شود.

`maxHops` باید ۱ تا ۴۰ و `timeoutPerHopMillis` باید ۱۰۰ تا ۵۰۰۰ باشد. پیش‌فرض‌ها ۳۰ hop و ۱۲۰۰ ms هستند؛ بودجهٔ کل اجرا حداکثر ۱۲۰ ثانیه است. در `ANY` آدرس‌های DNS به ترتیب resolver بررسی می‌شوند و اولین آدرسی انتخاب می‌شود که خانواده‌اش پذیرفته باشد و route واقعی در شبکهٔ انتخاب‌شده داشته باشد. `DIRECT` از IPv4 یا IPv6 پشتیبانی می‌کند. مقصد `VPN`، یعنی `1.1.1.1`، IPv4 است؛ درخواست `IPV6` برای این مقصد با `INVALID_OPTIONS` رد می‌شود.

## شبکه، DNS و حریم تونل

موتور UDP probe می‌فرستد و برای هر hop مقدار TTL در IPv4 یا hop-limit در IPv6 را تغییر می‌دهد. پاسخ‌های ICMP را از error queue کرنل با `IP_RECVERR` و `IPV6_RECVERR` می‌خواند؛ raw socket و root لازم نیست.

- در `VPN`، علاوه بر `TRANSPORT_VPN`، همان نمونهٔ زنده و غیرمتوقف‌شوندهٔ `TunnelService` و نشست متصل با موتور تونلِ منطبق الزامی است. از API 30 به بعد، `NetworkCapabilities.getOwnerUid()` نیز باید UID همین برنامه را برگرداند؛ در API 24–29 Android این شناسهٔ عمومی را ارائه نمی‌کند، پس بررسی به نمونهٔ فعال سرویس و `Session.Connected` با موتور منطبق محدود است و هیچ permission تازه‌ای درخواست نمی‌شود. این مسیر هیچ‌وقت `VpnService.protect()` را فراخوانی نمی‌کند.
- در `DIRECT`، مقصد endpoint پروفایل انتخاب‌شده است. اگر VPN خود برنامه فعال باشد، موتور یک شبکهٔ فیزیکیِ غیر-VPN را انتخاب می‌کند و فقط در همین مسیرِ مستقیم، socket را با `protect()` از تونل خارج می‌کند. از API 30 به بعد، مالک UID شبکه باید دقیقاً UID برنامه باشد؛ از API 29، نشست همین `VpnService` باید متصل باشد و `isLockdownEnabled()` باید `false` گزارش کند. APIهای 24–28 نمی‌توانند مالک VPN و وضعیت Lockdown را به‌طور امن تأیید کنند، پس `DIRECT` با VPN فعال در این نسخه‌ها fail-closed می‌شود. VPN سیستمی/نامرتبط و Lockdown هرگز bypass نمی‌شوند.
- `onRevoke()` و درخواست توقف، وضعیت `stopping` را فوراً ثبت می‌کنند؛ همهٔ مسیرهای teardown نیز پیش از بستن native tunnel، پرچم مستقل `tearingDown` را ثبت می‌کنند. قبل از هر ارسال، Network/route و Session دوباره سنجیده می‌شوند؛ یک قفل اختصاصی هر اجرا، این سنجش و ارسال را با علامت‌گذاری callback تغییر شبکه سری می‌کند. حالت `DIRECT` با VPN فعال علاوه بر آن، ارسال را با همان قفل lifecycle سرویس سری می‌کند؛ `protectTraceSocket()` نیز مالکیت و وضعیت سرویس را در همین قفل می‌سنجد. اگر callback تغییر شبکه یا توقف سرویس زودتر علامت بزند، probe رد می‌شود؛ اگر ارسال از قبل وارد بخش اتمی شده باشد، کامل می‌شود پیش از ثبت تغییر، و اجرای بعدی متوقف می‌شود.
- اگر endpoint یک IP عددی IPv4 یا IPv6 باشد، مرحلهٔ DNS حذف می‌شود. نام endpoint روی همان شبکهٔ انتخاب‌شده resolve می‌شود، نه با resolver پیش‌فرض پردازش: API 29+ از `DnsResolver` با `Network` صریح و `CancellationSignal` استفاده می‌کند؛ API 24–28 از `Network.getAllByName()` روی worker محدود و جدا استفاده می‌کنند. مهلت DNS پنج ثانیه است؛ DNS و probe از شبکه‌های متفاوت استفاده نمی‌کنند و fallback به شبکهٔ پیش‌فرض یا DNS عمومی ندارند.
- routeهای همان شبکه پیش از ارسال بررسی می‌شوند؛ route با prefix اختصاصی‌تر ملاک است. از API 33 به بعد نوع route نیز بررسی می‌شود تا route غیر-unicast مقصد را مجاز نکند.
- اگر bind، DNS، انتخاب شبکه یا route امن ممکن نباشد، اجرا fail-closed می‌شود. fallback به شبکهٔ پیش‌فرض یا retry روی شبکهٔ دیگری وجود ندارد.
- اگر برنامه از VPN با تنظیم split-tunnel مستثنا شده باشد، رهگیری `VPN` وقتی شبکهٔ فعال/route مقصد VPN قابل استفاده نباشد رد می‌شود. مقصدی که route متناظر روی VPN ندارد، پیش از فرستادن probe رد می‌شود.

در تغییر شبکه، تغییر Network پیش‌فرض Android، از دست‌رفتن شبکهٔ انتخاب‌شده، حذف route لازم یا ناسازگاری نشست VPN، نتیجه با `FAILED` و `NETWORK_CHANGED` پایان می‌گیرد. موتور خودکار از Wi‑Fi به Mobile Data یا از یک Network به دیگری مهاجرت نمی‌کند. اگر Android همان Network VPN را هنگام تغییر شبکهٔ زیرین زنده نگه دارد و Network پیش‌فرض عوض نشود، probe همچنان به همان VPN Network مقید می‌ماند؛ با ازبین‌رفتن آن Network، رهگیری متوقف می‌شود.

## hopها، وضعیت نهایی و خطاها

شمارهٔ hop محلی از ۱ شروع می‌شود. `address` فقط آدرس واقعیِ دریافت‌شده از ICMP و `rttMillis` فقط مدت monotonic همان probe تا پاسخ متناظر است. برای probe بی‌پاسخ هر دو `null` هستند؛ موتور نه آدرس، RTT و نه مختصات ساختگی تولید می‌کند. Timeout یک hop یک hop خالی ثبت می‌کند و تا رسیدن به `maxHops` ادامه می‌دهد.

- `RUNNING`: اجرا در جریان است؛ snapshot میانی است.
- `REACHED`: پاسخ ICMP port-unreachable متناظر از خود مقصد دریافت شده است (IPv4 type 3/code 3 یا IPv6 type 1/code 4).
- `UNCONFIRMED`: سقف hopها تمام شده، اما رسیدن به مقصد اثبات نشده است. این نتیجه شکست قطعی اتصال نیست.
- `FAILED`: اجرا به‌علت خطا یا پایان بودجهٔ کل متوقف شده؛ جزئیات در `measurement.error` است.
- `CANCELLED`: state محلی UI است؛ موتور هنگام لغو Flow snapshot نهایی `CANCELLED` منتشر نمی‌کند.

نگاشت `TraceError` در موتور فعلی:

| خطا | معنی |
|---|---|
| `NO_NETWORK` | شبکهٔ مناسب برای حالت درخواستی پیدا نشد. |
| `NO_VPN` | نشست Voidly متصل یا شبکهٔ فعال VPN نیست. |
| `NO_SERVER` | پروفایل/endpoint منتخب در دسترس نیست. |
| `TARGET_NOT_ROUTED` | شبکهٔ انتخاب‌شده route قابل استفاده برای مقصد ندارد. |
| `DNS_FAILURE` | نام endpoint روی همان Network resolve نشد یا خانوادهٔ لازم وجود نداشت. |
| `SOCKET_UNAVAILABLE` | ایجاد یا bind کردن native socket ممکن نبود. |
| `NETWORK_CHANGED` | Network، route یا نشست تونل حین اجرا تغییر کرد. |
| `NETWORK_ERROR` | ارسال probe یا خواندن خطای شبکه شکست خورد. |
| `INVALID_MODE` | `REMOTE` به موتور محلی داده شد. |
| `INVALID_OPTIONS` | محدودیت گزینه‌ها نقض شد؛ از جمله IPv6 برای مقصد ثابت VPN. |
| `TIMEOUT` | مهلت DNS پنج‌ثانیه‌ای یا بودجهٔ کل اجرای traceroute تمام شد. |
| `INVALID_TARGET` | رزرو شده برای اعتبارسنجی مقصد؛ مسیر فعلی endpoint را از پروفایل می‌گیرد و این خطا را emit نمی‌کند. |

لغو Flow به‌صورت `CancellationException` به مصرف‌کننده می‌رسد. UI باید پیش از لغو collector `Job`، state محلی را `CANCELLED` کند و نباید منتظر snapshot نهایی از همان Flow بماند. لغو Job به resolver API 29+ سیگنال cancellation می‌دهد؛ در API 24–28 worker DNS interrupt می‌شود و خود Flow فوراً برمی‌گردد، اما فراخوانی مسدودکنندهٔ سیستم ممکن است در پس‌زمینه تا پایان طبیعی ادامه یابد. چون فقط یک worker DNS با صف صفر وجود دارد، چنین فراخوانی‌هایی worker یا کارهای منتظر را انباشته نمی‌کنند. پاسخ دیررس DNS پس از لغو، timeout یا تغییر Network پذیرفته یا مصرف نمی‌شود. بلوک `finally` فایل‌دسکریپتور native را می‌بندد و `NetworkCallback` را unregister می‌کند. انتظار native در هر نوبت حداکثر ۱۰۰ ms است تا coroutine لغو را زود بررسی کند.

## سازگاری Android و محدودیت‌ها

`minSdk` پروژه ۲۴ باقی می‌ماند؛ کد با `compileSdk 36` ساخته می‌شود. `Network` و `Network.getAllByName()` پیش از API 24 موجودند. `DnsResolver` و `VpnService.isLockdownEnabled()` از API 29 در دسترس‌اند؛ `NetworkCapabilities.getOwnerUid()` از API 30 در دسترس است. `NetworkRequest.Builder.clearCapabilities()` فقط از API 30 است؛ از API 24 تا 29، همان سه capability پیش‌فرضِ builder (`NOT_RESTRICTED`، `TRUSTED` و `NOT_VPN`) جداگانه حذف می‌شوند تا callback بتواند Network VPN را هم ببیند. خواندن نوع route از API 33 به بعد guard شده است.

مراجع رسمی Android برای APIهای استفاده‌شده: [`DnsResolver`](https://developer.android.com/reference/android/net/DnsResolver)، [`NetworkCapabilities.getOwnerUid()`](https://developer.android.com/reference/android/net/NetworkCapabilities#getOwnerUid()) و [`VpnService.isLockdownEnabled()`](https://developer.android.com/reference/android/net/VpnService#isLockdownEnabled()).

تحویل ICMP error-queue بین کرنل‌ها و مسیرهای Android یکسان نیست. Firewall، peer VPN، اپراتور، روتر یا سازندهٔ دستگاه ممکن است ICMP را حذف کند یا socket option را نپذیرد. در آن حالت موتور hop بی‌پاسخ یا خطای واقعی socket/network گزارش می‌کند. موفقیت build و unit test به‌تنهایی رفتار واقعی را روی هر گوشی اثبات نمی‌کند؛ WireGuard، AmneziaWG، IPv4، IPv6، split-tunnel، قطع/تغییر شبکه و لغو باید روی دستگاه‌های مورد پشتیبانی آزموده شوند.

`RemoteTraceroute` مستقل از این موتور است؛ از Globalping استفاده می‌کند، به رضایت صریح برای اندازه‌گیری عمومی نیاز دارد و مسیر خود دستگاه را اندازه نمی‌گیرد.

## مالکیت فایل‌ها

- **UI / Muse:** صفحه‌های رهگیری، نقشه، visualization، localization و جمع‌آوری/نمایش Flow. از مدل‌های مشترک استفاده کند و موتور native/network را تغییر ندهد.
- **موتور / Cue:** `LocalTracerouteEngine.kt`، `TraceNative.kt`، `TraceModels.kt` با هماهنگی قبل از هر تغییر قرارداد، `TunnelService.kt` فقط برای شناسایی backend و محافظت socket در رهگیری مستقیم، `app/src/main/cpp/`، تنظیم native build در `app/build.gradle.kts` و این سند.
- **آزمون:** `app/src/test/java/com/voidlysmart/TraceRoutePolicyTest.kt`؛ UI/map فایل‌های متعلق به Muse هستند و در این تغییرات دست‌نخورده می‌مانند.
