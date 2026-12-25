# Pigeon Reels API (Cloudflare Python Worker — v14)

الـWorker الذي يدير الريلز من أولها لآخرها: ينزّل ريل إنستغرام أو فيديو تيك توك،
يخزّنه في R2، يجهّز حاوية إنستغرام، ينشر في الموعد عبر Instagram Graph API،
يتأكد، ثم ينظّف R2 وFirebase. cron في `wrangler.jsonc` يعمل كل دقيقة.

المسار الكامل والحالات وقواعد عدم التداخل موثّقة بالعربية للمالك في
[`../README.md`](../README.md). هذا الملف مرجع الـAPI.

## المسارات

| المسار | الوظيفة |
| --- | --- |
| `GET /` | معلومات الخدمة والنسخة (`version: 14`) وقائمة المسارات |
| `GET /health` | `{"ok":true,"time":...}` |
| `POST /reels` | `{"id","url","thumbnail"?,"media"?}` → يبدأ الأرشفة، ينتظر حتى 50 ثانية، يرد 202 |
| `GET /reels/<id>` | حالة الأرشفة (`state`, `progress`, `url`, `bytes`, `error`) |
| `DELETE /reels/<id>` | حذف الريل: R2 أولاً (بتأكيد الغياب) ثم `reels/<id>` ثم `schedules/<id>`؛ 409 أثناء النشر/التأكيد/التنظيف |
| `GET /download/<id>` | ملف mp4 من R2 بـ`Content-Disposition: attachment` |
| `GET /media/<id>` | نفس الملف للعرض العام (تقرأه Meta وقت النشر، بلا مفتاح) |
| `GET /thumb/<id>` | غلاف الريل المخزّن في R2 (بلا مفتاح) |
| `GET /schedules` | لقطة الخادم: `serverTime` والوقت المتبقي وحالة كل ريل (`_schedule_snapshot`) |
| `POST /schedules` | `{"id","at","timezone"?}` → يحجز الموعد، يزيح التعارض بفاصل 5 دقائق، ويكتب `scheduled` مع مسح آثار المحاولات السابقة |
| `POST /schedules/order` | `{"ids":[...]}` → توزيع المواعيد نفسها حسب ترتيب الشبكة الجديد |
| `POST /publish-now` | `{"id"}` → نشر فوري كامل (تجهيز، نشر، تأكيد، تنظيف) بميزانية 90 ثانية |
| `GET\|POST /publish` | يشغّل نفس دورة cron فوراً ويعيد تقريراً مفصّلاً ويحفظه تحت `/worker/status/lastRun` |

المسارات المحمية (كل شيء ما عدا `/` و`/health` و`/media/<id>` و`/thumb/<id>`)
تتطلب `X-Api-Key` فقط إذا كان سر `API_TOKEN` مضبوطاً على الـWorker.

`state` في الأرشفة: `queued → downloading → storing → ready` أو `failed`.
`ARCHIVE_BUDGET_S=45` و`START_ARCHIVE_WAIT_S=50`: إذا انتهت مهلة انتظار طلب
المشاركة تُعلَّم المهمة `failed` مؤقتاً إن كانت ما زالت قيد التنفيذ، ليعيد
التطبيق أو cron طلب الأرشفة بدل أن تبقى `downloading` للأبد. إذا كان الملف
موجوداً في R2 فعلاً فالحالة الحقيقية `ready`.

## الروابط المدعومة

- إنستغرام: `instagram.com/reel|reels|tv/<code>` حيث الكود 5..40 خانة. الـWorker
  يقبل `/p/` أيضاً للأرشفة المباشرة القديمة، لكن التطبيق يرفضه لأنه بوست وليس
  ريلز ولا يجدوله.
- تيك توك: `tiktok.com/@user/video/<id>`، `/v/<id>.html`، `/t/<code>`،
  و`vm.tiktok.com` / `vt.tiktok.com`. لا بروفايل ولا صوت ولا صفحة عامة.
- التطبيق يرفض كذلك البروفايلات وصفحات الصوت والصور؛ لا يُحفظ رابط غير قابل
  للجدولة.
- تيك توك: Cloudflare لا يحل روابط الصفحة الموقّعة، لذلك يحلّ التطبيق رابط
  `*.tiktokcdn.com` النظيف من شبكة الهاتف ويرسله في `media`، والـWorker لا يقبل
  في `media` إلا مضيفات CDN تيك توك. إن غاب `media` يجرب صفحة الفيديو ثم tikwm
  كاحتياط. إنستغرام يُستخرج رابطه من صفحة embed العامة بلا تسجيل دخول.

## النشر المجدول

- المواعيد تحت `/schedules/<id>` منفصلة عن `/reels/<id>` حتى لا يمسحها PATCH.
  التطبيق لا يكتبها مباشرة؛ يرسل `POST /schedules`، والخادم يملك الموعد والعدّاد.
- قاعدة المالك (ريل واحد كل يوم 19:00 الجزائر) يطبّقها التطبيق في
  `ScheduleSlots`؛ الـWorker يفرض فقط مهلة 30 ثانية قبل الموعد وفاصل 5 دقائق بين
  أي موعدين (`MIN_SLOT_GAP_MS`).
- السلسلة الثابتة:

  | الحالة | الخطوة | النتيجة |
  | --- | --- | --- |
  | `scheduled` | انتظار الموعد | `preparing` عند دخول نافذة 45 دقيقة (`PREPARE_LEAD_MS`) |
  | `preparing` | حجز + إنشاء حاوية إنستغرام | `prepared` أو `scheduled` (إعادة، حتى 10) أو `failed` |
  | `prepared` | انتظار الموعد ثم فحص الحاوية | `publishing` عند `FINISHED`؛ `ERROR/EXPIRED` → `failed` |
  | `publishing` | `media_publish` | `verifying` أو `prepared` (إعادة، حتى 5) أو `failed` |
  | `verifying` | تأكيد المنشور | `cleaning` أو `unverified` بعد 10 محاولات |
  | `cleaning` | تأكيد ثانٍ ← حذف R2 ← تأكيد الغياب ← حذف Firebase | حذف السجلات (نجاح)، أو `published` مع `cleanupError` بعد 10 محاولات |

- الحالات النهائية: `published` (بعد فشل تنظيف فقط)، `failed`، `unverified`.
  لا يعيدها cron تلقائياً.
- منع التداخل: كل انتقال يُقرأ مع ETag ثم يُكتب بـ`PUT` مشروط `if-match`
  (`_firebase_compare_write`)؛ Firebase RTDB يرفض `if-match` على PATCH (400).
  تشغيلان متزامنان: الثاني يفشل 412 ولا ينشر ولا يحذف.
- قفل النشر `worker/publishLock.json`: كتابة مشروطة قبل `media_publish`؛
  الفاصل التلقائي بين نشرين `PUBLISH_GAP_MS=2min`، والنشر اليدوي
  (`manualPublish=true`) يتجاوز الفاصل فقط. لا نشر متداخل مع ريل آخر في
  `publishing/verifying/cleaning`.
- إن انقطع الـWorker بعد `media_publish`: يبحث في منشورات الحساب، إن وجدها ينتقل
  إلى `verifying` مع `publishSource=scan`، وإلا ينتظر `PUBLISH_STUCK_MS=10min`
  ثم `failed`؛ لا يعيد النشر أبداً.
- **النشر الآن**: `_publish_now` يمسح آثار أي محاولة سابقة (`attempts`,
  `error`, `mediaId`, `publishedAt`, `publishSource`, حقول التنظيف)، يعلّم
  `manualPublish=true`، يحجز `prepared` أو `preparing` بكتابة مشروطة، ثم يمشي
  بالسلسلة عبر `_advance_now` حتى التنظيف (ميزانية 90 ثانية، فحص كل 2.5 ثانية).
  إن لم تجهز الحاوية يرد 202 مع سبب ويبقى `prepared` بموعد في الماضي.
- `attempts` لا يُصفَّر عند حجز `publishing`، حتى يتراكم فشل `media_publish` ويصل
  إلى الحد ويتوقف بدل إعادة المحاولة للأبد.
- `_stage_prepare` يستخدم CAS، ويعيد قراءة السجل بعد إنشاء الحاوية قبل تثبيت
  `prepared`؛ لو أُعيدت الجدولة أو حُذف السجل أثناء النداء لا يعيد إنشاءه.
- `media_publish` الناجح (`publishSource=api`) أو `manualPublish=true` دليل نشر
  قاطع للتنظيف؛ غيرهما (`scan`) لا يُحذف ملفه إلا إذا أكدت Graph API وجود المنشور.
  فشل قراءة Graph أو رد "غير موجود" لغير القاطع → إعادة محاولة ثم `unverified`
  مع إبقاء الملف والملفات. `unverified` لا يُحذف معه شيء أبداً.

## التنظيف بعد النشر

- بعد تأكيد النشر (`verifying → cleaning`) ينتظر 5 ثوانٍ (`CLEANUP_DELAY_MS`)،
  يؤكد مرة أخرى، يحذف `reels/<id>.mp4` من R2، يفحص بـ`head`:
  - `False` (غاب): يحذف الغلاف `thumbs/<id>` (تحسين)، يكتب
    `cleanupR2Deleted=true` ثم يحذف `reels/<id>` ثم `schedules/<id>`.
  - `True` أو `None` (ما زال موجوداً أو تعذّر الفحص): لا تُحذف أي سجلات Firebase؛
    تُسجَّل `cleanupError` وتُعاد المحاولة (حتى `CLEAN_RETRY_LIMIT=10` ثم
    `published` مع `cleanupActive=false`).
- `_forget_reel` يحذف `reels/<id>` أولاً ويتوقف فوراً إن فشل، ثم يحذف
  `schedules/<id>`. هذا يمنع كتابة حالة التنظيف على سجل موعد محذوف فتُنشئ سجلاً
  جزئياً بلا `at`/`state`.
- `_delete_reel` (حذف المستخدم): يرفض 409 أثناء `publishing/verifying/cleaning`؛
  يحذف R2 (محاولتان) ولا يتابع إلا إذا أكد `_object_exists` أن الملف غاب
  (`False`)، وإلا يرد 503. لو فشل حذف السجلات بعد نجاح حذف R2 يرد 503 للمحاولة
  مجدداً.

## النشر والتحقق

- الـWorker يُنشر من GitHub Actions فقط عبر `.github/workflows/api.yml`
  (`Deploy Pigeon Reels API` → Run workflow). الخطوات: `uv sync` ثم تشغيل
  `docs/tools/publish_smoke.py` ثم إنشاء bucket `water` (يُتجاهل إن وُجد) ثم
  `uv run pywrangler deploy` ثم ضبط سر `IG_ACCESS_TOKEN`.
- الأسرار المطلوبة في المستودع:

  | السر | من أين |
  | --- | --- |
  | `CLOUDFLARE_ACCOUNT_ID` | Cloudflare Dashboard → Workers & Pages → Account ID |
  | `CLOUDFLARE_API_TOKEN` | API Token بصلاحيات **Workers Scripts: Edit** و **R2: Edit** |
  | `IG_ACCESS_TOKEN` | توكن إنستغرام طويل الأمد بصلاحية `instagram_content_publish` |

  بديل للـAPI Token: `CLOUDFLARE_EMAIL` + `CLOUDFLARE_API_KEY` (Global API Key).
- متغيرات `wrangler.jsonc`: `FIREBASE_DB`، `IG_USER_ID`، `PUBLIC_BASE_URL`.
  `IG_ACCESS_TOKEN` ليس في الملف.
- اختبار المحاكاة المحلي (بدون شبكة، Firebase/R2/Graph وهمية):

  ```bash
  # من جذر المشروع
  python docs/tools/publish_smoke.py
  # أو من backend/
  uv run python ../docs/tools/publish_smoke.py
  ```

  يغطي: السلسلة الكاملة حتى حذف السجلات، الحذف من التطبيق ورفضه أثناء النشر،
  تشغيلين متزامنين لا ينشران مرتين، إبقاء الملف عند `unverified`، النشر الآن،
  إعادة الترتيب، ورفض الترتيب أثناء النشر، وتنظيف `publishing` الناجح رغم خطأ
  قراءة Graph.
- مطلوب تفعيل R2 من لوحة Cloudflare أول مرة (خطة مجانية 10GB). فيديو الحد
  الأقصى 48MB.

## اختياري: قفل الـAPI

إذا أضفت سراً للـWorker باسم `API_TOKEN` فكل المسارات المحمية تحتاج ترويسة
`X-Api-Key` مطابقة، وتضبط نفس القيمة في التطبيق عبر `pigeon.archiveToken` وقت
البناء. بدون السر تبقى الخدمة مفتوحة لكنها تقبل روابط إنستغرام/تيك توك فقط
وبالحد الأقصى المذكور.
