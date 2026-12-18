# قرارداد API رهگیری مسیر Voidly

## رابط محلی و مدل داده

موتور محلی یک Flow سرد ارائه می‌کند؛ هر collector اجرای مستقلی آغاز می‌کند:

```kotlin
LocalTracerouteEngine(context).trace(request: TraceRequest): Flow<TraceMeasurement>
```

ابتدا snapshot با `RUNNING` و فهرست خالی منتشر می‌شود؛ سپس بعد از هر probe یک snapshot تجمعی از hopهای مشاهده‌شده و در پایان نتیجهٔ terminal می‌آید. لیست هر snapshot مستقل است. مصرف‌کننده باید همهٔ emissionها را collect کند.

تعریف canonical مدل‌ها در `app/src/main/java/com/voidlysmart/TraceModels.kt` است. `TraceHop` علاوه بر index، آدرس پاسخ‌دهنده و RTT اندازه‌گیری‌شده، زمان مشاهده (`observedAtEpochMillis`)، کمینهٔ RTT نمونه‌های Remote و hostname گزارش‌شدهٔ Remote را نگه می‌دارد. `TraceLocation` کیفیت (`APPROXIMATE`, `REPORTED`, `VERIFIED`) و دانه‌بندی (`UNKNOWN`, `CITY`, `COUNTRY`, `PROBE`) دارد؛ `location=null` یعنی مکان معلوم نیست. هیچ مختصات ساختگی یا ادعای مکان واقعی روتر از GeoIP تولید نمی‌شود.

`TraceMeasurement` می‌تواند شناسهٔ Remote و ASN مبدأ probe را نگه دارد. این مقادیر و نیز IP، hostname، target، profile و مختصات نباید وارد لاگ تشخیصی شوند؛ لاگ فقط event/mode/status/error enum، شمارنده‌ها و duration را ثبت می‌کند.

## مقصد، hop و زمان‌بندی

درخواست محلی مقصد دلخواه نمی‌گیرد تا مصرف‌کننده نتواند مقصد خارج از قرارداد را به موتور تحمیل کند: `DIRECT` از endpoint پروفایل انتخاب‌شده استفاده می‌کند، `VPN` مقصد IPv4 ثابت `1.1.1.1` را از تونل فعال می‌گیرد، و `REMOTE` در موتور محلی با `INVALID_MODE` رد می‌شود.

`TraceRequestPolicy` سقف را ۳۰ hop می‌گذارد؛ تعداد hop معتبر ۱ تا ۳۰ و timeout معتبر هر hop برابر ۱۰۰ تا ۵۰۰۰ ms است. پیش‌فرض timeout برابر ۱۱۰۰ ms است تا با مرجع Windows `init` برابر باشد. Android timeout قابل‌تنظیم دارد، در حالی که Windows برای هر probe مقدار ثابت ۱۱۰۰ ms دارد؛ برای parity زمانی، caller باید پیش‌فرض را نگه دارد. پس از هر TTL، موتور فاصلهٔ شروع probeها را با `max(10 ms, 260 ms - elapsed)` تنظیم می‌کند. deadline کل حداکثر ۴۵ ثانیه است. پیاده‌سازی و سیاست خالص در `LocalTracerouteEngine.kt` و `TraceTimingPolicy.kt` قرار دارد.

هر hop محلی از TTL=1 شروع می‌شود. آدرس responder و RTT فقط در صورت دریافت پاسخ متناظر ثبت می‌شوند؛ hop بی‌پاسخ `address=null` و `rttMillis=null` دارد. RTT از زمان monotonic ارسال همان probe تا پاسخ متناظر محاسبه می‌شود. `observedAtEpochMillis` زمان ثبت مشاهده است، نه برآورد زمان مسیر.

Native reply header از kind، طول واقعی آدرس و بایت‌های responder تشکیل می‌شود: kind 0 یعنی TTL/hop-limit exceeded؛ kind 1 یعنی پاسخ مقصد؛ kind 2 یعنی terminal ICMP دیگر. طول آدرس IPv4 برابر 4 و IPv6 برابر 16 است (`trace_engine.c`, `TraceReplyParser.kt`). پاسخ تنها وقتی `REACHED` می‌شود که نوع/کد ICMP مقصد مطابق خانواده باشد و آدرس responder خود target باشد: IPv4 type 3/code 3 یا IPv6 type 1/code 4. Terminal ICMP غیرمقصد با responder و RTT واقعی hop را ثبت می‌کند، سپس `UNCONFIRMED` می‌دهد؛ این پاسخ به‌اشتباه موفقیت محسوب نمی‌شود. رسیدن به سقف TTL بدون پاسخ مقصد نیز `UNCONFIRMED` است. Timeout هر hop به‌تنهایی اجرا را متوقف نمی‌کند؛ خطای terminal، خطای واقعی موتور یا deadline آن را متوقف می‌کند.

| وضعیت | معنا |
|---|---|
| `RUNNING` | snapshot میانی اجرای فعال. |
| `REACHED` | پاسخ معتبر و هم‌خوان مقصد دریافت شده است. |
| `UNCONFIRMED` | مقصد اثبات نشده؛ سقف hopها تمام شده یا ICMP terminal غیرمقصد رسیده است. |
| `FAILED` | خطای شبکه/گزینه/مهلت؛ علت فقط با `TraceError` enum مشخص می‌شود. |
| `CANCELLED` | وضعیت مصرف‌کننده/UI هنگام لغو؛ Flow در لغو exception را به collector می‌دهد و الزاماً snapshot نهایی منتشر نمی‌کند. |

## Remote: probe با رضایت، replay فقط با GET

`RemoteTraceroute.trace(city, target, publicConsent): Flow<TraceMeasurement>` برای probe جدید رضایت صریح می‌خواهد؛ target باید IPv4 عمومی معتبر باشد. `replay(measurementId)` شناسه یا `#ID` را می‌پذیرد و فقط GET می‌فرستد، هرگز probe جدید POST نمی‌کند. `measure(...)` برای سازگاری، `trace(...).last()` را برمی‌گرداند؛ مصرف‌کننده‌ای که پیشرفت می‌خواهد باید `trace()` را collect کند.

Remote Flow ابتدا `RUNNING` می‌دهد، سپس سرویس Globalping را با GET poll می‌کند تا همان measurement با نوع `traceroute` به `finished` برسد. بعد از دریافت پاسخ کامل، مبدأ probe و hopهای تجمعی به ترتیب playback می‌شوند (پیش‌فرض ۱۸۰ ms بین ردیف‌ها) و در پایان وضعیت نهایی می‌آید. این playback تدریجیِ محلی است، نه stream زندهٔ hopها از provider. سقف Remote برابر ۴۰ ردیف hop به‌اضافهٔ origin index 0 است.

ورودی و پاسخ به‌صورت fail-closed بررسی می‌شوند: ID با `[A-Za-z0-9_-]{8,64}`؛ نوع measurement و ID پاسخ؛ stateهای فقط `in-progress` یا `finished`; target پاسخ به‌صورت IPv4 عمومی و تطبیق target برای probe جدید؛ timestamp قابل‌تبدیل؛ یک نتیجهٔ قابل‌استفاده؛ city مبدأ، latitude/longitude finite و در محدوده، ASN مثبت؛ status نتیجه `finished`؛ و حداکثر ۴۰ hop. آدرس hop فقط اگر IPv4 literal معتبر باشد پذیرفته می‌شود؛ پاسخ‌دهندهٔ نامعتبر/IPv6 به‌عنوان hop بی‌پاسخ با RTT/location خالی ثبت می‌شود. RTTهای finite و نامنفی به شکل میانگین و کمینه نگه داشته می‌شوند؛ مقدار نامعتبر حذف می‌شود. `REACHED` فقط وقتی آدرس یکی از hopها با target پاسخ برابر باشد، در غیر این صورت `UNCONFIRMED` است.

Origin Globalping یک hop جداگانه با index 0 و provenance برابر `REPORTED/PROBE` است، نه مبدأ محلی کاربر و نه یک router hop. هیچ منبع واقعی و تأییدشدهٔ exit IPv4 از integration فعلی برای target خالی VPN پیدا نشده؛ تا زمان تحویل آن منبع، blank-target پشتیبانی نمی‌شود و lookup عمومی برای کشف IP خروجی اضافه نمی‌شود. Probe تازه همچنان پشت رضایت صریح باقی می‌ماند.

سیاست مکان Remote در `TraceGeoPlausibility.kt` از کمینهٔ RTT برای حذف GeoIP دور از probe استفاده می‌کند: حد فاصله `minRTT × 150 + 200 km`. اگر dataset شهری مجاز به‌صورت offline به موتور داده نشود، GeoIP شهری null می‌ماند. hostname با الگوی GTT Amsterdam فقط یک rDNS hint تقریبی می‌دهد؛ `1.1.1.1` مکان نمی‌گیرد. Reader قالب Windows در `TraceGeoIndex.kt` صرفاً parser است: DB-IP دانلود یا به APK bundle نشده و IP hop به سرویس مکانی upload نمی‌شود. هر dataset آینده فقط با مجوز و attribution، بررسی integrity/version/size/source و دانلود اختیاری/on-demand قابل افزودن است.

## شبکه، DNS و حریم تونل

موتور محلی probeهای UDP با TTL/hop-limit می‌فرستد و پاسخ ICMP را از error queue کرنل (`IP_RECVERR`/`IPV6_RECVERR`) می‌خواند؛ root یا raw socket لازم نیست. Windows از ICMP Echo استفاده می‌کند؛ این تفاوت transport، adaptation پلتفرمی Android بدون root است. معیار parity پاسخ واقعی، ترتیب hop و وضعیت مقصد است، نه یکسان بودن packet type.

- `VPN`: مقصد فقط `1.1.1.1` است و network/session باید متعلق به session زندهٔ Voidly و engine منتخب باشد. از `protect()` در VPN یا Remote استفاده نمی‌شود.
- `DIRECT`: مقصد endpoint پروفایل منتخب است. اگر VPN خود Voidly فعال باشد، socket اختصاصی Direct فقط با owner و Lockdown guard مجاز از VPN خارج می‌شود. API 24–28 هنگام VPN فعال fail-closed است چون مالکیت/Lockdown را نمی‌توان به‌طور امن تأیید کرد؛ VPN نامرتبط و Lockdown bypass نمی‌شوند.
- انتخاب Network، route، DNS و socket به همان Network مقیدند. DNS برای IP literal حذف می‌شود؛ نام endpoint با `Network.getAllByName()` روی worker محدود در API 24–28 یا `DnsResolver` شبکه‌محور و `CancellationSignal` از API 29 به بعد resolve می‌شود. مهلت DNS پنج ثانیه است؛ fallback به default/public DNS وجود ندارد. پاسخ پس از cancel/timeout/network-change کنار گذاشته می‌شود.
- Network، route و Session پیش از بازکردن socket و پیش از هر probe دوباره اعتبارسنجی می‌شوند. تغییر Network، split-tunnel ناسازگار، ازدست‌رفتن route، Lockdown یا ناسازگاری owner باعث توقف fail-closed می‌شود؛ مهاجرت خودکار به شبکهٔ دیگری وجود ندارد.
- UI مطابق تصمیم ثبت‌شده ابتدا state محلی را `CANCELLED` می‌کند و سپس collector را لغو می‌کند. API 29+ DNS قابل cancel است؛ در API 24–28 فراخوانی مسدودکنندهٔ سیستم ممکن است تا پایان طبیعی در worker محدود ادامه یابد، ولی پاسخ دیررس مصرف نمی‌شود.

`minSdk` برابر 24 باقی می‌ماند. این guardها از روی سورس بازبینی شده‌اند؛ آزمون standalone به‌تنهایی رفتار واقعی Android، VPN engine، split tunneling یا device network را اثبات نمی‌کند.

## مالکیت و آزمون

Cue مالک engine/native/network safety/API و regression tests روی `feature/cue-trace-engine` است. Muse مالک UI/globe/Flow consumer و visualization است؛ ChatGPT هماهنگ‌کنندهٔ integration. تغییرات API باید قبل از ادغام در integration به Cue و مصرف‌کننده pin شوند. Windows `init` مرجع زمان‌بندی و Remote behavior است. پذیرش نهایی نیاز به build مشخص، آزمون واقعی Direct/VPN/Remote و تأیید مالک دارد؛ CI به‌تنهایی کافی نیست.
