# AutoDkCa 1.3.3 — kiểm chứng cuối

- Build cuối: `dist/AutoDkCa-1.3.3.apk`.
- SHA-256: `D3FFEF148A699F6F0B7E34942580A765EF460C1D8E38D14C80BBC1CC225F6C77`.
- Chữ ký certificate khớp AutoDkCa 1.3.2, nên cài đè giữ dữ liệu.
- 195 unit test, 35 Android test: 0 lỗi, 0 skipped.
- Lint app: 0 lỗi, 12 cảnh báo dependency/target/deprecated API.
- Cửa sổ timing thật trong test rate-limit:
  - cấu hình 1000 ms: `[839, 928, 976, 989]` ms, đúng `800..1000`.
  - cấu hình 1200 ms: `[1071, 1024, 1001, 1089]` ms, đúng `1000..1200`.
- Test rate-limit xác nhận giữ vùng và `navigation_count`, không gửi booking; không tự bấm nút Back của lịch.
- Test điều khiển xác nhận Start lặp không tạo session phụ, Pause không gửi dispatch, Resume không mở lại vùng đã xác minh và Stop/Start không bị cleanup cũ ghi đè.

Cập nhật trên điện thoại thật cần ADB online. Bản hiện tại máy thật vẫn là 1.3.2; bản 1.3.3 đã sẵn sàng cài đè khi thiết bị kết nối.

## Cách hoạt động

- ▶ chỉ tạo phiên khi chưa chạy; khi Pause thì tiếp tục chính phiên đó, giữ bước đang chờ. Ⅱ không hủy coroutine, ■ hủy startup/worker/sync và loại callback cũ. Start mới đợi cleanup phiên cũ xong trước khi bắt đầu.
- Thời gian Pause không tính vào timeout điều hướng, chờ đăng ký hoặc lịch luân phiên khu vực. Thanh điều khiển không bị ẩn khi gesture; tap tọa độ đang bị thanh che sẽ được bỏ qua để giữ nút Stop/Pause hoạt động.
- Nếu đã ở đúng lịch và vùng đã được xác minh, không gọi launcher hoặc chọn/Apply lại. Grab không hiển thị tên vùng trong cây lịch nên lần đầu chưa có bằng chứng vẫn kiểm tra checkbox theo cách chỉ đọc rồi Back. Cache chỉ sống trong tiến trình và cùng window; đổi filter/home/window hoặc reconnect Accessibility làm mất hiệu lực.
- Mặc định mới là 1000 ms; cấu hình người dùng đã lưu được giữ nguyên. Mỗi chu kỳ độc lập lấy `[max(150, interval−200), interval]` ms; ví dụ 1000 → 800–1000 và 1200 → 1000–1200. Không còn dùng phần trăm jitter để tính nhịp.
- Khi hiện thông báo tải quá thường xuyên, khoảng ngẫu nhiên không tăng. Chỉ bấm Close rõ ràng, không nhầm nút Back; nếu lịch vẫn hợp lệ thì quét cùng khoảng đã lấy mẫu. CAPTCHA/OTP/xác minh và kiểm package vẫn được giữ.
- Độ trễ thực tế còn phụ thuộc Android và ứng dụng đích; các số sample trên là chu kỳ đã chọn, không phải cam kết latency mạng.

## Chạy lại

```powershell
$env:ANDROID_SERIAL = 'emulator-5554'
.\gradlew.bat :app:testDebugUnitTest :simulator:installDebug :app:connectedDebugAndroidTest '-Pandroid.injected.device.serial=emulator-5554' --console=plain
```

Test overlay cần cấp quyền overlay cho app debug trước lượt test; không tính các test bị skip là đạt. Test kiểm Start trước khi Activity đã foreground từng báo lỗi giả; fixture đã sửa để chờ foreground như thao tác thực. Test tải chậm cũng đã bắt và giúp sửa việc Back nhiều lần thoát khỏi lịch.
