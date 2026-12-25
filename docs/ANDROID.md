# تطبيق Android — brainrot.pigeon

تطبيق Android أصلي (Kotlin + Jetpack Compose) شخصي لحسابي `@brainrot.pigeon`:
صفحة الحساب تعرض إحصائيات إنستغرام لايف، والشبكة تعرض الريلز المشاركة مع مواعيد
نشرها. هذا المستودع فيه التطبيق والباكند فقط؛ لا يوجد موقع ويب ولا WebView.

دليل المالك الكامل (دورة الريل، الحالات، القواعد، النشر) في
[`../README.md`](../README.md). هذا الملف تفاصيل التطبيق الداخلية.

---

## 1. شاشة الحساب

- `ProfileCard` بخلفية داكنة، فقاعة نص، أفاتار دائري وشارة توثيق مرسومة بـCanvas.
- عدّاد أرقام متدحرج (`RollingNumber`) بـ`graphicsLayer` بدون WebView.
- تحديث كل 5 ثوانٍ مع فاصل أدنى ثانيتين وسباق بين البروكسي وGraph
  (`ProfileViewModel` + `ProfileRepository`: Mutex + min gap + race).
- كاش آخر بيانات في DataStore (`profile_json_v2`) وSkeleton أثناء الجلب — لا
  أرقام افتراضية إطلاقاً.

## 2. بنية المشروع

```
android/
  app/src/main/java/com/brainrot/pigeon/
    AppContainer.kt          # تجميع التبعيات (OkHttp، DataStore، المستودعات)
    MainActivity.kt          # نقطة الدخول + التبويبات + onNewIntent
    data/
      Schedule.kt            # PublishSchedule، الحالات، ScheduleSlots، SchedulePolicy، mergeSchedules
      SavedItem.kt           # SavedItem، ArchiveState، IngestState، canReorder
      SavedRepository.kt     # DataStore + المزامنة + الرفع + الجدولة + الترتيب + التنظيف
      FirebaseReels.kt       # REST + SSE على Firebase RTDB
      ReelArchive.kt         # عميل الـWorker (أرشفة، لقطة، جدولة، ترتيب، نشر الآن، تحميل، حذف)
      Profile*.kt, TikTokMedia.kt, ReelThumbnails.kt, AvatarLoader.kt, Stores.kt
    share/                   # ShareParser، ShareIntake، ShareReceiverActivity
    ui/
      SavedScreen.kt         # شبكة الريلز، الحالات، النافذة السفلية، أنيميشن الخروج
      SavedViewModel.kt      # الدمج، الترتيب، النشر الآن، متابعة التنظيف
      ScheduleEditDialog.kt  # تعديل الموعد
      ProfileScreen.kt, ProfileViewModel.kt, Root.kt, components/, theme/, util/
  app/src/test/              # اختبارات JVM: ScheduleSlotsTest، ShareParserTest
  gradle/libs.versions.toml  # الإصدارات
```

الطبقات: `ui` لا تتصل بالشبكة مباشرة بل عبر `SavedRepository`/`ProfileRepository`،
و`AppContainer` هو المكان الوحيد لإنشاء التبعيات. كل منطق المواعيد في
`Schedule.kt` ومستخدم من الواجهة والمستودع معاً حتى لا يختلف عرض عن آخر.

## 3. البناء والتثبيت

البناء **على GitHub Actions فقط** (قاعدة `AGENTS.md`: لا بناء محلي على جهازي).
`.github/workflows/android.yml`:

- يعمل على `push` إلى `main`، وعلى PR، وعلى وسوم `v*`، ويدوياً.
- يثبّت JDK 17 وGradle 8.13 ثم يشغّل `testReleaseUnitTest` ثم
  `assembleRelease` (R8 + تصغير الموارد).
- يرفع `brainrot-pigeon-apk` وينشر `app-release.apk` في Release باسم `latest`
  مع كل دفعة (عدا Pull Requests).
- `versionCode = 1000 + رقم تشغيل GitHub`، `versionName = 1.9.0`.
- التطبيق موقّع بالمفتاح المشترك داخل المستودع
  `android/signing/schep.p12`، و`applicationId` هو `com.brainrot.pigeon.debug`
  (مقصود: يُثبَّت التحديث فوق النسخة المثبتة بلا حذف ولا فقدان بيانات).
- التثبيت على الهاتف: Android 8.0 (API 26) أو أحدث، حمّل `app-release.apk` من
  صفحة Releases ← `latest` أو من Artifact آخر تشغيل ناجح.

القيم المدمجة وقت البناء (في `android/app/build.gradle.kts`) ويمكن تجاوزها من
`android/local.properties` غير المرفوع فقط:

```properties
pigeon.igUserId=17841438848736931
pigeon.igAccessToken=<اختياري: تجاوز التوكن المدمج>
pigeon.apiEndpoint=<اختياري: بروكسي البروفايل>
pigeon.archiveEndpoint=<اختياري: عنوان الـWorker>
pigeon.archiveToken=<اختياري: يطابق سر API_TOKEN في الـWorker>
pigeon.firebaseDb=<اختياري: عنوان Firebase>
```

لا توجد شاشة إعدادات لتعديل التوكن؛ هو مدمج لأن التطبيق شخصي.

## 4. استقبال المشاركة (Share Sheet)

`ShareReceiverActivity` نافذة شفافة فوق التطبيق المُشارِك، مسجّلة في المانيفست لـ:

- `ACTION_SEND` مع `text/plain`.
- `ACTION_SEND` مع `image/*` و`video/*`.
- `ACTION_SEND_MULTIPLE` مع صور/فيديو.
- `ACTION_VIEW` لروابط `instagram.com/reel|reels` و`tiktok.com` و`vm/vt.tiktok.com`،
  ورابط التطبيق `brainrotpigeon://share`.

عند المشاركة:

1. `ShareParser`/`ShareIntake` يقرآن النص والملفات. تُطبَّع روابط إنستغرام إلى
   `https://www.instagram.com/reel/<code>` وتُحفظ تيك توك بلا query.
2. **مرفوض**: بوستات إنستغرام (`/p/`، `kind=post`، صور، `media_type=image`)،
   أو أي رابط غير قابل للجدولة (بروفايل، صفحة صوت، رابط عام) أو ملف صورة من
   إنستغرام. تظهر شاشة **Not supported** ولا يُحفظ ولا يُرفع شيء.
3. **ملفات الفيديو المحلية**: تُنسخ إلى `filesDir/saved/` (حد 150MB) وتُحفظ
   فوراً كعناصر بلا موعد؛ Cloudflare لا ينشر ملفات الهاتف. لا تدخل شبكة
   المواعيد ولا تُرفع للخادم.
4. **الخطة** (`SavedRepository.schedulePlan`):
   - لا يوجد ريل غير نهائي مجدول: `SchedulePlan.Manual` → منتقي الوقت (19:00
     افتراضياً) ثم منتقي التاريخ. أقل موعد مقبول: الآن + 30 ثانية.
   - يوجد ريل سابق: `SchedulePlan.Auto` = آخر موعد غير نهائي + يوم واحد الساعة
     19:00 بتوقيت الجزائر (`ScheduleSlots.nextAfter`). يمكن تغييره يدوياً.
   - المواعيد النهائية (`published`/`failed`/`unverified`) لا تُحسب.
5. **الإلغاء** أو الضغط خارج النافذة يحذف الملفات المنسوخة ولا يحفظ شيئاً.
6. بعد التأكيد: `SchedulePlanner.assign` يعطي الريل الأول الموعد المختار وكل ريل
   بعده اليوم التالي 19:00، ثم `SavedRepository.addAll` يحفظ محلياً ويرفع في
   الخلفية. تظهر «Reel added» مع الموعد وزرّا **View** و**Close**.

كل نصوص الواجهة بالإنجليزية فقط؛ العربية في التعليقات والتوثيق.

الصلاحيات: المشاركة لا تحتاج أي صلاحية. `READ_MEDIA_*` موجودة للاختيار اليدوي
المستقبلي فقط. `FileProvider` مضبوط للملفات المحفوظة.

## 5. الريلز المجدولة: Firebase والشبكة

### الإضافة والحفظ

- `SavedRepository` يكتب DataStore أولاً (فوري)، ثم في `CoroutineScope` على
  مستوى `AppContainer`:
  1. يرفع الغلاف ثم السجل بـ`PATCH <db>/reels/<id>.json` (لا يمسح حالة الأرشيف).
  2. يطلب الأرشفة `POST /reels` على الـWorker (مع `media` لتيك توك).
  3. يرفع الموعد `POST /schedules` على الـWorker (الخادم يملك الموعد).
- إذا فشل رفع الموعد يبقى `scheduleSynced=false`، ويعاد رفعه في كل مزامنة
  (`scheduleRetries`) ما دام `registered=true` والموعد مستقبلاً وغير نهائي.
- `ingest` حالة إضافة حيّة (LOADING/SUCCESS/FAILED) تظهر فوق الخانة، وتُحدَّد من
  `isIngestSaved` (تسجيل + جدولة) لا من مؤقت محلي. `watchIngestStates` ينهيها
  ويتعامل مع الفشل الحقيقي فقط بعد التأكد من Firebase.

### Firebase

```
PATCH <db>/reels/<id>.json      # رفع/تحديث سجل (لا يمسح حالة الأرشيف)
GET   <db>/reels.json           # كل الريلز (null = فاضية)
GET   <db>/schedules.json       # كل المواعيد (للقراءة فقط من التطبيق)
SSE   <db>/.json                # بث حيّ: event put/patch
```

```json
{
  "platform": "instagram",
  "kind": "reel",
  "url": "https://www.instagram.com/reel/<code>",
  "title": "Instagram Reel · <code>",
  "thumbnail": "https://.../cover.jpg",
  "registered": true,
  "source": "android",
  "createdAt": 1763800000000
}
```

المواعيد تحت `/schedules/<id>` يكتبها الـWorker وحده:
`at` (epoch millis)، `timezone`: `Africa/Algiers`، `state`، `error`، `attempts`،
`containerId`، `mediaId`، `publishedAt`، `stageAt`، `cleanupAt`، `manualPublish`،
`publishSource`، `cleanupError`، `cleanupActive`، `cleanupR2Deleted`،
`cleanupRecordsPresent`. التطبيق لا يكتب هذا السجل أبداً.

`FirebaseReels` يقرأ بـ`coerceInputValues=true` حتى لا يُفشل `null` من الخادم
قراءة القائمة كلها.

### المزامنة والدمج

- `mergeSchedules(incoming, existing)` في `Schedule.kt`: النسخة الأحدث
  (بـ`stageAt`/`cleanupAt`/`publishedAt`) تحكم الحقول الحية كلها؛ لا تُرجع
  `publishing` إلى `scheduled`، ولا تُحيي `error`/`cleanupError`/`containerId`
  قديماً؛ تملأ فقط `at`/`timezone` إن غابا. نفس الدالة تستعملها `SavedRepository`
  و`SavedViewModel` مع البث الحيّ.
- `syncRemoteOnce`:
  - `fetchAll` و`fetchSchedules` لازم ينجحا معاً؛ فشل أحدهما يوقف المزامنة ولا
    يُفسَّر غياب المواعيد كتنظيف.
  - `activePublishIds`: كل ريل `published` أو `publishedAt>0` أو `isPublishing`
    (`publishing`/`verifying`/`cleaning`) يبقى ظاهراً حتى تختفي سجلاته من
    `reels` و`schedules` معاً → يُرسل `cleanupExits` لتُخرج الخانة بأنيميشن.
  - `deletedIds` يمنع إحياء أي ريل حذفناه (لقطة قديمة أو رفع متأخر).
  - الريل المسجّل الذي غاب من الخادم يُمحى محلياً، إلا ما نتابعه حتى التنظيف.
  - الموعد الماضي لا يُرفع أبداً (`.future()` بهامش 60 ثانية).
- المزامنة تعمل من: SSE (debounce 300ms)، دورة كل 15 ثانية أثناء العرض، و`onResume`.

### الترتيب وتعديل الموعد والنشر الآن

- **الترتيب** (`SavedViewModel.reorder`): يُقبل فقط الريلز الموجودة في لقطة
  الخادم (`serverSchedules`)، بموعد >0 وليس نهائياً ولا قيد النشر. المواعيد
  نفسها تُوزَّع حسب الترتيب الجديد، يُطبَّق التوزيع فوراً (`pendingTimes`) ثم
  يُرسل `POST /schedules/order`، والخادم يعيد `times` فتتحدث القائمة المحلية
  وتُمسح كل آثار المحاولات السابقة. الخادم يرفض 409 لو ريل قرب موعده أو ينشر
  الآن أو حصل تعارض.
- **تعديل الموعد** (`ScheduleEditDialog`): `POST /schedules` بـ`id` و`at`،
  والتحقق المحلي `ScheduleSlots.isValidFuture` (30 ثانية). زر التغيير مخفي
  للريل النهائي أو قيد النشر (`canEditSchedule`).
- **النشر الآن** (`SavedViewModel.publishNow`): متاح فقط إذا `canPublishNow`
  (نفس `canEditSchedule`: ليس قيد النشر، غير منشور، غير `unverified`). يرسل
  `POST /publish-now`، والخادم يتولى السلسلة كاملة. الرد 202 مع سبب ليس فشلاً
  نهائياً؛ الحالة الحية من Firebase تتابع.

### الحالات في الواجهة

- `liveStageText`: الحالات الخاصة أولاً (`failed`، `unverified`، `cleaning`،
  `verifying`، `publishing`) ثم `published || publishedAt>0`، ثم عدّاد تنازلي إن
  بقي وقت، ثم `prepared`/`preparing`/`creating`/`scheduled`. `publishedAt` موجود
  أيضاً أثناء `verifying/cleaning/unverified` فلم يُعد يخفي حالتها.
- `cleanupStatusText`: أي `cleanupError` يظهر فوراً حتى أثناء `cleaning`، ثم
  Pending (`cleanupAt > now`) / Checking (R2 deleted والسجلات ما زالت) / Cleaning
  / Cleaned.
- `ReelSheet`: «Publish now» يظهر بـ`canPublishNow`، و«Change date» يظهر إذا
  `canSchedule(item)` و`canEditSchedule`؛ المعاينة والحذف كما هما.
- الشبكة: 3 أعمدة 9:16 بفواصل 2dp، أغطية حقيقية، شارة حالة، وسحب لإعادة
  الترتيب للريلز القابلة لذلك (`SavedItem.canReorder` = `canEditSchedule` +
  الموعد أبعد من 30 ثانية).

### صور الغلاف وأرشفة تيك توك

- `ReelThumbnails`: إنستغرام من oEmbed العامة؛ تيك توك من oEmbed ثم صفحة
  `m.tiktok.com/v/<id>.html`. الريلز القديمة بلا غلاف تُجلب لها عند فتح الشبكة
  (حد 30 محاولة لكل فتح)، وعند الفشل يبقى تدرّج داكن وأيقونة ريل.
- `TikTokMedia`: يحل رابط `*.tiktokcdn.com` النظيف من شبكة الهاتف ويرسله في
  `media` مع طلب الأرشفة. `SavedRepository.awaitArchive` لا يعيد الطلب إلا عند
  توقف التقدم أو الفشل، والنسبة المعروضة لا تنقص أبداً.
- `ReelArchive`: طلبات التحكم (لقطة المواعيد، الحفظ، الترتيب، الحذف) بمهلة
  20 ثانية/15 ثانية (`controlHttp`)؛ الأرشفة والنشر اليدوي والتحميل بمهلة
  طويلة (`http`) لأنها تنتظر عمل Cloudflare/Meta.

## 6. API البروفايل

التطبيق يحاول مصدرين بالترتيب ويستخدم أول ناجح:

1. **Instagram Graph API** مباشرة بتوكن مدمج.
2. **بروكسي Cloudflare** (`DEFAULT_API_ENDPOINT`، افتراضياً
   `https://brainrot-pigeon-api.brainrotpigeon.workers.dev/`) لو حجبت الشبكة
   `graph.facebook.com` أو انتهت مهلتها.

إذا فشل الاثنان تُسجَّل الرسالة في logcat بوسم `PigeonProfile`، ويظهر سطر سبب
تحت البايو. لا أرقام افتراضية (`Int?` وSkeleton ثم `—` عند الخطأ). عند
401/403/خطأ 190 يتوقف التحديث التلقائي ويعود عند `onResume`.

```
GET https://graph.facebook.com/v27.0/{IG_USER_ID}
    ?fields=id,username,name,profile_picture_url,biography,followers_count,follows_count,media_count
    &access_token={ACCESS_TOKEN}
```

الطلبات المتزامنة تُنفَّذ داخل `withContext(Dispatchers.IO)`.

## 7. ما تم التحقق منه وما لم يُتحقق

- التحقق الفعلي: GitHub Actions (`testReleaseUnitTest` ثم `assembleRelease`) و
  `docs/tools/publish_smoke.py` ضمن مهمة نشر الـWorker. راجع آخر تشغيل في تبويب
  Actions قبل اعتبار أي نسخة ناجحة.
- `docs/tools/check_android.py`: فحص ساكن لواجهات وموارد Android (يحتاج Python؛
  غير متوفر على جهازي، فلا أبني ولا أشغّل Gradle محلياً).
- **لم يُجرَّب على جهاز** بعد آخر تعديلات: المشاركة الفعلية من إنستغرام/تيك توك
  ونافذة اختيار الموعد، شبكة الريلز بصرياً، السحب لإعادة الترتيب، النشر الآن من
  التطبيق، أنيميشن الخروج بعد التنظيف. تحتاج تجربة على الهاتف بعد تثبيت آخر
  APK من `latest`.
