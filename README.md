# brainrot.pigeon — دليلي الشخصي

هذا المستودع خاص بي وحدي. التطبيق شخصي لحسابي `@brainrot.pigeon`، ولا يستعمله
غيري، ولا يوجد فيه موقع ويب ولا شيء موجّه للعامة. كل ما هو مكتوب هنا موجّه لي:
كيف يعمل التطبيق من أول مشاركة الريل إلى آخر خطوة تنظيف، وأين أعدّل، وكيف أرفع
وأتحقق.

- **التطبيق**: Android أصلي (Kotlin + Jetpack Compose). يستقبل الريل من قائمة
  المشاركة (Share Sheet)، يعرض شبكة ريلز بغلاف حقيقي وعدّاد نشر، ويستعمل صفحة
  الحساب لإحصائيات إنستغرام لايف.
- **الباكند**: Cloudflare Python Worker (`backend/src/entry.py`) + R2 bucket
  `water` + Firebase Realtime Database. هو الذي ينزّل الفيديو، يخزّنه، يجهّز
  حاوية إنستغرام، ينشر في الموعد، يتأكد، ثم ينظّف الملف والسجلات.
- **الجدولة**: ريل واحد كل يوم الساعة **19:00 بتوقيت الجزائر** (`Africa/Algiers`).
  أول ريل بعد قائمة فارغة آخذ موعده يدوياً، وبعده كل ريل جديد يأخذ اليوم التالي
  تلقائياً. الخادم هو من يملك الموعد والعدّاد، لا الهاتف.

## أين أجد الأشياء بسرعة

| ماذا | أين |
| --- | --- |
| تنزيل التطبيق | تبويب **Actions** ← آخر تشغيل ناجح لـ `Build Android APK` ← Artifact `brainrot-pigeon-apk`، أو صفحة **Releases** ← وسم `latest` ← `app-release.apk` |
| الكود الكامل للـWorker | `backend/src/entry.py` |
| إعداد الـWorker (cron، R2، المتغيرات) | `backend/wrangler.jsonc` |
| تطبيق Android | `android/app/src/main/java/com/brainrot/pigeon/` |
| اختبارات الجدولة والروابط | `android/app/src/test/java/com/brainrot/pigeon/data/ScheduleSlotsTest.kt` و `share/ShareParserTest.kt` |
| محاكاة النشر كاملة (بلا شبكة) | `docs/tools/publish_smoke.py` |
| بناء APK | `.github/workflows/android.yml` |
| نشر الـWorker | `.github/workflows/api.yml` |
| تفاصيل التطبيق | [`docs/ANDROID.md`](docs/ANDROID.md) |
| تفاصيل الـAPI | [`backend/README.md`](backend/README.md) |

## دورة الريل كاملة: من المشاركة إلى الاختفاء

### 1. المشاركة من إنستغرام أو تيك توك

`ShareReceiverActivity` نافذة شفافة فوق التطبيق المُشارِك:

1. `ShareParser` / `ShareIntake` يقرآن النص أو الملفات. تُطبَّع روابط إنستغرام
   إلى `https://www.instagram.com/reel/<code>` وتُحفظ روابط تيك توك بلا query.
2. **المقبول للجدولة**: ريل/ريلز/TV من إنستغرام، وفيديو تيك توك (كامل أو
   مختصر `vm/vt/tiktok.com/t/`). نفس القواعد في التطبيق (`SchedulePolicy`) وفي
   الـWorker (`_instagram_code` / `_tiktok_link`) للمضيفات وطول الكود 5..40.
3. **المرفوض بوضوح** (شاشة Not supported): بوستات `/p/`، الصور، البروفايلات،
   صفحات الصوت، الروابط العامة. لا يُحفظ شيء ولا يُرفع شيء.
4. **الملفات المحلية** (فيديو مشارَك من المعرض): تُحفظ فوراً في عناصر بلا موعد
   لأن Cloudflare لا يستطيع نشر ملف من الهاتف. لا تدخل مسار الجدولة.
5. **الموعد**:
   - لا يوجد أي ريل مجدول/قيد النشر: أختار الساعة (19:00 افتراضياً) ثم التاريخ.
   - يوجد ريل سابق غير نهائي: يظهر الموعد التلقائي = آخر موعد + يوم واحد، مع
     زر تغيير يفتح نفس منتقي الوقت والتاريخ.
   - أقل مهلة مسموحة قبل الموعد **30 ثانية** (`ScheduleSlots.MIN_LEAD_MS`)، مطابقة
     لرفض الخادم. التاريخ الماضي أو اليوم بوقت مضى غير قابل للاختيار.
6. **الإلغاء** أو الضغط خارج النافذة يحذف الملفات المنسوخة ولا يحفظ شيئاً.
   بعد التأكيد تظهر «Reel added» مع الموعد، وزر **View** يفتح شبكة الريلز.

### 2. الحفظ والرفع إلى Firebase

- الحفظ المحلي أولاً في DataStore (`saved_items_json`) ثم الرفع في الخلفية.
- سجل الريل يُرفع بـ`PATCH <db>/reels/<id>.json` (لا يمسح حالة الأرشيف).
- الموعد لا يُكتب من التطبيق مباشرة إلى `/schedules/<id>`؛ التطبيق يرسل
  `POST /schedules` إلى الـWorker. الـWorker يحجز الخانة، يزيح التعارض بفاصل
  دقيق 5 دقائق بين المواعيد (`MIN_SLOT_GAP_MS`)، ويكتب السجل مع مسح كل آثار أي
  محاولة نشر سابقة (`_schedule_reset`).
- الـWorker يبدأ الأرشفة فوراً عبر `POST /reels` (`id`, `url`, `thumbnail`,
  `media` لتيك توك). ينتظر داخل الطلب 50 ثانية كحد أقصى ثم يرد 202 ويكمل cron
  الأرشفة في الخلفية.
- إذا فشل رفع الموعد يبقى العنصر `scheduleSynced=false`، ويعيد التطبيق محاولة
  رفع موعده في كل مزامنة (`scheduleRetries`) ما دام مستقبلاً وغير نهائي.

### 3. الأرشفة في R2

- الحالة تحت `/reels/<id>/archive`: `queued → downloading → storing → ready` أو
  `failed`، مع `progress` من 0 إلى 100.
- الملف يُخزَّن في R2 باسم `reels/<id>.mp4`، وغلافه `thumbs/<id>` (اختياري).
- إذا توقف التقدّم أو فشلت المهمة يعيد التطبيق الطلب. إذا تجاوز الوقت حد الـWorker
  (`ARCHIVE_BUDGET_S = 45`) تُعلَّم المهمة `failed` مؤقتاً ليعيدها التطبيق أو cron،
  فلا تبقى `downloading` للأبد.
- إذا كان ملف R2 موجوداً فعلاً، الحالة الحقيقية `ready` حتى لو ضاع تحديث Firebase.
- عند دخول نافذة التحضير (45 دقيقة قبل الموعد) وقبل النشر بوقت كافٍ، cron يعيد
  أرشفة أي ريل ناقص (`_archive_missing`).

### 4. الجدولة والتحضير

سجل `/schedules/<id>` يحتوي `at` (epoch millis)، `timezone`: `Africa/Algiers`،
`state`، ومعلومات الخطوة. الحالات بالترتيب:

```
scheduled → preparing → prepared → publishing → verifying → cleaning → (حذف السجلات)
```

- **scheduled**: بانتظار الموعد. قبل الموعد بـ45 دقيقة يبدأ التحضير.
- **preparing**: الـWorker يحجز الخطوة بـETag ثم ينشئ حاوية إنستغرام (فيديو).
  نجاح → `prepared`، فشل → `scheduled` مع `attempts`، وبعد
  `PREPARE_RETRY_LIMIT=10` → `failed`.
- **prepared**: الحاوية جاهزة، تنتظر `at`. عند وصول الموعد تبدأ خطوة النشر.
- **publishing**: حجز قفل النشر الواحد (`worker/publishLock.json`) ثم حجز السجل
  بـETag ثم `media_publish`. النتيجة: `verifying` عند نجاح النداء، أو `prepared`
  لإعادة المحاولة (حتى `PUBLISH_RETRY_LIMIT=5`)، أو `failed`.
- **verifying**: تأكيد المنشور. النشر اليدوي أو معرّف من رد `media_publish`
  (`publishSource=api`) دليل كافٍ للتنظيف. غيره يحتاج تأكيد Graph API؛ بلا تأكيد
  خلال `VERIFY_RETRY_LIMIT=10` → `unverified` مع إبقاء الملف والسجلات.
- **cleaning**: ينتظر 5 ثوانٍ، يتأكد مرة أخرى، يحذف الفيديو من R2، يتأكد بـ`head`
  أنه غاب، يحذف الغلاف، ثم يحذف `reels/<id>` ثم `schedules/<id>`.
- **failed**: فشل نهائي مع سبب في `error`، لا يعيد الخادم المحاولة تلقائياً.
- **unverified**: نُشر؟ غير مؤكد. لا يُحذف الملف أبداً؛ أراجعه على إنستغرام.
- **published**: تُذكر فقط إذا تعذّر التنظيف بعد نجاح النشر (`cleanupError`)،
  أو أثناء متابعة الواجهة لتأكيد التنظيف.

منع التداخل:

- كل انتقال حالة كتابة مشروطة `if-match` على ETag (PUT مدمج لأن Firebase يرفض
  `if-match` على PATCH). تشغيلان في نفس اللحظة: الثاني يفشل 412 ولا ينشر ولا
  يحذف.
- `worker/publishLock.json` يضمن ألا يبدأ نشرا ريلين معاً؛ الفاصل التلقائي بين
  نشرين ناجحين دقيقتان (`PUBLISH_GAP_MS`)، والنشر اليدوي يتجاوز الفاصل فقط ولا
  يتجاوز ريلاً ينشر الآن.
- لو انقطع الـWorker وسط `media_publish` لا يعيد النشر: يبحث في منشورات الحساب
  أولاً، وإن لم يجد ينتظر `PUBLISH_STUCK_MS=10min` ثم يعلّم `failed` للمراجعة.
- **النشر الآن** (`POST /publish-now`): يمسح آثار المحاولة السابقة، يعلّم
  `manualPublish=true`، ينشئ الحاوية إن لزم، ثم يمشي بالسلسلة كاملة حتى التنظيف
  داخل الطلب (ميزانية 90 ثانية). إن لم تجهز الحاوية عند Meta يرد 202 ويبقى
  `prepared` بموعد في الماضي ليكمل cron أو ضغطة لاحقة.

### 5. بعد النشر والتنظيف

- لا تُحذف سجلات Firebase قبل التأكد أن ملف R2 غاب فعلاً (`head` يعيد `False`).
  إذا تعذّر الفحص (`None`) أو بقي الملف → إعادة محاولة ولا حذف.
- ترتيب `_forget_reel`: `reels/<id>` أولاً ثم `schedules/<id>`. لو فشل حذف سجل
  الريل يتوقف ولا يحذف الموعد، حتى لا تُكتب حالة التنظيف على سجل موعد محذوف
  فتُنشئ سجلاً مشوّهاً بلا `at`/`state`.
- أخطاء التنظيف تُسجَّل في `cleanupError` وتُزاد `attempts`؛ بعد
  `CLEAN_RETRY_LIMIT=10` تصير الحالة `published` مع `cleanupActive=false` وتبقى
  السجلات والملف للمراجعة اليدوية.
- **الحذف من التطبيق** (`DELETE /reels/<id>`): مرفوض أثناء
  `publishing/verifying/cleaning`. يحذف R2 أولاً ويتأكد أنه غاب، ثم يحذف
  السجلات. لا يعتبر الحذف ناجحاً إذا لم يتأكد الـ`head`.
- التطبيق لا يحذف سجلات من Firebase بعد النشر؛ هو يزيل العنصر من قائمته المحلية
  فقط بعد أن يختفي من `reels` و`schedules` معاً، ويُظهر تأكيد التنظيف أولاً.

### 6. المزامنة والعرض في التطبيق

- **البث الحيّ**: SSE على قاعدة Firebase؛ كل حدث `put`/`patch` يشغّل مزامنة
  (مع debounce 300ms)، إضافة إلى دورة كل 15 ثانية وعند `onResume`.
- **الدمج**: `mergeSchedules` في `Schedule.kt` يستعملها المستودع والـViewModel
  معاً. النسخة الأحدث (بـ`stageAt`/`cleanupAt`/`publishedAt`) تحكم الحقول الحية
  كلها؛ النسخة الأقدم لا تُرجع `publishing` إلى `scheduled` ولا تُحيي خطأً أو
  `cleanupError` أو `containerId` قديماً. فقط `at`/`timezone` يُملآن إن غابا.
- **الانتظار حتى التنظيف**: أي ريل حالته `published` أو `publishedAt>0` أو
  `publishing/verifying/cleaning` يبقى ظاهراً في الشبكة (`cleanupWatchIds`) حتى
  تختفي سجلاته من `reels` و`schedules` معاً. إذا فشلت قراءة **أي** من القائمتين
  تتوقف المزامنة ولا تُحسب أي حالة "نُظّفت" بالخطأ.
- **عدم إحياء المحذوف**: `deletedIds` يمنع أي لقطة قديمة أو رفع متأخر من إعادة
  ريل حذفته. الريل الذي سُجّل على الخادم ثم غاب منه يُمحى محلياً (إلا ما نتابعه
  حتى التنظيف). والموعد الماضي لا يُرفع أبداً (`.future()` بهامش 60 ثانية).
- **الأرشفة بعد الرفع**: `register` يرفع السجل، ثم `archive.request`، ثم يرفع
  الموعد. `watchIngestStates` ينهي حالة الإضافة (LOADING → SUCCESS/FAILED) من
  الحالة الفعلية لا من مؤقتات.
- **إعادة الترتيب** (`SavedViewModel.reorder`): تُقبل فقط الريلز الموجودة في
  لقطة الخادم، بموعد مستقبل وليس نهائياً ولا قيد النشر. المواعيد نفسها تُوزَّع
  حسب الترتيب الجديد، ثم تُعاد من الخادم؛ والخادم يرفض 409 إذا كان أحدها على
  وشك النشر أو تعارض مع ريل آخر.
- **تعديل الموعد** (`ScheduleEditDialog`): يتحقق بـ`isValidFuture` (30 ثانية).
- **النشر الآن**: متاح فقط عندما `canPublishNow` (ليس قيد النشر، غير منشور، غير
  `unverified`). نفس شروط الخادم.

## الحالات وما تعرضه الواجهة

| الحالة | نص المرحلة (`liveStageText`) | تعديل/ترتيب (`canEditSchedule`) | نشر الآن (`canPublishNow`) | الخروج |
| --- | --- | --- | --- | --- |
| `scheduled` | عدّاد تنازلي حتى الموعد، أو Scheduled | نعم | نعم | إلى `preparing` |
| `preparing` | عدّاد إن بقي وقت، وإلا Preparing | حسب الحالة | نعم | `prepared` أو `scheduled`/`failed` |
| `prepared` | عدّاد إن بقي وقت، وإلا Prepared | حسب الحالة | نعم | `publishing` |
| `publishing` | Publishing | لا | لا | `verifying` أو `failed` |
| `verifying` | Verifying | لا | لا | `cleaning` أو `unverified` |
| `cleaning` | Cleaning + `cleanupStatusText` | لا | لا | حذف السجلات، أو `published` عند الفشل |
| `unverified` | Unverified | لا | لا | تبقى للمراجعة |
| `failed` | Failed + `error` | نعم (جدولة جديدة) | نعم | إعادة جدولة أو نشر الآن |
| `published` | Published + حالة التنظيف/`cleanupError` | لا | لا | حذف السجلات (أو تبقى عند فشل التنظيف) |

تفاصيل التنظيف في النافذة (`cleanupStatusText`): خطأ التنظيف يظهر فوراً حتى
أثناء `cleaning`، ثم Pending / Checking / Cleaning / Cleaned. أي خطأ `error`
يظهر تحت الحالة. الشبكة تُظهر شارة ساعة/صح/`!` حسب الحالة، وتُخرج الخانة
بأنيميشن بعد تأكيد التنظيف.

## قواعد ثابتة لا تُكسر

1. الريل الواحد كل يوم 19:00 بتوقيت الجزائر (`DAYS_BETWEEN=1`)، والـWorker لا
   يفرض أكثر من فاصل 5 دقائق بين المواعيد؛ قاعدة اليوم الواحد في التطبيق
   (`ScheduleSlots.nextAfter` / `defaultManualDate`).
2. أقل مهلة قبل الموعد 30 ثانية في التطبيق والخادم.
3. الخادم يملك الموعد؛ التطبيق يرسل `POST /schedules` ولا يكتب `/schedules`
   مباشرة.
4. `SchedulePolicy` في التطبيق والقواعد في الـWorker يجب أن تبقيا متطابقتين
   (المضيفات، طول الكود، رفض `/p/` في التطبيق، تيك توك فيديو فقط).
5. كل خطوة نشر تحجز نفسها بـETag قبل أي نداء خارجي، والنشر محمي بقفل كتابة
   مشروطة.
6. لا حذف لملف R2 ولا لسجلات Firebase بدون تأكيد نشر، وبعد تأكيد أن ملف R2 غاب
   فعلاً. الاستثناء الوحيد للتأكيد: `publishSource=api` أو `manualPublish=true`.
7. حذف الريل: R2 أولاً ثم `reels/<id>` ثم `schedules/<id>`؛ لا يكتمل الحذف إن
   فشل تأكيد غياب الملف.
8. الحالات النهائية `published`/`failed`/`unverified` لا يعيدها cron تلقائياً.
9. إعادة الجدولة تمسح كل آثار المحاولة السابقة (`_schedule_reset`): `errors`،
   `containerId`، `publishedAt`، `publishSource`، `manualPublish`، حقول التنظيف.
10. فشل قراءة قائمة المواعيد من Firebase يوقف المزامنة؛ لا يُفسَّر أبداً كأن
    الريلز "نُظّفت".
11. الملفات المحلية لا تُجدول ولا تُرفع للخادم. الروابط غير المدعومة لا تُحفظ.
12. الـWorker لا يكتب أي انتقال بـ`if-match` على PATCH (Firebase يرفضها)؛
    الكتابة المشروطة دائماً `PUT` مدمج على السجل المقروء.

## بنية المشروع

```
android/
  app/src/main/java/com/brainrot/pigeon/
    AppContainer.kt            # تجميع التبعيات في مكان واحد
    MainActivity.kt            # نقطة الدخول + التبويبات
    data/
      Schedule.kt              # PublishSchedule، ScheduleSlots، SchedulePolicy، mergeSchedules
      SavedItem.kt             # عنصر محفوظ + canReorder
      SavedRepository.kt       # DataStore + المزامنة + الرفع + الجدولة + الترتيب
      FirebaseReels.kt         # REST + SSE على Firebase RTDB
      ReelArchive.kt           # عميل الـWorker (أرشفة، لقطة، جدولة، ترتيب، نشر الآن، حذف)
      Profile*.kt, TikTokMedia.kt, ReelThumbnails.kt, AvatarLoader.kt, Stores.kt
    share/                     # ShareParser، ShareIntake، ShareReceiverActivity
    ui/                        # SavedScreen/SavedViewModel، ProfileScreen، ScheduleEditDialog، الثيم
  app/src/test/                # اختبارات JVM (ScheduleSlotsTest، ShareParserTest)
backend/
  src/entry.py                 # الـWorker كامل (الإصدار 14)
  wrangler.jsonc               # cron كل دقيقة، R2، المتغيرات
  pyproject.toml
docs/
  ANDROID.md                   # تفاصيل التطبيق
  tools/publish_smoke.py       # محاكاة كاملة للنشر والتنظيف والترتيب
  tools/check_android.py       # فحص ساكن لواجهات وموارد Android
.github/workflows/
  android.yml                  # اختبارات + build APK + Release latest
  api.yml                      # smoke test + نشر الـWorker
```

## كيف أعدّل وأرفع

لا أبني على جهازي إطلاقاً (قاعدة `AGENTS.md`): البناء والتحقق الفعلي على GitHub
فقط. بعد أي تعديل كود:

1. أراجع الفرق (`git diff`) وأتأكد من التوازن والمراجع.
2. `git add` للملفات المعدّلة ثم commit بجملة تشرح السبب، ثم `git push` إلى
   `main` على `https://github.com/clousx0-jpg/app`.
3. **Build Android APK** يعمل تلقائياً: `testReleaseUnitTest` ثم `assembleRelease`
   ثم يرفع `brainrot-pigeon-apk` ويحدّث Release `latest`.
4. إذا تعدّل الباكند (`backend/`): أشغّل **Deploy Pigeon Reels API** يدوياً
   (`workflow_dispatch` على `api.yml`). يشغّل أولاً
   `uv run python ../docs/tools/publish_smoke.py` ثم `pywrangler deploy` ثم يضبط
   سر `IG_ACCESS_TOKEN`.
5. أراقب سجل المهمة؛ أي فشل يظهر في السجل نفسه. لا أعتبر العمل منتهياً قبل
   نجاح التشغيل.

محلياً لا يوجد Python أو Java أو Node؛ الفحص الساكن فقط (قراءة، `git diff`،
`docs/tools/check_android.py` إن توفر Python، وأدوات نصية).

## أسرار وإعدادات النشر

- **GitHub Secrets**: `CLOUDFLARE_ACCOUNT_ID`، `CLOUDFLARE_API_TOKEN` (أو
  `CLOUDFLARE_EMAIL` + `CLOUDFLARE_API_KEY`)، `IG_ACCESS_TOKEN`.
- **متغيرات الـWorker** في `wrangler.jsonc`: `FIREBASE_DB`، `IG_USER_ID`،
  `PUBLIC_BASE_URL`.
- الـWorker الحي: `https://brainrot-pigeon-reels.brainrotpigeon.workers.dev`
  (v14). Firebase RTDB:
  `https://brainrotpigeon67-default-rtdb.europe-west1.firebasedatabase.app`.
- cron في `wrangler.jsonc` كل دقيقة (`* * * * *`).
- **التطبيق**: `applicationId` هو `com.brainrot.pigeon.debug` (مقصود للحفاظ على
  التحديث فوق النسخة المثبتة)، موقّع بالمفتاح المشترك
  `android/signing/schep.p12`، و`versionCode = 1000 + رقم تشغيل GitHub`.
  التوكن مدمج في `android/app/build.gradle.kts` ولا توجد شاشة إعدادات.
  يمكن تجاوز القيم وقت البناء فقط عبر `android/local.properties`
  (`pigeon.igUserId`، `pigeon.igAccessToken`، `pigeon.apiEndpoint`،
  `pigeon.archiveEndpoint`، `pigeon.archiveToken`، `pigeon.firebaseDb`).

## استكشاف الأعطال

| ماذا أرى | أين أنظر |
| --- | --- |
| نسخة الـWorker | `GET https://brainrot-pigeon-reels.brainrotpigeon.workers.dev/` → لازم `version: 14` |
| هل الـWorker يشتغل؟ | `GET /health`، و`GET /publish` يشغّل فحص المواعيد فوراً ويعيد تقريراً (`due`، `tokenPresent`، نتائج كل ريل) |
| آخر تشغيل cron | `/worker/status/lastRun.json` في Firebase |
| الخانة عالقة على عدّاد أو حالة قديمة | افتح الريل ثم زر التحديث، أو انتظر مزامنة 15 ثانية/SSE؛ الحالة الحقيقية في `/schedules/<id>` |
| الخانة عالقة على Preparing | تحقق من `archive` (`/reels/<id>/archive`): الملف يجب أن يكون `ready` في R2. ريل بلا أرشفة لا يتقدم |
| فشل تجهيز الحاوية | `error` و`attempts` في `/schedules/<id>`؛ تحقق من صلاحية التوكن و`IG_USER_ID` |
| فشل النشر أو `unverified` | `error`/`mediaId`/`publishSource` في السجل؛ `unverified` يبقي الملف والسجلات للمراجعة على إنستغرام |
| فشل التنظيف | `cleanupError` و`cleanupActive` و`cleanupR2Deleted` في السجل وفي لقطة `/schedules`؛ الواجهة تعرض الخطأ فوراً |
| العنصر لا يختفي بعد النشر | لا يختفي حتى تختفي سجلاته من `reels` و`schedules`; راجع `cleanupError` |
| ريل ظهر خطأ أو فشل رفع | تحقق من الاتصال ثم أعد فتح التطبيق؛ المزامنة تعيد رفع غير المسجّل وموعده (`scheduleRetries`) |
| APK | تبويب Actions ← `Build Android APK` ← سجل `testReleaseUnitTest`/`assembleRelease` |
| نشر الـWorker | تبويب Actions ← `Deploy Pigeon Reels API`؛ يجب أن ينجح خطوة smoke قبل `pywrangler deploy` |

## الأمان والخصوصية

- المستودع يحتوي مفتاح التوقيع المشترك والتوكن المدمج في التطبيق، وقاعدة
  Firebase مفتوحة القراءة/الكتابة حالياً. لا تجعله عاماً ولا تشاركه ولا ترفع
  نسخاً منه.
- قواعد Firebase مفتوحة الآن؛ إذا شدّدتها لاحقاً يجب إضافة توكن/مصادقة في
  `FirebaseReels` (وإلا يتوقف التطبيق عن المزامنة والنشر).
- اختياري: اضبط سر `API_TOKEN` على الـWorker لطلب `X-Api-Key` في كل المسارات
  المحمية، وطابقه في `pigeon.archiveToken` وقت البناء. بدون السر تبقى الخدمة
  مفتوحة لكنها تقبل روابط إنستغرام/تيك توك فقط وبحد أقصى 48MB للفيديو.
