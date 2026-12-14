# Báo cáo audit toàn dự án — 15/11/2026

> Báo cáo này ghi trạng thái trước tính năng chọn ca/khu vực. Kết quả kiểm chứng và hướng dẫn mới nằm trong [BOOKING_SYSTEM.md](BOOKING_SYSTEM.md).

Audit dùng ba nhánh chuyên trách chạy song song, sau đó đổi vai phản biện chéo và kiểm chứng tích hợp. Các thay đổi đã có sẵn trước audit được giữ lại; các sửa chữa dưới đây nằm trong working tree, chưa commit hay phát hành.

## 1. Logic cốt lõi và kiến trúc

Ứng dụng Android Kotlin/Compose hỗ trợ đăng ký ca qua Accessibility trên thiết bị. Không có backend trong repo. Các màn hình UI gọi repository và controller trực tiếp; chưa có tầng ViewModel riêng cho từng màn hình.

```mermaid
flowchart TD
    UI[Compose: Main / Settings / Coordinates / Logs] --> C[AutomationController]
    UI --> D[Preferences DataStore]
    C --> G[AutomationRunGate: một phiên hoạt động]
    G --> E[AutomationEngine]
    A[Accessibility: cây node + sự kiện đúng package] --> E
    E --> P[Nhận diện màn hình / ca / kết quả / giới hạn]
    P --> X[GestureActionGate + kiểm điều kiện tại dispatch]
    X --> T[Ứng dụng mục tiêu]
    T --> A
    E --> H[Lịch sử và nhật ký]
    H --> D
    E --> S[StateSnapshot]
    S --> F[Notification + overlay + UI]
```

Luồng nghiệp vụ: Start nạp cấu hình → chờ đúng package và thiết bị sẵn sàng → nhận diện danh sách → ưu tiên ca chưa xử lý đang hiển thị → làm mới khi cần → mở đúng ca → tìm nhãn đăng ký → gửi thao tác → chờ xác nhận rõ ràng → lưu kết quả và áp dụng lựa chọn dừng/quay lại. SUCCESS/FULL được dùng để tránh xử lý lặp; lỗi và kết quả chưa rõ dùng cooldown. Đây là lý do nhận sai kết quả hoặc định danh có tác động lớn hơn một lỗi hiển thị.

Các ranh giới chính:

- `automation/AutomationController.kt`: sở hữu phiên/job và intent khôi phục dịch vụ.
- `automation/AutomationEngine.kt`: điều phối nghiệp vụ, còn phụ thuộc Android và tương đối lớn.
- `automation/*Policy.kt`: các quyết định thuần có thể kiểm thử độc lập.
- `automation/NodeFinder.kt`, `GestureController.kt`, `service/AutoRegisterAccessibilityService.kt`: quan sát và thao tác Android.
- `data/*Repository.kt`: cấu hình, nhật ký và lịch sử; `AutomationSessionStore` lưu ý định chạy bằng SharedPreferences.
- `ui/SettingsDraft.kt`, `SettingsDraftSaver.kt`: bảo toàn bản nháp và chỉ ghép trường người dùng đã sửa.

## 2. Phát hiện ưu tiên và bản sửa

Mức độ thể hiện tác động của lỗi đã phát hiện, không đồng nghĩa mọi lỗi đều đã từng xảy ra trên điện thoại người dùng. Không xác nhận được lỗi mức Critical trong phạm vi đã kiểm tra.

| Mức độ | Tình huống / tác động | Giải pháp đã áp dụng | Bằng chứng |
|---|---|---|---|
| High | Stop/Pause trong lúc nạp cấu hình vẫn có thể bị Start cũ chạy muộn; completion phiên cũ ảnh hưởng phiên mới | Generation gate bao quanh activation, snapshot và cleanup; dừng service/session ở đường thoát | `AutomationRunGateTest`: 5 ca interleaving |
| High | “Chưa đăng ký thành công”, “Hủy đăng ký thành công”, trạng thái cũ bị hiểu là SUCCESS | Chung `RegistrationTextPolicy`, kiểm từng occurrence và mệnh đề; loại status chung khỏi chứng cứ thành công | `AdversarialPolicyTest`, `ActionSafetyPolicyTest` |
| High | Lỗi chung/lỗi mạng bị gán FULL, từ đó bị bỏ qua lâu dài; câu phủ định hoặc hướng dẫn cũng bị coi hết chỗ | Chỉ nhận bằng chứng phù hợp; bỏ marker mơ hồ và xử lý phủ định/điều kiện/nguyên nhân | Regression cho “không thể đăng ký ... do đã đủ người” và nguyên nhân bị phủ định |
| High | Toast lỗi cũ che success đến sau; bấm lại khi nút chưa biến mất gây gửi trùng | Xét phản hồi theo thứ tự thời gian, chỉ retry khi có lỗi mạng rõ; kiểm tra kết quả mới trước retry | `RegistrationEventPolicyTest`; review nhánh Engine |
| High | Cleanup nhấn “Thử lại”/“Xác nhận” như nút đóng, rồi Engine đăng ký thêm lần nữa | `DialogActionPolicy` chỉ nhận đầy đủ các nhãn đóng/quay lại rõ ràng | `ActionSafetyPolicyTest` |
| High | Chờ mutex xong vẫn click dù Pause/đổi app; nút đăng ký có thể đã thành nút hủy | Kiểm tra điều kiện sau mutex, sau refresh node và sát dispatch; register guard được truyền vào cả node/tọa độ | `GestureActionGateTest`: queued pause, cancel, đổi nhãn |
| High | Node của ca thứ hai lỗi thì fallback sang tọa độ ca đầu, nhưng vẫn lưu lịch sử cho ca thứ hai | Ca đã nhận diện chỉ dùng node/bounds của chính nó; fallback chung không dùng cho ca semantic | `ActionSafetyPolicyTest` |
| High | Cắt tên khu vực/xóa ngày/đếm giờ lặp hoặc container nhiều ca làm trùng định danh | Giữ tên đầy đủ, chỉ bỏ số lượng xác định, dùng ngày hiển thị/tab chọn, bỏ qua định danh mơ hồ | `AdversarialPolicyTest`, `FallbackShiftPolicyTest`, `SafetyAdversarialTest`, Android NodeFinder tests |
| High | Ghi lịch sử từ hai instance làm mất cập nhật hoặc dùng cache cũ | Read–merge–write trong transaction DataStore; bỏ cache repository riêng | DataStore thật: 80 record đồng thời, hai instance, clear/read |
| High | Nội dung sự kiện ngoài target được giữ trong bộ nhớ; backup có thể gồm DataStore; signing literal/fallback đổi chữ ký | Chỉ giữ event đúng package đang chạy, bỏ password, xóa buffer; loại DataStore khỏi backup; signing ngoài source và fail khi thiếu khóa AutoDkCa | Review luồng dữ liệu/XML, password Android test, kiểm tra signing âm tính |
| Medium | `registerAll`/`autoReturnToList` không được thực thi đúng | `PostRegistrationPolicy` quyết định dừng sau success; lựa chọn explicit được tôn trọng | 4 test policy |
| Medium | Nhập nhiều dòng/xóa số không dùng được; flow khác ghi đè draft; recreation mất draft | Giữ text thô khi nhập, normalize lúc lưu, merge trường đã sửa, saver cho draft và baseline | 5 test draft/saver; 3 Android test lưu/recreation |
| Medium | Điểm tọa độ NaN/Infinity/chuỗi hỏng hoặc migration lặp gây click sai | Validation tại repository đọc/ghi; điểm hỏng disabled; migration chỉ schema cũ | `RepositoryTest` và normalize |
| Medium | Overlay lấy tâm panel thay vì tâm dấu ngắm; phiên cũ giữ tọa độ sau thay đổi | Lưu vị trí screen của crosshair; dừng phiên trước capture để Start nạp lại tọa độ | Review source; cần xác nhận insets trên thiết bị mục tiêu |
| Medium | Stop/Pause vẫn giữ màn hình sáng; banking bỏ sót capture overlay | `KeepScreenOnPolicy` theo trạng thái; banking dừng cả hai overlay | 2 test policy và review service |
| Medium | Nhịp nhanh có jitter bị giới hạn refresh sai; đồng hồ hệ thống thay đổi làm lệch timeout | Sửa budget/limiter; Engine và Accessibility dùng cùng clock monotonic cho thời gian chạy; lịch sử/log giữ thời gian lịch | `RuntimePolicyTest`: 1.188 tổ hợp budget, limiter đồng thời và biên hết hạn |
| Medium | Android test lưu settings gọi Toast trên luồng không có Looper | Chuyển thông báo và điều hướng về `Dispatchers.Main.immediate` | Đã tái hiện trong 3 test Compose trước sửa |

## 3. Các vòng phản biện đã thực hiện

1. Baseline mới: 12 test phản biện, 10 thất bại. Xác nhận lỗi nhận diện, marker rỗng, định danh và budget trước sửa.
2. Tích hợp đầu: 81 test, 1 thất bại. Sửa regex Unicode cho số chỗ trống.
3. Tích hợp mở rộng: 101 test, 1 thất bại. Loại container nhiều khoảng giờ khỏi nhận diện một ca; giữ các thẻ con hợp lệ.
4. Phản biện chéo tìm thêm retry kép qua dialog, fallback mở sai ca, guard sau mutex và lỗi giữ draft/signing. Thêm test hồi quy.
5. Máy ảo: các node test qua, 3 test lưu settings gặp lỗi Toast/Looper. Sửa việc chuyển luồng UI.
6. 124 test: một ca cũ phát hiện bộ lọc phủ định quá rộng. Giới hạn phủ định ở mệnh đề nguyên nhân và thêm ca “không phải do”, “do ... chưa”, “nếu”.
7. Kiểm chứng cuối: kết quả cụ thể trong mục 4. Không dùng kết quả của lượt trước để khẳng định lượt cuối.

## 4. Kết quả kiểm chứng cuối

Kiểm chứng trên working tree cuối ngày 15/11/2026:

| Check | Kết quả |
|---|---|
| `testDebugUnitTest` | **126 test, 0 failure, 0 error** |
| `connectedDebugAndroidTest` | **9 test, 0 failure, 0 error**, AVD `codebuff_test`, Android 16/API 36 |
| `lintDebug` | **0 error, 10 warning** (target SDK/dependency version); không thêm suppression |
| `assembleDebug` | Thành công |
| `assembleAutodkca` + lintVital | Thành công; APK được ký |
| `assembleRelease` + lintVital | Thành công; APK unsigned đúng cấu hình chưa có khóa release |
| AutoDkCa thiếu khóa | Tác vụ `validateAutodkcaDistributionSigning` thất bại như mong đợi khi `AUTODKCA_STORE_FILE` trỏ đường dẫn không tồn tại; không đổi/mất khóa thật |
| Đối chiếu chữ ký | `apksigner verify --print-certs` xác nhận APK AutoDkCa mới có cùng SHA-256 certificate với `dist/AutoDkCa-1.3.0.apk` cũ |
| `git diff --check` | Qua |

Lệnh kiểm chứng tích hợp kết thúc `BUILD SUCCESSFUL` sau 2 phút 37 giây. Sáu Android test kiểm tra node/action/date/password; ba test kiểm tra nhập số, multiline + cập nhật đồng thời, và Activity recreation. Những test này không chạy giao dịch trên ứng dụng Grab Driver; package mục tiêu không được cài trong AVD kiểm thử.

APK đã tạo (không tự thay APK cũ trong `dist/`):

| Artifact | SHA-256 |
|---|---|
| `app/build/outputs/apk/debug/app-debug.apk` | `493E30B7BA025BCD7839DD2D198DAA4CF267881BBF9D48EE146E49052EAAB329` |
| `app/build/outputs/apk/autodkca/app-autodkca.apk` | `9AAECC55115E95FBD7CB07E810AF1E70262093229F61D95226ABE46AC4629C5C` |
| `app/build/outputs/apk/release/app-release-unsigned.apk` | `ADB6BED6CDA21FE3D1C2AF60DA216F258B53A5F647CB7DE64898E97A6EA03F34` |

Báo cáo tự sinh: `app/build/reports/tests/testDebugUnitTest/index.html`, `app/build/reports/androidTests/connected/debug/index.html`, `app/build/reports/lint-results-debug.html`.

Lệnh tái chạy:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleAutodkca assembleRelease connectedDebugAndroidTest --offline --console=plain --continue
```

`connectedDebugAndroidTest` cần emulator/thiết bị; lần đầu có thể cần bỏ `--offline` để tải dependency UTP. `assembleAutodkca` cần cấu hình ký riêng như README; khóa và private properties không được commit.

## 5. Giải pháp kiến trúc và trade-off

Giữ một engine điều phối với các policy thuần dùng chung giữa code chạy thật và test. Run gate và gesture gate giải quyết hai vấn đề khác nhau: ownership của phiên và quyền dispatch thao tác. Cấu hình/lịch sử được validate và cập nhật tại ranh giới lưu trữ. Cách này sửa các lỗi có bằng chứng mà không thay toàn bộ flow đang được sử dụng.

Nhận diện nhãn đầy đủ và bỏ qua trạng thái/ngày mơ hồ có thể làm giảm số ca được tự động xử lý với một UI chưa cấu hình. Đây là lựa chọn có chủ đích để tránh nhấn nhầm nút hủy, gán kết quả sai hoặc ghi lịch sử cho ca khác. Cần cập nhật marker đúng với nhãn thực tế, không nới lại bằng khớp substring tùy ý.

Bước refactor hợp lý tiếp theo là tách adapter quan sát/thao tác của Engine và inject clock để kiểm thử toàn hành trình bằng fixture thật của ứng dụng đích. Không cần thay framework, nâng đồng loạt dependency hoặc tạo thêm service. `RegistrationAcknowledgementPolicy` cũ hiện không còn production call site; có thể dọn ở một thay đổi riêng cùng các test chỉ dành cho nó.

## 6. Giới hạn và điều kiện trước phát hành

- Emulator kiểm tra trên Android 16/API 36; chưa chứng minh toàn bộ Android 8–16 hoặc ROM của nhà sản xuất.
- Chưa chạy một giao dịch đăng ký thật trong ứng dụng mục tiêu. Cần fixture/cây Accessibility và xác nhận flow: danh sách → chi tiết → thành công/hết chỗ/lỗi mạng, request chậm, đổi ngày và đổi app.
- Thu hồi quyền, process death/sticky recovery, khóa màn hình khi gesture đang chạy, overlay/insets trên thiết bị thật vẫn cần smoke test. Gesture đã được hệ điều hành nhận không thể được bảo đảm thu hồi chỉ bằng hủy coroutine; các thao tác tiếp theo được gate/cancellation chặn.
- Không tự xóa lịch sử SUCCESS/FULL cũ vì không thể phân biệt ghi nhận đúng và sai từ phiên trước. Định danh cải tiến có thể không khớp một số entry cũ; cần quan sát khi nâng cấp và không suy diễn rằng migration đã kiểm chứng toàn bộ dữ liệu thực tế.
- AutoDkCa giữ khóa hiện có. Release không có cấu hình ký sẽ tạo APK unsigned, chưa thể cài trực tiếp. Chữ ký/package phải khớp để cập nhật bản đang cài; đây không phải một bản phát hành đã triển khai.
- Cảnh báo lint về target/dependency còn lại cần kế hoạch tương thích riêng; việc nâng phiên bản không thuộc bản sửa logic này.

Có thể kết luận các lỗi đã tái hiện trong phạm vi kiểm thử được sửa khi mục 4 xác nhận toàn bộ check qua. Không có cơ sở khẳng định không còn mọi lỗi chưa biết hoặc đã production-ready cho ứng dụng mục tiêu khi chưa hoàn thành các bước kiểm chứng thực địa trên.
