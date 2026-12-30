# تغییرات API برای تیم React | نسخهٔ 1.2.0

این راهنما تغییرات شاخهٔ `release` نسبت به `5821d67` را پوشش می‌دهد. شش مسیر جدید، اطلاعات تکمیلی کاربران و دو شکل پاسخ نزدیک‌ترین سرویس در این نسخه ارائه شده‌اند.

## اتصال به محیط تست داخلی

- آدرس پایهٔ API برابر `http://192.168.16.106:8083/api/v1` است. مسیرهای جدول‌ها نسبت به این آدرس هستند.
- [Swagger UI](http://192.168.16.106:8083/swagger-ui/index.html) و [OpenAPI روی سرور](http://192.168.16.106:8083/v3/api-docs) در شبکهٔ داخلی در دسترس‌اند. هنگام وارد کردن [نسخهٔ محلی OpenAPI](looq-openapi.json) آدرس سرور را به `http://192.168.16.106:8083` تغییر دهید.
- در `.env.local` فرانت مقادیر زیر را بگذارید و Vite را دوباره اجرا کنید.

```dotenv
VITE_USE_MOCK_API=false
VITE_API_BASE_URL=/api/v1
API_PROXY_TARGET=http://192.168.16.106:8083
```

بعد از ورود از هدر `Authorization: Bearer <accessToken>` استفاده کنید. برای بررسی نسخه، مقدار `info.version` در OpenAPI باید `1.2.0` باشد.

## تغییر لازم در React

برای کارت نزدیک‌ترین سرویس و نقشه این درخواست را بفرستید.

```http
GET /api/v1/restrooms/nearest?grouped=true&floorId=2&locationNumber=204&restroomPreference=ANY
```

فقط `grouped=true` برای انتخاب شکل جدید لازم است. بدون آن پاسخ طبق نسخهٔ قبلی آرایه است. پاسخ جدید شامل serverTime، sourceFloorId، sourceUnitNumber، available و alternatives است. هر دو لیست ترتیب سرور را حفظ می‌کنند. هر ردیف sameFloor، teamId، اطلاعات طبقه و موقعیت، accessible، نوع، وضعیت و زمان انتظار دارد. در نبود شمارهٔ واحد و locationNumber مقدار sourceUnitNumber برابر null است. زمان انتظار null یعنی زمان نامعلوم. برای درخواست دقیق، شناسهٔ سرویس و طبقهٔ همان سرویس را ارسال کنید.

## شش مسیر جدید

| مسیر | قرارداد |
|---|---|
| GET /tickets/me | آرایهٔ تیکت‌های خود کاربر از جدید به قدیم. id عددی است. reason، createdAt، resolvedAt، organizationId، code، name و status در پاسخ هستند. برای تیکت‌های قدیمی زمان تصمیم ثبت نشده و null می‌ماند. |
| GET /organizations/{orgId}/teams/{teamId} | همان فیلدهای ردیف واحد شامل id، organizationId، floorId، name، unitNumber، managerUserId و enabled. شناسهٔ مدیر برای برچسب نمایشی است. مجوزها را با managedTeamIds بررسی کنید. |
| PATCH /organizations/{orgId}/teams/{teamId} | name، unitNumber و enabled اختیاری‌اند. مدیر همان واحد، ادمین همان طبقه و سوپرادمین مجازند. تکرار شماره در طبقه با 409 و DUPLICATE_UNIT_NUMBER رد می‌شود. |
| PATCH /admin/organizations/{orgId} | فقط سوپرادمین. name، description و enabled اختیاری‌اند. ارسال null برای description آن را پاک می‌کند. حذف کلید مقدار قبلی را حفظ می‌کند. |
| PATCH /organizations/{orgId}/floors/{floorId} | فقط سوپرادمین. name، floorNumber و enabled اختیاری‌اند. خطای شمارهٔ تکراری DUPLICATE_FLOOR_NUMBER است. |
| GET /reservations/{id}/feedback | صاحب نوبت reservationId، rating، issueCategories، comment و createdAt را می‌گیرد. خطای 404 با FEEDBACK_NOT_FOUND یعنی فیدبک قابل نمایش وجود ندارد. فرم ثبت را فقط برای نوبت تکمیل‌شدهٔ خود کاربر نمایش دهید. |

هر سه PATCH شیء به‌روزشده را برمی‌گردانند. در صورت وجود نوبت IN_USE در محدوده، غیرفعال‌سازی با RESTROOM_IN_USE و در صورت وجود READY یا WAITING با MAINTENANCE_CONFLICT رد می‌شود. هر دو 409 هستند. ابتدا فهرست را تازه‌سازی کنید. غیرفعال‌سازی، رکوردها یا تاریخچه را حذف نمی‌کند.

## فهرست‌ها و مجوزها

- GET /organizations یک آرایه می‌دهد. برای جست‌وجو در نام یا کد از `?search=North` استفاده کنید. سوپرادمین سازمان‌های غیرفعال را هم می‌بیند.
- فهرست طبقه‌ها و واحدها آرایه است. فهرست سرویس‌های سازمان `?floorId=2` را اعمال می‌کند و teamName هم دارد. این فهرست‌ها صفحه‌بندی نمی‌شوند و page و size محدودیت ۱۰۰ ردیفی ایجاد نمی‌کنند. enabled سازمان، طبقه و واحد بولی است.
- GET /admin/users بدون پارامتر آرایه و با page یا size صفحه می‌دهد. ENABLED کاربر عدد 0 یا 1 است. platformRole، floorAdminFloorIds، managedTeamIds، membershipStatus، organizationName و teamName در هر دو حالت موجودند.
- GET /admin/feedback صفحه‌بندی‌شده و از جدید به قدیم است. هر ردیف شامل reservationId، restroomId، floorId، rating، issueCategories، comment و createdAt است.
- در نبود floorId، عضو بدون واحد از اولین طبقهٔ فعال به ترتیب floorNumber استفاده می‌کند. اگر سازمان طبقهٔ فعال ندارد، خطای 404 با FLOOR_NOT_FOUND می‌گیرد. درخواست عضویت با `{"teamId":null}` حتی پیش از ایجاد طبقه مجاز است.
- سوپرادمین بدون عضویت می‌تواند برای هر طبقهٔ فعال floorId را در dashboard، events و restrooms/nearest بفرستد. برای رزرو، عضویت فعال لازم است. محدودیت اتاق اختصاصی در پیشنهادها و داشبورد برقرار است.
- PATCH /reservations/{id}/preference مقدار requestedRestroomId را حفظ می‌کند. ترجیح ناسازگار با نوع اتاق قابل ثبت نیست.
- داشبورد همان قرارداد قبلی با teamId سرویس، صف کلی، activeReservation، زمان‌های انتظار ANY، IRANIAN و WESTERN، و waitingTimeUncertain را دارد. فیلدهای ردیف سرویس در RoomView فایل OpenAPI آمده‌اند.

## SSE

رویدادهای موجود عبارت‌اند از DASHBOARD_UPDATED، HEARTBEAT، RESTROOM_STATUS_CHANGED، RESERVATION_CREATED، RESERVATION_PREFERENCE_CHANGED، RESERVATION_READY، RESERVATION_STARTED، RESERVATION_COMPLETED، RESERVATION_CANCELED، RESERVATION_EXPIRED، RESERVATION_EXTENDED، RESERVATION_ENDING_SOON، RESERVATION_REALLOCATED و RESTROOM_OVERTIME. دو هشدار زمان از سمت سرور و روی اتصال اصلی کاربر ارسال می‌شوند. در تغییر طبقه اتصال اصلی را باز نگه دارید. برای resyncRequired=true اطلاعات همان طبقه را دوباره بخوانید.
