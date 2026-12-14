# Chọn ca, đồng bộ khu vực và đăng ký tự động

> Gói cài điện thoại đã cập nhật: dùng AutoDkCa 1.3.1 và simulator 1.0.1 release. Xem [SECURITY_RELEASE.md](SECURITY_RELEASE.md). APK simulator debug trong kết quả lịch sử bên dưới chỉ dành cho emulator phát triển. Metrics hiện yêu cầu ứng dụng gọi cùng chữ ký và permission READ_METRICS.

## Kiến trúc các agent

Ứng dụng vẫn chạy hoàn toàn trên Android. Các agent là thành phần Kotlin trong cùng tiến trình; không dùng dịch vụ AI từ xa hoặc backend. Chúng chia sẻ một bus `StateFlow`/`SharedFlow`, một bộ điều phối phiên và một khóa thao tác Accessibility.

```mermaid
flowchart LR
    UI[Compose + UI & Config Agent] -->|Start / Sync / Stop / Save| C[AutomationController + RunGate]
    D[(DataStore cấu hình)] --> UI
    C --> N[Navigator & Scraper Agent]
    N -->|quét đầy đủ| DB[(SQLite zones + booking_runs)]
    DB --> UI
    C --> P[Polling & Sniper Agent]
    P -->|ca khớp giờ và vùng| E[Engine: một luồng thao tác]
    E --> V[Validator & Fallback Agent]
    V -->|confirmation / retry decision| E
    N --> G[GestureActionGate]
    E --> G
    G --> APP[Ứng dụng mục tiêu hoặc Simulator]
    APP --> A[Accessibility: cây node + sự kiện]
    A --> N
    A --> P
    A --> V
    N --> B[BookingEventBus]
    P --> B
    V --> B
    C --> B
    B -->|trạng thái + metrics| UI
```

| Vai trò | Thành phần | Trách nhiệm |
|---|---|---|
| UI & Config | `UiConfigAgent`, `BookingPreferencesSection`, `SettingsRepository` | Đọc/kiểm cấu hình, chọn ca/vùng, nhận status/metrics; dry-run luôn ánh xạ sang package simulator |
| Navigator & Scraper | `NavigatorScraperAgent`, `NavigationPolicies` | Mở ứng dụng, vào Lịch nhận cuốc → Giờ vàng, quét khu vực, chọn khu vực và xác nhận đúng màn hình |
| Polling & Sniper | `PollingSniperAgent` và phần lịch quét trong Engine | Lọc đúng khung giờ, khu vực, trạng thái và lịch sử; phản ứng theo event trong khi chờ chu kỳ |
| Validator & Fallback | `ValidatorFallbackAgent`, các policy kết quả/dialog | Chỉ công nhận phản hồi rõ ràng; retry có giới hạn khi lỗi mạng; chặn tọa độ mơ hồ hoặc nút hủy |
| Điều phối | `AutomationController`, `AutomationRunGate`, `BookingEventBus` | Một chủ sở hữu phiên, tách Sync khỏi booking, chặn Start khi cấu hình đang ghi, loại callback phiên cũ |

UI observation và I/O database chạy độc lập với vòng điều phối. Các agent có thể xử lý trạng thái/dữ liệu đồng thời, nhưng mọi thao tác vào một màn hình Android được tuần tự hóa. Không thể đăng ký song song hai khu vực đang dùng chung một cửa sổ mà vẫn bảo đảm đúng vị trí click.

Bus giữ snapshot trạng thái mới nhất; event chẩn đoán có buffer 128 và bỏ event cũ khi đầy, không chặn luồng thao tác. Mỗi event mang session ID, role, phase và thời gian monotonic. Event phiên cũ không thể làm sống lại phiên đã Stop; chỉ coordinator có thể Resume sau Pause. Đồng bộ khu vực dùng foreground service nhưng không lưu ý định booking để process restart không tự biến một tác vụ đọc thành đăng ký.

## Hành vi người dùng

1. Bật Trợ năng của bản ứng dụng đang dùng.
2. Chọn chế độ thật hoặc **Chạy thử trên ứng dụng mô phỏng**.
3. Bấm **Đồng bộ khu vực Giờ vàng**. Tool mở ứng dụng và đọc danh sách khu vực. Sau khi hoàn tất, quay về tool để chọn.
4. Chọn một hoặc nhiều khu vực khả dụng và một hoặc nhiều ca:
   - `07:00–10:00`
   - `10:00–14:00`
   - `14:00–17:00`
   - `17:00–21:00`
5. Chọn preset **200 / 500 / 1000 ms**, hoặc nhập số nguyên **150–5000 ms** rồi bấm **Áp dụng tốc độ**. Input rỗng, âm hoặc ngoài giới hạn không được áp dụng. Mặc định là 1000 ms; nhịp tải luôn chọn trong `[max(150, chu kỳ − 200), chu kỳ]`, ví dụ 800–1000 ms hoặc 1000–1200 ms. Thông báo tải quá thường xuyên không tăng chu kỳ tiếp theo.
6. Bấm **Bắt đầu**. Tool tự mở ứng dụng → lịch → Giờ vàng → vùng đã chọn. Khi chọn nhiều vùng, nó luân phiên vùng; chu kỳ quét áp dụng khi đang ở danh sách một vùng, không bao gồm thời gian điều hướng qua các vùng.
7. Tool dừng khi các cặp khu vực/khung giờ đã chọn đều được xác nhận trong phiên, hoặc khi chạm giới hạn/lựa chọn dừng đã cấu hình, hoặc người dùng Stop. `registerAll=false` và `autoReturnToList=false` vẫn được tôn trọng.

Đổi ca, vùng, chế độ thử hoặc lưu màn hình Settings sẽ dừng phiên. Mọi Start từ Main/overlay đều bị khóa trong lúc ghi thay đổi phạm vi. Tốc độ ở phần điều khiển nhanh áp dụng trực tiếp khi đang chạy. Mỗi cặp vùng/khung giờ chỉ hoàn tất một lần trong phiên; ca ở ngày khác không được đặt thêm cho cặp đã hoàn tất. Lịch sử vẫn gắn ngày, package và ID vùng để tránh lẫn dữ liệu giữa live/simulator.

## Đồng bộ và cơ sở dữ liệu

SQLite `booking_zones.db` chứa hai bảng:

```sql
CREATE TABLE zones (
    id TEXT PRIMARY KEY NOT NULL,
    target_package TEXT NOT NULL,
    label TEXT NOT NULL,
    normalized_label TEXT NOT NULL,
    last_seen_at_ms INTEGER NOT NULL,
    is_available INTEGER NOT NULL DEFAULT 1 CHECK(is_available IN (0, 1)),
    UNIQUE(target_package, normalized_label)
);
CREATE TABLE booking_runs (
    run_id TEXT PRIMARY KEY NOT NULL,
    target_package TEXT NOT NULL,
    selected_shift_ids TEXT NOT NULL,
    selected_zone_ids TEXT NOT NULL,
    refresh_interval_ms INTEGER NOT NULL CHECK(refresh_interval_ms > 0),
    dry_run INTEGER NOT NULL CHECK(dry_run IN (0, 1)),
    created_at_ms INTEGER NOT NULL
);
```

Các cột ID lựa chọn trong `booking_runs` là JSON array. Snapshot bất biến ghi cấu hình hiệu lực lúc bắt đầu; DataStore schema 13 là nguồn cấu hình có thể chỉnh duy nhất. Không cần PostgreSQL cho ứng dụng Android cục bộ. Xem [hợp đồng lưu trữ](BOOKING_DATA.md) để biết migration, normalize ID và semantics nhiều package.

Scraper quay về đầu danh sách, cuộn có kiểm tra fingerprint và xác nhận cuối danh sách. Tối đa 40 trang; nếu hàng mơ hồ, cuộn không đổi nội dung, lỗi/timeout hoặc không xác nhận đầy đủ thì không ghi đè catalog. Đồng bộ hoàn chỉnh cập nhật transaction; khu vực biến mất được đánh dấu unavailable. Lựa chọn của package khác vẫn được lưu nhưng không đưa vào phiên hiện tại. Lỗi đọc catalog hiển thị trên UI và khóa Start; không tự chọn khu vực mặc định.

## Cài và chạy Local Test Mode

Cần JDK 17+, Android SDK 35 và máy ảo/thiết bị Android 8 trở lên. Kịch bản kiểm chứng trong repo đã chạy trên máy ảo Android 16/API 36. Từ thư mục gốc:

```powershell
# Kiểm tra serial để chỉ cài vào thiết bị định thử.
adb devices -l
$env:ANDROID_SERIAL = 'emulator-5554'
.\gradlew.bat :app:installDebug :simulator:installDebug '-Pandroid.injected.device.serial=emulator-5554'

# Xóa dữ liệu giả của lượt mô phỏng cũ và chọn fixture.
adb -s emulator-5554 shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true --es scenario normal --ei load_delay_ms 120 --ei booking_delay_ms 120
```

Mở app chính, bật Trợ năng cho bản Debug, bật **Chạy thử**, đồng bộ, chọn vùng/ca rồi Start. Dry-run chỉ tương tác với `com.autoregistershift.simulator`; tên Hải Châu/Sơn Trà/Thanh Khê ở đó là fixture, không phải danh sách tải từ tài khoản thật. Mô phỏng dùng SQLite riêng và không có quyền Internet.

Chạy bộ test và lấy metrics:

```powershell
$env:ANDROID_SERIAL = 'emulator-5554'
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :simulator:lintDebug :simulator:installDebug :app:connectedDebugAndroidTest '-Pandroid.injected.device.serial=emulator-5554' --console=plain
python scripts/collect_booking_metrics.py
```

Chỉ chạy kiểm thử xuyên ứng dụng:

```powershell
.\gradlew.bat :simulator:installDebug :app:connectedDebugAndroidTest '-Pandroid.injected.device.serial=emulator-5554' '-Pandroid.testInstrumentationRunnerArguments.class=com.autoregistershift.BookingPipelineDeviceTest' --console=plain
```

Các test pipeline tự bật Accessibility của app thử trên thiết bị được chọn, lưu lại và khôi phục cấu hình Accessibility sau test. Dùng thiết bị thử chuyên dụng. Fixture gồm normal, loading, network_once và full; hướng dẫn intent extras/provider ở [simulator/README.md](../simulator/README.md).

## Đo lường và kiểm chứng

`BookingMetrics` có số candidate quan sát/khớp, số lần dispatch, xác nhận thành công, retry mạng, thời gian phân tích poll, điều hướng và latency đăng ký. Candidate là số quan sát qua các vòng, không phải số ca duy nhất. `lastPollDurationMs` đo thời gian đọc/phân tích cây, không phải độ trễ mạng. Latency đăng ký đo từ thao tác đầu tới xác nhận, có thể gồm retry và thời gian chuyển màn hình. Không có cam kết kết quả đăng ký trong 200 ms chỉ vì interval là 200 ms.

Pipeline test dùng Accessibility thật để điều khiển APK simulator riêng, truy vấn provider chỉ đọc để so khớp vùng/giờ thực sự nhận thao tác, và kiểm số lần gửi trùng. Độ chính xác selector trong fixture là tỷ lệ bản ghi đăng ký thuộc đúng tập vùng/giờ đã chọn. Đây không phải độ chính xác thống kê cho giao diện live.

Kết quả chạy cuối ngày 15/11/2026:

| Kiểm tra | Kết quả |
|---|---|
| JVM unit tests | **165/165 qua**, 0 lỗi |
| Android instrumentation | **21/21 qua** trên AVD Android 16/API 36 |
| Lint app chính | 0 error, 10 warning về target/dependency |
| Lint simulator | 0 error, 4 warning: target, provider dữ liệu giả chỉ đọc được export cho test, backup config và icon |
| Build | Debug, AutoDkCa, Release và simulator Debug thành công |
| Chữ ký | AutoDkCa mới cùng certificate với APK AutoDkCa cũ |

Các phép thử pipeline dùng độ trễ tải/response fixture 120 ms:

| Kịch bản | Kết quả thật trong simulator | Gửi trùng | Tỷ lệ thao tác đúng vùng/ca trong fixture | Latency xác nhận cuối của tool |
|---|---|---|---|---|
| Normal, 2 vùng × 2 ca | 4 submit, 4 success | 0 | 100% | 347 ms |
| Network once | 2 submit, 1 network error, 1 success | 0 | 100% | 1909 ms, gồm retry |
| Full | 1 submit, 1 full, 0 success; Stop chặn submit tiếp | 0 | 100% | 644 ms |

Đây là kết quả của lượt thử cụ thể, không phải benchmark bảo đảm cho live. JSON chi tiết được lưu ở [LOCAL_TEST_RESULTS.json](LOCAL_TEST_RESULTS.json); chạy lại exporter sau mỗi lượt để lấy số liệu mới. Các test còn xác nhận foreground service của Sync hoạt động mà không lưu booking intent, chặn Start trong lúc lưu phạm vi, giữ trạng thái Pause và chặn fallback khi đã rời lịch vùng cần chọn.

APK bàn giao:

- `dist/AutoDkCa-shift-booking-20261115.apk` — ký bằng khóa AutoDkCa hiện có; SHA-256 `A61E4501A8ECFB0D51E24EDD5015CDCAB4FE948EC7FFFF7C24690D84BB1E8F71`.
- `dist/ShiftBookingSimulator-20261115.apk` — APK ứng dụng mô phỏng; SHA-256 `0481126001664D91CA044F1C626737BBA8A7E5A50BEBD4E48E529318C7D85397`.

## Giới hạn live cần xác nhận

- Chưa đăng ký trên tài khoản thật. Nhãn/cây Accessibility của phiên bản ứng dụng mục tiêu thực tế cần kiểm tra; ứng dụng phải đã cài và đăng nhập bởi người dùng.
- Scraper hỗ trợ marker khu vực rõ ràng và hàng clickable một nhãn đơn nghĩa trong vùng cuộn. Giao diện canvas, nhãn bị ẩn hoặc cấu trúc không thể xác nhận sẽ dừng/báo lỗi thay vì đoán vùng.
- Tool vẫn dừng tương tác khi rời package, khóa màn hình, Pause/Stop hoặc gặp CAPTCHA/OTP/xác minh; không vượt xác minh hay giới hạn phía máy chủ.
- Cấu hình release signing như README chính; AutoDkCa giữ khóa cũ, release chưa cấu hình khóa tạo APK unsigned. Chưa commit hoặc phát hành thay đổi.
