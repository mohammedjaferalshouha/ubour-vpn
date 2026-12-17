<div align="center" dir="rtl">

<img src="assets/images/app_icon.png" width="128" height="128" alt="شعار عبور" />

# برنامج عبور (Ubour)
### المنظومة المتطورة لتجاوز الحجب وحظر الإعلانات والأنفاق المشفّرة لأندرويد وويندوز

[![أحدث إصدار](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?color=10B981&label=%D8%A7%D9%84%D8%A5%D8%B5%D8%AF%D8%A7%D8%B1%20%D8%A7%D9%84%D8%B1%D8%B3%D9%85%D9%8A&logo=github)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest)
[![الترخيص: MIT](https://img.shields.io/badge/الترخيص-MIT-emerald.svg)](LICENSE)
[![البناء والفحص الآلي](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/build_release.yml/badge.svg)](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/build_release.yml)
[![الفحص الأمني وحماية الأسرار](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/security_scan.yml/badge.svg)](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/security_scan.yml)
[![فحص كود كيو إل المتقدم](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/codeql.yml/badge.svg)](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/codeql.yml)
[![المنصة: أندرويد](https://img.shields.io/badge/المنصة-أندرويد%207.0%2B-blue.svg)](#android-app)
[![المنصة: ويندوز](https://img.shields.io/badge/المنصة-ويندوز%2010%20%2F%2011-0078D6.svg)](#windows-app)
[![الخصوصية: بدون سجلات](https://img.shields.io/badge/الخصوصية-محلية%20100%25%20بدون%20سجلات-success.svg)](#privacy-security)
[![الخريطة المعرفية](https://img.shields.io/badge/المعمارية-الخريطة%20المعرفية%20التفاعلية-8A2BE2.svg)](https://mohammedjaferalshouha.github.io/ubour-vpn/)

**[English (الإنجليزية)](README.md) | [العربية](README.ar.md)**

<br/>

### ⚡ أزرار التحميل المباشر الفوري (أحدث إصدار — بنقرة واحدة)

[![تحميل أحدث نسخة للأندرويد APK](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?style=for-the-badge&logo=android&logoColor=white&label=%D9%86%D8%B3%D8%AE%D8%A9%20%D8%A7%D9%84%D8%A3%D9%86%D8%AF%D8%B1%D9%88%D9%8A%D8%AF%20APK&color=3DDC84)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-VPN-Release.apk)
[![تحميل أحدث نسخة لويندوز 64 بت](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?style=for-the-badge&logo=windows&logoColor=white&label=%D9%88%D9%8A%D9%86%D8%AF%D9%88%D8%B2%2064%20%D8%A8%D8%AA%20x64&color=0078D6)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x64.zip)
[![تحميل أحدث نسخة لويندوز 32 بت](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?style=for-the-badge&logo=windows&logoColor=white&label=%D9%88%D9%8A%D9%86%D8%AF%D9%88%D8%B2%2032%20%D8%A8%D8%AA%20x86&color=5C2D91)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x86.zip)
[![استعراض الخريطة التفاعلية](https://img.shields.io/badge/الخريطة_التفاعلية-استكشاف_معمارية_المشروع-8A2BE2?style=for-the-badge&logo=diagram-next&logoColor=white)](https://mohammedjaferalshouha.github.io/ubour-vpn/)
[![أرشيف جميع الإصدارات](https://img.shields.io/badge/أرشيف_الإصدارات-كافة_النسخ_السابقة-orange?style=for-the-badge&logo=github&logoColor=white)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases)

</div>

---

## 📖 نبذة عن المشروع وكيف يعمل

**عبور (Ubour)** هو منظومة مفتوحة المصدر وعالية الأداء مخصصة لنظامي **أندرويد (Android)** و **ويندوز (Windows)** لتجاوز الحجب، وحظر الإعلانات محلياً، وتوفير أنفاق اتصال مشفّرة عند الحاجة.

على عكس تطبيقات VPN التقليدية التي تفرض تمرير كامل اتصالك عبر خوادم وسيطة بطيئة، يعمل **عبور** محلياً على جهازك بأوضاع مرنة تناسب طبيعة شبكتك:

- **تجاوز فحص الحزم العميق (DPI) محلياً**: تجزئة حزم TCP/TLS وتعديل أنماط المصافحة على مستوى الجهاز لتجاوز أنظمة الرقابة لدى مزودي الإنترنت دون خوادم وسيطة ودون فقدان السرعة.
- **درع محلي شامل لحظر الإعلانات والتتبع**: يدمج أكثر من ١٨٠,٠٠٠ قاعدة تصفية من **uBlock Origin** و **AdGuard** لحجب الإعلانات ومسارات التتبع على مستوى DNS قبل مغادرة الطلبات لجهازك.
- **أنفاق مشفّرة ذكية (Cloudflare WARP و VLESS Reality)**: عند الحاجة إلى نفق مشفّر كامل، يوفّر عبور نفق **Cloudflare WARP** بحماية إغلاق صارمة واستعادة تلقائية محمية من التسرب مع استثناء الشبكة المحلية، واختيار تلقائي للمنفذ الأسرع وعرض موقع الخادم وزمن الاستجابة، ودعم بروتوكولي MASQUE و WireGuard على ويندوز، بالإضافة إلى دعم خوادم **VLESS Reality** المخصصة عبر **Sing-box**.
- **استقلالية DNS والتكيف الذكي مع IPv6**: يعتمد على خوادم DNS قياسية ومحايدة مع إعادة محاولة UDP والانتقال التلقائي إلى TCP، وكشف تلقائي لتوفر IPv6 الفعلي على الشبكة لتفادي تعليق الاتصالات على الشبكات التي لا تدعمه.
- **السرعة الأصلية الكاملة**: الاستفادة من كامل سرعة خط الإنترنت الخاص بك في أوضاع التجاوز المباشر وحظر الإعلانات المحلي.

---

## 📸 لقطات شاشة للتطبيق

<div align="center">
<table>
  <tr>
    <td align="center" width="25%"><b>الواجهة الرئيسية (متصل)</b></td>
    <td align="center" width="25%"><b>النفق المقسم (المستثناة)</b></td>
    <td align="center" width="25%"><b>البحث في التطبيقات</b></td>
    <td align="center" width="25%"><b>الإعدادات والبطارية</b></td>
  </tr>
  <tr>
    <td><img src="assets/images/android_main.png" alt="الواجهة الرئيسية" width="100%" /></td>
    <td><img src="assets/images/android_split_tunnel.png" alt="النفق المقسم" width="100%" /></td>
    <td><img src="assets/images/android_all_apps.png" alt="البحث في التطبيقات" width="100%" /></td>
    <td><img src="assets/images/android_settings.png" alt="الإعدادات" width="100%" /></td>
  </tr>
</table>
</div>

---

## 🌟 المميزات بالتفصيل

<a id="android-app"></a>
### 📱 تطبيق الأندرويد (`apk+ublock`)

* **٤ أوضاع تشغيل رئيسية**:
  1. *تجاوز الحجب المباشر (سرعة 100%)*: اتصال مباشر عبر محرك **ByeDPI** المدمج (تجزئة حزم TCP، وتقسيم SNI، وحقن الحزم الوهمية) دون أي وسيط.
  2. *تجاوز الحجب المباشر + منع الإعلانات*: يجمع بين تجاوز الحجب المباشر ودرع تصفية الإعلانات والتتبع محلياً.
  3. *منع الإعلانات فقط*: وضع خفيف وموفر للبطارية يكتفي بتصفية الإعلانات محلياً دون تعديل مسار الحزم.
  4. *نفق كلاود فلير (Cloudflare WARP) + منع الإعلانات*: نفق مشفّر كامل مع حظر الإعلانات واستثناء عناوين الشبكة المحلية (لإبقاء الوصول متاحاً للراوتر والطابعات المحلية)، و**حماية إغلاق صارمة واستعادة تلقائية محمية من التسرب** توقف المحرّك مؤقتاً أثناء انقطاع الشبكة الفعلي ثم تستعيد الاتصال تلقائياً فور عودته، أو توقف الخدمة بأمان بعد مهلة ٤٥ ثانية مع إشعار وتنبيه منبثق داخل التطبيق.
* **⚡ الاتصال بالمنفذ الأسرع بنقرة واحدة وفاحص المنافذ الذكي**:
  * زر مخصص **للاتصال أو التبديل إلى المنفذ الأسرع** يفحص عينة متنوعة من منافذ WARP وينتقل تلقائياً إلى الأسرع عند توفره.
  * فاحص منافذ تفاعلي يدعم الفحص الكامل في الخلفية، وفحص كل منفذ على حدة، وقياس سرعة التنزيل الفعلية لكل منفذ، وحفظ نتائج الفحص مرتبة حسب السرعة والاستجابة، مع كشف وعرض موقع خادم كلاود فلير (الدولة والمدينة).
  * عرض المنفذ المتصل حالياً وموقع الخادم وزمن الاستجابة مباشرة في الواجهة الرئيسية، مع ذاكرة منفذ مستقلة لكل نوع شبكة (Wi-Fi / بيانات الجوال / Ethernet).
  * **إشعار فوري عند انقطاع نفق WARP** يتضمن زر **إعادة الاتصال** المباشر.
* **خادم DNS محلي متين وتكيف ذكي مع IPv6**:
  * أكثر من ١٨٠,٠٠٠ قاعدة نشطة من uBlock Origin و AdGuard.
  * خادم `DnsFilterServer` مطوّر يدعم إعادة محاولة UDP والانتقال التلقائي إلى TCP، ومعالجة ذكية لاستعلامات `AAAA` (IPv6) عند عدم توفر اتصال IPv6 عالمي فعلي.
  * كشف تلقائي لعناوين IPv6 العالمية ومساراتها (`VpnIpv6Helper`) لتمرير مسارات IPv6 المزدوجة (`2000::/3`) ديناميكياً عبر واجهة TUN عند توفرها، مع توجيه الشبكات المحلية مباشرةً ومنع تسرب منفذ `853` (DoT) لتفادي تعليق التصفح.
* **استقرار العمل في الخلفية وتنبيه استثناء البطارية**:
  * إدارة أقفال الطاقة ومراقبة حالة الشاشة والشبكة للحفاظ على استمرارية الاتصال عند إطفاء الشاشة.
  * نافذة وإشعار ذكي لطلب استثناء التطبيق من تحسين البطارية (`BatteryPromptReceiver`) بخيارات **موافقة** و**تجاهل** و**عدم الإظهار مرة أخرى**، مع مؤشر مباشر لحالة الاستثناء.
* **النفق المقسم (Split Tunneling) مع التبويبات والبحث الفوري**:
  * استثناء التطبيقات الحساسة (مثل التطبيقات البنكية وتطبيق سند) لتتصل بالإنترنت مباشرة خارج النفق.
  * تبويبان منفصلان: **جميع التطبيقات** و**المستثناة فقط** مع بحث فوري يدعم العربية والإنجليزية واسم الحزمة.
* **دعم VLESS Reality وسجل التشخيص المحلي وخوادم DNS مستقلة**:
  * محرك **Sing-box** مدمج (الإصدار `1.14.9`) لدعم روابط خوادم `vless://` Reality المخصصة.
  * عارض **سجل تشخيصي محلي** مدمج داخل الإعدادات (`DiagnosticLogManager`) ينظف رموز الألوان الأولية ويختصر الأخطاء المكررة ويخفي المفاتيح والرموز الحساسة تلقائياً، مع أزرار نسخ وحفظ ومشاركة عند الطلب.
  * التبديل السهل بين خوادم DNS المحايدة: Google DNS (`8.8.8.8`) و Quad9 و AdGuard DNS و Cloudflare DNS.
* **مركز التحديثات وواجهة Material 3 حديثة**:
  * فحص حي ومباشر لإصدارات المحركات الرسمية (`sing-box` و `ByeDPI` وإصدار التطبيق) وتحديث قواعد الإعلانات بضغطة زر.
  * واجهة Material 3 تدعم الوضع الفاتح والداكن (`values-night`) واللغتين العربية (RTL) والإنجليزية مع عزل سليم لعناوين المنافذ والروابط.
* **توقيع رقمي رسمي محمي واختبارات آلية**:
  * توقيع رسمي ثابت بمخططات V1/V2/V3/V4 عبر أسرار GitHub Actions المشفّرة لضمان قبول التحديثات فوق الإصدارات الرسمية السابقة دون تسريب مفتاح التوقيع.
  * موثّق بـ ٥٣ اختبار وحدات أندرويد ناجح وفحص Android Lint عبر مسارات العمل الآلية.

<a id="windows-app"></a>
### 💻 تطبيق الكمبيوتر لويندوز (`windows/src/Ubour`)

* **٤ أوضاع تشغيل متكاملة**:
  1. *فك الحجب فقط (GoodbyeDPI)*: تجاوز الحجب المباشر على مستوى النظام عبر **WinDivert** مع اختيار مستوى قوة التجاوز (`Stable` / `Medium` / `Aggressive`) بأقصى سرعة أصلية.
  2. *فك الحجب + مانع الإعلانات*: يجمع بين تجاوز الحجب المباشر وتصفية الإعلانات ومسارات التتبع محلياً عبر DNS.
  3. *مانع الإعلانات فقط*: وضع خفيف جداً لتصفية الإعلانات محلياً دون أي تعديل على الحزم.
  4. *نفق كلاود فلير (Cloudflare WARP)*: محدد بروتوكول مرن يشمل `تلقائي (كالرسمي)` (MASQUE ثم WireGuard)، و`MASQUE (443)` عبر محرك `usque` الإصدار 4.2.1 (بروتوكول HTTP/3 QUIC و HTTP/2 TCP+TLS)، و`WireGuard` عبر محول Wintun ومحرك Sing-box.
* **⚡ محدد المسار الأسرع والتبديل الآمن أثناء الاتصال (`WarpFastestSelector`)**:
  * زر **الاتصال بالمنفذ الأسرع** / **التبديل إلى المنفذ الأسرع** الذي يقيّم مسارات **MASQUE** (HTTP/3 و HTTP/2) و**WireGuard** وفق معادلة توازن بين زمن الاستجابة وسرعة التنزيل.
  * يقارن المسار الحالي بالبدائل الأسرع، وفي حال تعذّر التبديل يستعيد الاتصال السابق تلقائياً دون انقطاع.
* **فاحص المصافحة الحقيقية ومسار MASQUE والسرعة**:
  * يجري مصافحة WireGuard حقيقية، وتحققاً فعلياً من نقل MASQUE، وقياس سرعة وموقع خوادم ومنافذ كلاود فلير (`2408`، `4500`، `1701`، وغيرها).
* **استعادة الاتصال التلقائية وحماية Watchdog واستثناء الشبكة المحلية**:
  * مراقبة استمرارية نفق WARP والدخول تلقائياً في وضع إعادة الاتصال المحمي بمانع التسرب (`RECONNECTING` / `StartWarpLeakGuard`) عند انقطاعه، واستعادة الاتصال تلقائياً أو إيقاف النفق وإرجاع الشبكة لوضعها الطبيعي مع تنبيه المستخدم عند تعذر الاستعادة.
  * تمرير استعلامات DNS لمانع الإعلانات عبر SOCKS5 في وضع MASQUE، ودعم إعداد DNS المزدوج لـ IPv6 عند توفره (`DnsManager` و `SingboxManager`)، واستثناء عناوين الشبكة المحلية الخاصة، وحجب منفذ `853` (DoT) لمنع التسرب.
  * منظومة Watchdog موحّدة (`WatchdogService`) وخطافات إيقاف التشغيل (`SessionEnding` / خروج العملية) لتنظيف عمليات `sing-box` و `usque` و `WinDivert` واستعادة لقطات الوكيل والـ DNS المحفوظة للنظام تلقائياً حتى عند الإنهاء القسري أو إطفاء الجهاز.
* **تخصيص الخوادم والمنافذ والأوضاع الفرعية**:
  * إدخال خادم ومنفذ WARP مخصصين (`WarpEndpointHost` و `WarpEndpointPort`) مباشرة من الواجهة، والتبديل بين *مع مانع الإعلانات* أو *النفق فقط*، مع دعم ملف التخصيص المحلي `singbox_warp.json`.
* **حزم محمولة مستقلة وفاحص تحديثات تلقائي**:
  * حزم مستقلة محمولة (Portable) لمعماريتي `x64` (٦٤ بت) و `x86` (٣٢ بت) دون الحاجة لتثبيت متطلبات مسبقة.
  * فاحص تحديثات مدمج يتحقق تلقائياً من أحدث إصدار رسمي على GitHub.
* **اختبارات آلية شاملة وموثّقة**:
  * موثّق بـ ١٣١ اختبار وحدات ويندوز ناجح (مع تخطي ٣ اختبارات قديمة تتطلب اتصالاً حياً بالشبكة) عبر مسارات العمل الآلية.

---

## 📦 جدول التحميل المباشر والحزم (أحدث إصدار)

| المنصة | رابط التحميل المباشر | المعمارية | النوع | الحالة |
| :--- | :--- | :--- | :--- | :--- |
| **تطبيق أندرويد (أحدث إصدار)** | [📥 **تحميل الحزمة الرسمية APK**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-VPN-Release.apk) | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` | حزمة التثبيت الرسمية الموقعة | موثق بنجاح ✓ |
| **ويندوز 64 بت (أحدث إصدار)** | [📥 **تحميل حزمة 64 بت**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x64.zip) | `x64` (64-bit) | حزمة محمولة جاهزة للتشغيل (Win 10/11) | موثق بنجاح ✓ |
| **ويندوز 32 بت (أحدث إصدار)** | [📥 **تحميل حزمة 32 بت**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x86.zip) | `x86` (32-bit) | حزمة محمولة جاهزة للتشغيل (Win 7/8/10/11) | موثق بنجاح ✓ |
| **الإصدارات السابقة** | [📚 **أرشيف كافة الإصدارات**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases) | جميع المنصات | الأرشيف الكامل للإصدارات وسجل التغييرات | مكتمل |

---

## 🛠️ البناء من المصدر والاختبار (Build & Test)

### تطبيق الأندرويد
```bash
git clone https://github.com/mohammedjaferalshouha/ubour-vpn.git
cd ubour-vpn/apk+ublock

# تشغيل اختبارات الوحدات وفحص الجودة
./gradlew test lint

# بناء الحزمة النهائية
./gradlew assembleRelease
```
ستجد ملف الحزمة الناتج في المسار: `app/build/outputs/apk/release/app-release.apk`

> **ملاحظة حول حماية التوقيع الرقمي:** ملفات مفاتيح التوقيع (`*.jks` و `keystore.properties`) مستبعدة تماماً عبر `.gitignore` ولا تُرفع مطلقاً إلى المستودع. يتم توقيع الإصدارات الرسمية تلقائياً داخل GitHub Actions باستخدام الأسرار المشفّرة للمستودع، مما يضمن الحفاظ على ذات التوقيع الرسمي مع حماية المفتاح وإخفائه بالكامل.

### تطبيق الويندوز
```bash
cd ubour-vpn/windows/src

# تشغيل كافة اختبارات الوحدات لويندوز
dotnet test Ubour.Tests/Ubour.Tests.csproj -c Release

# بناء ونشر الحزم المستقلة المحمولة لويندوز
dotnet publish Ubour/Ubour.csproj -c Release -r win-x64 --self-contained true
dotnet publish Ubour/Ubour.csproj -c Release -r win-x86 --self-contained true
```

---

<a id="privacy-security"></a>
## 🔒 الخصوصية والأمان وحماية التوقيع

- **بدون تتبع أو جمع بيانات عن بُعد (Zero-Telemetry)**: لا يجمع البرنامج أو يسجّل أو ينقل أي بيانات تصفح أو عناوين IP أو استعلامات DNS إلى أي جهة خارجية؛ وتبقى سجلات التشخيص المحلية على جهازك فقط مع إخفاء المفاتيح الحساسة ولا تُصدّر إلا بإجراء صريح منك.
- **معالجة محلية بالكامل**: تتم جميع عمليات تعديل الحزم وتصفية الإعلانات على جهازك فقط.
- **حماية مفتاح التوقيع الرقمي**: ملفات المفتاح وكلمات المرور محظورة من الرفع في `.gitignore` ومخزّنة فقط كأسرار مشفّرة داخل GitHub Actions.
- **فحص أمني آلي مستمر**: فحص تسريب الأسرار والمفاتيح عبر **Gitleaks**، وفحص ثابت متقدم للكود عبر **CodeQL** (لغات C# و Java و Kotlin و GitHub Actions)، ومراقبة الثغرات عبر **Dependabot**.
- **سياسة الإبلاغ الأمني**: موثقة بالكامل في ملف [`SECURITY.md`](SECURITY.md).

---

## 🤝 المصادر وشكر المطورين

تم بناء عبور بالاعتماد على مشاريع مفتوحة المصدر رائدة:
- **[GoodbyeDPI](https://github.com/ValdikSS/GoodbyeDPI)** للمطور ValdikSS — أداة تجاوز الـ DPI للويندوز.
- **[WinDivert](https://github.com/basil00/Divert)** للمطور basil00 — مكتبة التقاط وتحويل الحزم لويندوز.
- **[Wintun](https://www.wintun.net/)** من WireGuard LLC — تعريف محول الشبكة الافتراضي فائق الأداء لويندوز.
- **[ByeDPI](https://github.com/hiddify/ByeDPI)** و **[ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid)** للمطورين dovecoteescapee و hufrea — محرك ByeDPI للأندرويد.
- **[Sing-box](https://github.com/SagerNet/sing-box)** — المنظومة الشاملة لدعم WARP و VLESS Reality.
- **[usque](https://github.com/Diniboy1123/usque)** — محرك Cloudflare WARP MASQUE مفتوح المصدر (رخصة MIT، راجع [`LICENSE-usque.txt`](LICENSE-usque.txt)).
- **[uBlock Origin](https://github.com/gorhill/uBlock)** للمطور Raymond Hill (gorhill) — قواعد حظر الإعلانات المفتوحة المصدر.
- **[AdGuard Filters](https://github.com/AdguardTeam/AdguardFilters)** — قوائم حماية الإعلانات والتتبع الشاملة.

---

## 📄 الترخيص (License)

مرخص تحت رخصة **MIT License**. للاطلاع على كامل البنود، راجع ملف [`LICENSE`](LICENSE).
