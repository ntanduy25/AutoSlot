# AutoDkCa 1.3.2 — kiểm tra thanh nổi và chạy trên điện thoại

Thiết bị thực: realme RMX3350, Android 13, ngày 15/11/2026. Giữ package và khóa ký AutoDkCa; bản cập nhật không yêu cầu gỡ app.

## Nguyên nhân đã xác nhận

- Điện thoại bật chế độ mô phỏng nhưng chưa chọn khu vực nào. Start yêu cầu ít nhất một khu vực khả dụng; đã cấu hình khu vực thử và chạy thành công.
- Grab thực tế có action home là **Lịch**, rồi **Giờ vàng**. Màn hình chọn vùng dùng checkbox và nút **Áp dụng**, không giống màn hình một chạm trong simulator.
- Nhãn vùng thật nằm trong `job_board_filter_address`, cạnh một nhãn khoảng cách. Việc đọc cả row làm nhầm dữ liệu hoặc từ chối row đa nhãn.
- Sau Áp dụng, lịch thật không hiển thị tên khu vực. Bản sửa chỉ tin bộ lọc sau khi quét xác minh đúng một checkbox và xác nhận đã trở lại lịch.

## Thay đổi

- Thanh nổi nằm ngang 196 × 52 dp, chỉ **▶ / Ⅱ / ■ / đồng hồ**, không chữ, không tiêu đề, không counters hoặc tiện ích phụ. Vùng chạm mỗi icon 44 × 44 dp, vẫn giữ mô tả cho Trợ năng.
- Đồng hồ mở ô nhập số 150–5000 ms và preset 200/500/1000; ✓ áp dụng, × hủy. Giữ một icon rồi kéo để di chuyển, không kích hoạt thao tác.
- Điều hướng Grab nhận đúng tab Lịch, danh sách `rv_zone_filters`, tên vùng, checkbox và CTA Áp dụng. Đồng bộ chỉ đọc và cuộn; chọn vùng chỉ áp dụng sau xác minh singleton trên toàn bộ danh sách.
- Khi rời ứng dụng/Resume, xác minh lại vùng; không dùng khu vực từ phiên cũ.
- Báo lỗi Start qua toast khi thiếu lựa chọn, lỗi điều hướng hoặc quyền thay vì menu không có phản hồi.

## Kết quả đã quan sát trên điện thoại

1. Bật Trợ năng AutoDkCa và quyền overlay đã có. Không đổi quyền của app auto-click khác.
2. Chọn fixture Hải Châu trên simulator, bấm Bắt đầu: app tự đi qua lịch và đăng ký bốn ca 07–10, 10–14, 14–17, 17–21. Log simulator có bốn `result=booked`, mỗi submit `duplicate=false`.
3. Mở thanh icon mới và popup đồng hồ trên realme; nhập **850 ms**, bấm ✓; dashboard hiển thị **850 ms**.
4. Tắt chế độ mô phỏng, chạy **Đồng bộ khu vực Giờ vàng** thật: tự mở Grab, vào bộ lọc, cuộn danh sách và lưu **10 vùng**. UI của tool hiển thị đầy đủ các vùng khả dụng, chưa tự chọn vùng thật thay người dùng.
5. Không tạo đăng ký thật trên Grab trong kiểm tra này; trang lịch quan sát lúc kiểm tra báo chưa có cuốc. Phần đăng ký được kiểm chứng qua simulator trên chính điện thoại.

Các vùng đọc được: DANANG_GIOVANGTANBINH, Huế_Khu 1, Huế_Khu 2, Khu Vực_TP.Hội An, Khu Vực_TP.Quảng Ngãi, QUANGNAM_GIOVANGTANBINH, QUANGNGAI_GIOVANGTANBINH, THUATHIENHUE_GIOVANGTANBINH, Đà Nẵng_Khu 1, Đà Nẵng_Khu 2. Đây là snapshot từ tài khoản/thiết bị tại lúc đồng bộ, không hard-code vào database.

## Kiểm thử

- **171 unit tests qua**; có fixture vùng Grab chỉ giữ subtree danh sách (không thông tin hồ sơ/định danh tài khoản).
- **25 Android tests qua**, 0 skipped/0 failed trên emulator. Gồm test thời gian custom/preset, bốn icon/kích thước và long-press drag không mở editor; pipeline normal/network/full và SQLite/UI hồi quy.
- Build Debug/AutoDkCa và lint qua. Cảnh báo dependency/target và API deprecated không bị che bằng baseline mới.
- Sau điều chỉnh kích thước glyph bằng FIT_CENTER, build/lint qua và chạy lại 3/3 test thanh nổi thành công, không skip. APK cuối đã cài lên realme; SHA-256 `1635DF79B9D7EF8801BABCFAF35134AC909A203C191E3E22B3A62CC8D63CC35E`. Ảnh kiểm tra cuối: `app/build/autodkca-final-icons.png`. Trạng thái bàn giao: Stop, dry-run tắt, 850 ms, bốn ca được chọn, catalog thật 10 vùng và chưa chọn vùng thật.

## Cách dùng sau cập nhật

APK: `dist/AutoDkCa-1.3.2.apk`.

- Chạy thật: tắt **Chạy thử**, chọn vùng thật đã đồng bộ và ca cần đăng ký; bấm ▶ trên thanh nổi. Nếu chưa chọn vùng, tool sẽ báo để chọn trước.
- Chạy mô phỏng: bật **Chạy thử**, chọn vùng fixture rồi ▶. Lịch sử đã xử lý được giữ; reset simulator không tự xóa lịch sử chống trùng của tool.
- Chạm đồng hồ để đổi tốc độ; giữ icon rồi kéo để đặt thanh vào mép màn hình.
- ■ dừng, Ⅱ tạm dừng; phiên thao tác không tiếp tục nếu package/thiết bị không sẵn sàng.

Giới hạn: nếu người dùng tự thay đổi filter bên trong Grab và màn hình đó không được quan sát, cần Pause/Resume để xác minh lại. UIA `uiautomator dump` có thể tạm chiếm kết nối Accessibility khi chẩn đoán; vì vậy các lượt chạy thật được quan sát bằng ảnh màn hình/log riêng, không dump trong lúc agent đang chạy.
