hosnyX - مشروع أندرويد (WebView يحمّل التطبيق من assets)

طريقة بناء الـ APK:
1) نزّل Android Studio (مجاني) وافتح هذا المجلد: File > Open > hosnyX-android
2) انتظر ما يخلص الـ Sync (يحتاج إنترنت أول مرة)
3) Build > Build Bundle(s) / APK(s) > Build APK(s)
4) الملف يطلع في: app/build/outputs/apk/debug/app-debug.apk ، انقله لجوالك وثبّته
   (فعّل "تثبيت من مصادر غير معروفة" لو طلب)

أو من سطر الأوامر:  ./gradlew assembleDebug

لتحديث التطبيق: بدّل app/src/main/assets/index.html بالنسخة الجديدة وابنِ من جديد.
