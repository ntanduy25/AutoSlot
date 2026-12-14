# Gói cài release và kết quả kiểm tra bảo mật — 15/11/2026

## Chẩn đoán trên điện thoại

- Thiết bị: realme RMX3350, Android 13/API 33.
- APK AutoDkCa cũ đã cài thành công. File APK đọc lại từ điện thoại khớp SHA-256 với file đã gửi (`A61E4501…`).
- Simulator bản debug bị trình cài realme hiện “Unverified app”, “Unverified developer identity”, “Unknown signature source”; ADB kết thúc với `Failure [-99]`. Không coi `-99` là lỗi chữ ký APK khi chưa có bằng chứng tương ứng.
- Đã cập nhật **AutoDkCa 1.3.1, versionCode 7** thành công, `lastUpdateTime` trên máy là 15/11/2026 19:38:50.
- Lượt cài simulator release chưa xác nhận hoàn tất: điện thoại chuyển sang màn hình khóa/tắt màn hình. Cần mở khóa và kiểm tra thông báo hiện tại để biết bước cài tiếp theo.

## Thay đổi gói cài

1. Simulator có release riêng `1.0.1`/code 2, `isDebuggable=false`, `isJniDebuggable=false`, ký bằng khóa AutoDkCa hiện có. Tác vụ đóng gói từ chối thiếu khóa, không tự dùng debug key.
2. AutoDkCa giữ nguyên package và certificate để cập nhật không phải gỡ ứng dụng/xóa dữ liệu; version tăng lên 1.3.1/code 7.
3. Metrics simulator yêu cầu custom permission `com.autoregistershift.simulator.permission.READ_METRICS` với protectionLevel `signature`. App cùng signer phải khai báo uses-permission; ứng dụng/shell khác bị từ chối. Các API ghi của provider vẫn bị từ chối.
4. Simulator không khai báo quyền Internet, vị trí, SMS, danh bạ hoặc bộ nhớ ngoài; bổ sung icon và quy tắc loại trừ toàn bộ backup/cloud/device-transfer.
5. Không đổi thiết lập xác minh APK/Play Protect hoặc đánh dấu giả nguồn cài đặt. Không thêm khả năng né bước xác minh danh tính của thiết bị.

## Artifact và kiểm chứng

| Artifact | SHA-256 |
|---|---|
| `dist/AutoDkCa-1.3.1.apk` | `DCDAE56CEF83B5D7CF8609848593A28B25FAF9009677C8B2A45BD6EE0EDC8590` |
| `dist/ShiftBookingSimulator-1.0.1-release.apk` | `656063B7975B81C0980035D6D394F8F6BC49FE76AF8CCD259A9B9096C95FC72C` |

- Cả hai APK qua `apksigner verify`, có APK Signature Scheme v2 và v3; cùng certificate SHA-256 `635d0c0ec060a11d37403150fc106bf7f82963a41e9ba9b8b698374ee0e30971`.
- `aapt dump badging` xác nhận không có `application-debuggable` ở cả hai file phân phối.
- `zipalign -c -p 4` thành công với cả hai.
- Build AutoDkCa và simulator release thành công. Lint app chính 0 error/10 warning về target/dependency; lint simulator release 0 error/1 warning về target SDK.
- Kiểm tra âm tính qua `adb shell content query` trên emulator bị Android từ chối đọc metrics với `SecurityException` đúng permission yêu cầu.
- 4/4 Android pipeline/permission test qua trên emulator API 36: normal, network_once, full và signature permission. Lượt đầu lỗi vì emulator chưa khởi động xong; lượt sau bị hộp thoại System UI ANR che màn hình. Sau khi xử lý trạng thái emulator, lượt cuối BUILD SUCCESSFUL (1 phút 16 giây). Các lỗi môi trường trước đó không được tính là test đạt.

## Cài và xác nhận trên máy

Dùng hai APK release ở trên cho điện thoại, không dùng file `ShiftBookingSimulator-20261115.apk` cũ vì đó là bản debug.

```powershell
adb -s <serial> install -r dist/AutoDkCa-1.3.1.apk
adb -s <serial> install -r dist/ShiftBookingSimulator-1.0.1-release.apk
```

Giữ điện thoại mở khóa để xem xác nhận của trình cài. Nếu vẫn hiện yêu cầu nhà phát triển chưa xác minh, cần hoàn thành quy trình xác minh/phân phối được nền tảng chấp nhận hoặc xem xét trên giao diện chính thức của thiết bị. Chỉ đổi certificate, target SDK hoặc tên package không chứng minh danh tính nhà phát triển. Chưa có chứng cứ cảnh báo realme quan sát được do cùng cơ chế với chương trình Android developer verification; không đồng nhất hai cơ chế này.

Tài liệu tham chiếu của Android: https://developer.android.com/developer-verification và https://developer.android.com/studio/publish/app-signing . Quy trình xác minh tài khoản/danh tính yêu cầu chủ tài khoản; không thể hoàn tất bằng sửa mã nguồn APK.

Chứng cứ local: `app/build/security-release/` (APK đang cài trước cập nhật, UI dump và tài liệu chính thức đã tải). Không chứa khóa riêng hoặc mật khẩu ký.
