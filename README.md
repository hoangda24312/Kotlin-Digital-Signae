# SignageTV v2.0 (Android TV / Box Kotlin)

## 6 nâng cấp chính trong bản v2.0
1. **Giờ chuẩn từ Server + Múi giờ tổ chức (`ServerClock.kt`, `ScheduleLogic.kt`)**:
   - Đọc header HTTP `Date` từ mọi phản hồi Supabase + `server_time_ms` trong `get_device_runtime_config`.
   - Neo theo `SystemClock.elapsedRealtime()` nên box rẻ mất điện hoặc sai giờ máy (2015/1970) vẫn chạy đúng lịch.
2. **Tự mở lại sau tắt nguồn hoặc crash (`BootReceiver.kt`, `KeepAliveService.kt`, `CrashHandler.kt`)**:
   - `BootReceiver` lắng nghe `BOOT_COMPLETED`, `LOCKED_BOOT_COMPLETED`, `QUICKBOOT_POWERON`, `MY_PACKAGE_REPLACED`.
   - `KeepAliveService` + `AlarmManager` dự phòng vượt hạn chế Android 10+.
   - `SignageTV` khai báo `CATEGORY_HOME` để có thể đặt làm Launcher mặc định trên TV Box.
   - `CrashHandler` ghi lỗi đồng bộ xuống đĩa và tự mở lại app (có chống crash-loop >= 3 lần/60s).
3. **Không méo video (`MainActivity.kt`, `activity_main.xml`, `web/index.html`)**:
   - Bỏ `resize_mode="fill"`. Cho chọn `fit` (giữ tỉ lệ + viền đen) hoặc `zoom` (cắt đều lấp đầy).
4. **Xem lỗi từ xa (`ErrorReporter.kt`, `SupabaseApi.kt`)**:
   - Gửi thêm `p_last_error` trong `device_heartbeat` mỗi 60s.
5. **Cập nhật APK từ xa OTA (`OtaUpdater.kt`)**:
   - Kiểm tra `version_code`, tải APK về cache, đối chiếu SHA-256, tự cài im lặng (Device Owner) hoặc qua `FileProvider`.
6. **Chia tải mạng 50 TV (`Resolver.kt`, `MainActivity.kt`)**:
   - Chờ jitter ngẫu nhiên (tối đa 45s khi đổi lịch ngầm hoặc OTA) và lệch nhịp hỏi lịch ±5s.

## Cài đặt nhanh
1. Chạy file `supabase/migration_v2_upgrades.sql` trong SQL Editor của Supabase.
2. Mở dự án trong Android Studio, kiểm tra `local.properties` có `SUPABASE_URL` và `API_KEY`.
3. Build APK: `./gradlew assembleRelease`.
