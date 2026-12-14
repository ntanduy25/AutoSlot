# Auto Register Shift

Ứng dụng Android chạy hoàn toàn cục bộ, dùng `AccessibilityService` để hỗ trợ người dùng đăng ký ca trên thiết bị của chính họ. Ứng dụng không có quyền Internet, không tải ảnh màn hình/dữ liệu lên máy chủ, không cần root và không dùng ADB sau khi cài.

> **Giới hạn an toàn:** ứng dụng dừng khi nhận diện CAPTCHA, OTP hoặc bước xác minh danh tính. Dự án không có mã vượt xác minh, không đổi dấu vết thiết bị và không đọc/lưu mật khẩu. Biến thiên nhịp/thao tác chỉ có giới hạn, chỉ rút ngắn thời gian người dùng chọn và không bao giờ vượt chu kỳ quét. Hãy kiểm tra điều khoản sử dụng của ứng dụng mục tiêu trước khi bật tự động hóa.

## Chọn ca và khu vực Giờ vàng

Ứng dụng hỗ trợ chọn nhiều ca `07:00–10:00`, `10:00–14:00`, `14:00–17:00`, `17:00–21:00`; đồng bộ khu vực vào SQLite; preset tải 200/500/1000 ms hoặc nhập số 150–5000 ms. Bấm Bắt đầu sẽ tự mở lịch và xử lý các cặp vùng/ca đã chọn.

- [Kiến trúc 4 agent, schema, hướng dẫn Local Test Mode và kết quả kiểm chứng](docs/BOOKING_SYSTEM.md).
- [Ứng dụng mô phỏng và fixture lỗi mạng/ca đầy](simulator/README.md).
- APK cài trên điện thoại: `dist/AutoDkCa-1.3.3.apk`; simulator release: `dist/ShiftBookingSimulator-1.0.1-release.apk`. Xem [ghi chú bảo mật và cài đặt](docs/SECURITY_RELEASE.md); không dùng simulator debug để bàn giao cho điện thoại.

Cách thử: cài cả hai APK → bật Trợ năng cho AutoDkCa → bật **Chạy thử trên ứng dụng mô phỏng** → **Đồng bộ khu vực Giờ vàng** → quay lại tool chọn ca và vùng → **Bắt đầu**. Danh sách khu vực thật chỉ được đọc khi đồng bộ trên ứng dụng mục tiêu đã cài/đăng nhập; khu vực trong simulator là fixture.
## Công nghệ

- Kotlin, Jetpack Compose, Material 3
- Tổ chức theo các lớp `ui`, `automation`, `service`, `data`, `model`
- Android Gradle Plugin 8.7.3, Gradle 8.9, Java 17
- Min SDK 26 (Android 8.0), Compile/Target SDK 35
- DataStore Preferences
- Kotlin Coroutines, một automation job duy nhất

## Chức năng chính

- Chọn package từ danh sách ứng dụng có launcher hoặc nhập package thủ công.
- Tìm phần tử theo text/content description, đi lên node cha clickable, sau đó mới dùng tọa độ dự phòng.
- Nhận diện thẻ ca bằng giờ 24h, ví dụ `17:00–21:00`.
- Máy trạng thái hữu hạn, timeout, debounce click, giới hạn click/refresh mỗi phút.
- Cooldown và lịch sử trạng thái ca để tránh click trùng.
- Foreground service với notification Pause/Stop.
- Dashboard chính hiển thị chu kỳ quét đang dùng, trạng thái chạy và ba bộ đếm ngay đầu màn hình.
- Thanh nổi gọn chỉ có 4 icon: Chạy, Tạm dừng, Dừng và Đồng hồ. Chạm đồng hồ để nhập 150–5000 ms hoặc chọn preset 200/500/1000; giữ icon rồi kéo để di chuyển. Không hiển thị chữ hoặc counters trên thanh.
- Overlay kéo dấu `⠿` để lưu tọa độ theo tỉ lệ màn hình.
- Nhật ký cục bộ: lọc, sao chép, xóa và xuất TXT.
- Dừng click khi màn hình tắt/khóa, đổi ứng dụng, sai màn hình hoặc mất Accessibility.
- Chế độ ngân hàng dừng automation, foreground service, nút nổi và tự tắt Accessibility của ứng dụng.
- Chu kỳ quét chỉnh được từ 150 đến 5000 ms. Ngân sách một vòng quét gồm vuốt + chờ ổn định + chờ dữ liệu; thời gian vuốt tự rút gọn nếu chu kỳ quá ngắn. Đây là thời gian do ứng dụng lập kế hoạch; lịch xử lý và callback gesture của Android có thể làm thời gian thực tế dài hơn.
- Chu kỳ mặc định 1000 ms; mỗi lần tải chọn trong khoảng cố định `[max(150, chu kỳ − 200), chu kỳ]`: 1000 → 800–1000 ms, 1200 → 1000–1200 ms. Khoảng này luôn áp dụng, độc lập tùy chọn biến thiên thao tác. Thông báo tải quá thường xuyên không làm tăng thời gian chờ của các lần tải sau.
- Xử lý lần lượt các ca đang hiển thị trước khi làm mới để không cuốn mất ca; sau khi Back, tool chờ danh sách thật sự sẵn sàng (tối đa 800 ms) rồi mới kết luận còn ca hay không. Khóa nhận diện ca bỏ số chỗ còn lại nên ca không bị coi là mới ở mỗi vòng quét.
- Accessibility event đánh thức engine ngay khi ca mới xuất hiện; debounce sự kiện 8 ms, ổn định nội dung ưu tiên 30 ms và click debounce 60 ms.

## Cấu trúc

```text
app/src/main/java/com/autoregistershift/
├── MainActivity.kt
├── AutoRegisterApplication.kt
├── automation/       # Engine, FSM, node/gesture/result detector, safety limits
├── data/             # Settings, log và shift history dùng DataStore
├── model/            # AppSettings, CoordinatePoint, ShiftInfo, LogEntry
├── service/          # Accessibility, foreground, floating/capture overlay
├── ui/               # Main, Settings, Coordinate Setup, Log
└── util/             # Regex giờ, đổi tọa độ, kiểm tra package
```

## Mở và build bằng Android Studio

1. Cài Android Studio có JDK 17 và Android SDK Platform 35.
2. Chọn **Open** và mở thư mục chứa file `settings.gradle.kts`.
3. Chờ Gradle Sync hoàn tất.
4. Chọn một điện thoại Android 8.0 trở lên rồi Run, hoặc chọn **Build > Build APK(s)**.

Build bằng terminal:

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew assembleRelease
```

Trên Windows PowerShell:

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
```

APK đầu ra:

- Debug: `app/build/outputs/apk/debug/app-debug.apk`
- Release: `app/build/outputs/apk/release/app-release-unsigned.apk` khi chưa cấu hình ký; khi có cấu hình ký riêng, đầu ra là `app-release.apk`.
- Bản phân phối đã đổi tên: `dist/AutoRegisterShift-v1.3.0.apk`
- Bản riêng **AutoDkCa**: `dist/AutoDkCa-1.3.0.apk` (xem mục dưới)

### Bản riêng AutoDkCa

Build type `autodkca` tạo một APK độc lập, cài song song với bản chính:

```bash
./gradlew assembleAutodkca
cp app/build/outputs/apk/autodkca/app-autodkca.apk dist/AutoDkCa-1.3.0.apk
```

- Tên hiển thị: **AutoDkCa** (gói `com.autoregistershift.autodkca`), nhãn Trợ năng là **AutoDkCa – Trợ năng**.
- Ký bằng keystore riêng `keystore/autodkca.jks` (alias `autodkca`) nên chữ ký khác hoàn toàn bản debug/release và không đè lên bản đã cài.
- `keystore/` và `dist/` nằm trong `.gitignore`. Giữ nguyên `keystore/autodkca.jks` để cập nhật bản AutoDkCa đã cài; không tạo khóa thay thế cho cùng bản phân phối.
- Cấu hình ký đọc từ `keystore/autodkca.properties` hoặc các biến môi trường `AUTODKCA_STORE_FILE`, `AUTODKCA_STORE_PASSWORD`, `AUTODKCA_KEY_ALIAS`, `AUTODKCA_KEY_PASSWORD`. Biến môi trường được ưu tiên.
- Thiếu khóa hoặc cấu hình ký AutoDkCa sẽ làm tác vụ đóng gói thất bại; không tự đổi sang chữ ký debug. Các tác vụ unit test và build Debug vẫn dùng được khi không có cấu hình phân phối.

Cấu hình riêng có bốn trường sau (dùng giá trị của khóa đã có):

```properties
storeFile=keystore/autodkca.jks
storePassword=<private value>
keyAlias=<existing alias>
keyPassword=<private value>
```

Bản `release` đọc cùng định dạng từ `keystore/release.properties` hoặc `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. Khi chưa có cấu hình ký đầy đủ, build tạo artifact **chưa ký**, chưa thể cài trực tiếp. Các bản release cài thử trước đây đã ký bằng debug key: để cập nhật chúng phải cấu hình đúng khóa/chữ ký ban đầu; đổi cấu hình ký không làm APK tự tương thích. Không commit keystore hoặc mật khẩu.

### Cài APK đã tải về

1. Tải file `AutoRegisterShift-v1.3.0.apk` bằng trình duyệt hoặc mở file trong ứng dụng **Tệp của bạn**.
2. Nếu Android hỏi, mở **Cài đặt > Cài ứng dụng không xác định** và chỉ cho phép trình duyệt/ứng dụng Tệp đang dùng cài APK.
3. Nhấn **Cài đặt**. Bản 1.3.3 có `versionCode = 9`; chỉ có thể cài đè giữ cấu hình khi package và chữ ký trùng bản đã cài. Kiểm tra cấu hình ký trước khi phân phối. Với `AutoDkCa-1.3.0.apk`, ứng dụng hiện tên **AutoDkCa**, cần bật Trợ năng cho **AutoDkCa – Trợ năng** và cấu hình lại từ đầu (dữ liệu của bản chính không dùng chung).
4. Nếu báo **Ứng dụng chưa được cài đặt**, hãy gỡ bản có chữ ký khác (thường là bản do nguồn khác build), rồi cài lại APK này. Việc gỡ ứng dụng sẽ xóa cấu hình cục bộ, nên chỉ làm khi thật sự có lỗi chữ ký.

Android luôn yêu cầu người dùng xác nhận cài APK và có thể yêu cầu bật **Cài ứng dụng không xác định**. Ứng dụng không thể và không được phép tự bỏ qua bước bảo vệ này.

## Cấp quyền lần đầu

1. Mở **Auto Register Shift**.
2. Nhấn **Cấp quyền Trợ năng**.
3. Trong phần Trợ năng, chọn **Auto Register Shift – Trợ năng**, đọc mô tả rồi bật.
4. Quay lại, nhấn **Cấp quyền nút nổi** và cho phép hiển thị trên ứng dụng khác.
5. Android 13 trở lên: nhấn **Cấp quyền thông báo** để notification của foreground service hiển thị đầy đủ.

Ứng dụng chỉ khai báo Trợ năng, foreground service, overlay, notification và rung. Không yêu cầu danh bạ, SMS, vị trí, bộ nhớ hoặc Internet.

## Chế độ ngân hàng và chuyển khoản

Trước khi mở ứng dụng ngân hàng:

1. Trên nút nổi, nhấn **Ngân hàng • Tắt tool và Trợ năng**; hoặc mở Auto Register Shift, vào **An toàn khi chuyển khoản** và nhấn **Tắt tool và vào chế độ ngân hàng**.
2. Xác nhận. Ứng dụng sẽ hủy job tự động hóa, dừng foreground service, gỡ nút nổi và tự tắt Accessibility của Auto Register Shift.
3. Nếu ngân hàng vẫn chặn, nhấn **Thu hồi quyền nút nổi nếu ngân hàng vẫn chặn**, rồi tắt **Cho phép hiển thị trên ứng dụng khác**. Một số ngân hàng kiểm tra cả quyền overlay đã được cấp dù không còn lớp phủ đang chạy.
4. Tắt Accessibility/lớp phủ của các ứng dụng auto-click khác nếu chúng vẫn đang bật. Auto Register Shift chỉ có thể tự tắt dịch vụ của chính nó.
5. Hoàn tất chuyển khoản rồi mới bật lại quyền Trợ năng và nút nổi để chạy tool.

Vì giới hạn bảo mật của Android, ứng dụng có thể tự dừng dịch vụ Accessibility của chính nó nhưng không thể tự thu hồi quyền overlay hoặc tắt Accessibility của ứng dụng khác. Nút mở đúng trang cài đặt đã được cung cấp để người dùng thao tác minh bạch.

## Chọn và cấu hình ứng dụng mục tiêu

1. Mở **Cài đặt**.
2. Nhấn **Chọn từ ứng dụng đã cài** hoặc nhập package, ví dụ `com.example.shiftapp`.
3. Sửa các nhóm chuỗi nhận diện. Mỗi dòng là một chuỗi độc lập; không cần chỉ dùng một cụm từ.
4. Điều chỉnh timing và giới hạn an toàn nếu giao diện mục tiêu tải chậm.
5. Nhấn **Lưu**, rồi dùng **Kiểm tra** ở màn hình chính.

Nên cung cấp ảnh/video của bốn trạng thái để tinh chỉnh chính xác các chuỗi:

- Danh sách chưa có ca.
- Danh sách có ca.
- Trang chi tiết.
- Thông báo đăng ký thành công.

## Cấu hình tọa độ

Tọa độ chỉ là phương án dự phòng sau Accessibility text/content description.

1. Cấp quyền nút nổi và chọn package mục tiêu.
2. Mở **Điểm click**.
3. Chọn điểm, nhấn **Đặt**. Ứng dụng mục tiêu sẽ được mở và một overlay xuất hiện.
4. Kéo dấu `⠿` tới vị trí mong muốn rồi nhấn **Lưu**.
5. Dùng **Thử** khi ứng dụng mục tiêu đang ở foreground. Click thử bị từ chối nếu package hiện tại không đúng.
6. Dùng **Đặt lại** để quay về giá trị mặc định.

Ứng dụng lưu `xRatio = x / screenWidth` và `yRatio = y / screenHeight`, sau đó tính lại tọa độ thật theo kích thước màn hình hiện tại.

## Chạy thử an toàn

1. Đặt `maxRegistrations = 1`, bật **Dừng sau khi đăng ký thành công** và dùng timing dài hơn khi thử lần đầu.
2. Đồng bộ khu vực Giờ vàng, quay lại tool và chọn ít nhất một khu vực khả dụng cùng một ca; nên thử bằng simulator trước.
3. Nhấn **Bắt đầu**; tool tự mở ứng dụng, vào lịch và khu vực đã chọn.
4. Quan sát notification/nút nổi. Nút **Stop** hủy automation job và ngăn mọi click kế tiếp.
5. Mở **Nhật ký** để kiểm tra từng chuyển trạng thái.

Khi người dùng đổi ứng dụng, khóa màn hình hoặc gặp giao diện hệ thống, engine chuyển sang chờ và không click. Gesture đã được Android nhận trước đúng thời điểm nhấn Stop không thể bị hệ điều hành thu hồi, nhưng callback chờ và mọi gesture/click tiếp theo đều bị hủy.

## Kết quả đăng ký và cấu hình đang chạy

- Chỉ ghi nhận thành công hoặc hết chỗ khi có bằng chứng nhận diện rõ. Trở về danh sách, nút còn hiện hoặc một hộp thoại bất kỳ không được coi là xác nhận kết quả.
- Không bấm lại chỉ vì nút đăng ký còn hiện. Retry yêu cầu lỗi mạng rõ ràng, kiểm tra phản hồi mới và áp dụng giới hạn đã đặt.
- Chu kỳ quét và chế độ 24/7 có thể cập nhật trong lúc chạy. Các lựa chọn đăng ký còn lại áp dụng ở lần Start tiếp theo; dừng rồi bắt đầu lại sau khi thay đổi.
- Stop/Pause gỡ cờ giữ màn hình sáng của overlay; overlay vẫn có thể dùng để bắt đầu lại. Draft cấu hình và baseline để ghép với thay đổi đồng thời được giữ qua việc tạo lại Activity.

## Kiểm thử

Unit test bao phủ:

- Chuyển trạng thái và timeout.
- Đổi tọa độ tỉ lệ.
- Regex giờ 24h.
- Cooldown/tránh trùng.
- Retry và stop token khẩn cấp.
- Cây Accessibility giả cho: không có ca, một/nhiều ca, nút đăng ký, ca đầy, thành công, lỗi mạng, loading kéo dài và đổi package.

Chạy:

```bash
./gradlew testDebugUnitTest
```

## Ghi chú tương thích

- Một số ứng dụng dựng UI bằng canvas/WebView và không cung cấp cây Accessibility hữu ích; khi đó cần cấu hình điểm dự phòng.
- Text thực tế có thể khác theo phiên bản/ngôn ngữ của ứng dụng mục tiêu; hãy cập nhật danh sách nhận diện.
- Chính sách Android/nhà sản xuất có thể dừng service khi tối ưu pin quá mạnh. Foreground notification giúp phiên chạy minh bạch nhưng không cố né cơ chế hệ thống.

## Audit và kiểm chứng

Xem [báo cáo audit ngày 15/11/2026](docs/AUDIT_REPORT.md) để đọc luồng nghiệp vụ, lỗi đã sửa, kết quả unit/Android test và giới hạn kiểm chứng trước phát hành.

## Kiểm tra trên điện thoại và thanh nổi

Xem [bản sửa 1.3.2 và kết quả chạy trên realme](docs/DEVICE_OVERLAY_1.3.2.md). Tool đã đồng bộ 10 khu vực từ Grab thật và đăng ký đủ bốn ca trong simulator trên điện thoại. Chạy thật cần chọn khu vực đã đồng bộ trước khi bấm ▶.

## Điều khiển và nhịp tải 1.3.3

Xem [sửa Start/Pause/Stop, giữ lịch hiện tại và cửa sổ tải cố định 200 ms](docs/RUN_CONTROLS_1.3.3.md). Đặt 1000 ms chạy trong 800–1000 ms, đặt 1200 ms chạy trong 1000–1200 ms. Thông báo tải thường xuyên không tự tăng khoảng này.
