# Đếm Tàu Pro — Dự án Android (Kotlin + CameraX + TFLite/LiteRT)

Mã nguồn hoàn chỉnh để build file `app-debug.apk` / `app-release.apk` chuyên **nhận diện tàu thuyền và đếm chính xác không bị lộn / đếm trùng**.

## Tính năng chống đếm nhầm
1. **Gán ID cố định (`#1`, `#2`, ...):** Mỗi chiếc tàu giữ nguyên một ID suốt quá trình di chuyển (bộ theo dõi đa đối tượng IoU + khoảng cách tâm + làm mượt tọa độ EMA).
2. **Chống nhiễu sóng nước (`minHits = 3`):** Tàu phải xuất hiện ổn định tối thiểu 3 khung hình mới được xác nhận đếm.
3. **Chống đếm trùng khi bị khuất (`maxMissedFrames = 20`):** Tàu lấp sau cột/cầu/sóng trong thời gian ngắn vẫn giữ nguyên ID cũ.
4. **2 chế độ đếm chuyển nhanh:**
   - **Qua vạch (`VÀO` / `RA`):** Có vùng đệm chống rung (hysteresis) quanh vạch ảo kéo thả được bằng tay, xoay ngang/dọc tùy hướng dòng sông hoặc cửa cảng.
   - **Hiện tại:** Đếm tức thời số tàu đang thấy trong khung hình + tổng tàu duy nhất đã gặp.
5. **Chế độ kiểm đếm ảnh tĩnh & Chấm tay (`M1`, `M2`, ...):** Tạm dừng khung hình hoặc mở ảnh từ thư viện, chạm trực tiếp vào tàu bị che khuất để đánh số thủ công (chạm lại để xoá), kèm nút `+1` / `−1` bù nhanh.
6. **Nạp file AI (`.tflite`) trực tiếp trong app:** Không cần build lại APK mỗi khi đổi/nâng cấp mô hình nhận diện tàu.
7. **Xuất báo cáo CSV:** Lưu toàn bộ lịch sử thời gian, mã tàu `#ID`, chiều `VÀO`/`RA` và tổng kết vào thư mục `Downloads/`.

## Cách 1: Build tự động ra file `.apk` bằng GitHub Actions (không cần cài Android Studio)
1. Giải nén thư mục dự án này.
2. (Tùy chọn) Đặt sẵn file `model.tflite` vào `app/src/main/assets/model.tflite`. *(Nếu chưa có, APK vẫn build bình thường — bạn có thể nạp `.tflite` sau ngay trong app bằng nút **Nạp AI**, hoặc dùng ngay chế độ chấm tay).*
3. Đẩy toàn bộ mã nguồn lên một repository GitHub mới (nhánh `main`).
4. Vào tab **Actions** → chọn **Build ShipCounter APK** → đợi khoảng 2–4 phút.
5. Tải artifact **`ShipCounter-Debug-APK`** chứa `app-debug.apk`, `app-debug.apk.sha1`, `app-debug.apk.sha256`.

## Cách 2: Build cục bộ bằng Android Studio
1. Mở Android Studio → **Open** → chọn thư mục `ShipCounterApp`.
2. Đợi Gradle sync hoàn tất (JDK 17, Android SDK 35).
3. Vào menu **Build → Build Bundle(s) / APK(s) → Build APK(s)** để xuất `app-debug.apk`.
4. Nếu muốn xuất bản chính thức (`app-release.apk`), chọn **Build → Generate Signed Bundle / APK...** và ký bằng file `.jks`/`.keystore` riêng của bạn.

## Cách tạo file `model.tflite` nhận diện tàu
1. Cài Python và thư viện:
   ```bash
   pip install ultralytics tensorflow
   ```
2. Chạy script có sẵn:
   ```bash
   python scripts/export_model.py
   ```
   - Mặc định script tải `yolov8n.pt` (đã có sẵn lớp `boat` trong bộ COCO; app sẽ tự lọc riêng tàu thuyền, bỏ qua ô tô/người/biển báo).
   - Nếu bạn tự huấn luyện model riêng phân loại `tàu hàng`, `sà lan`, `tàu cá`, `cano`, truyền đường dẫn file `.pt`:
     ```bash
     python scripts/export_model.py path/to/best.pt
     ```
3. Chép file `model.tflite` vào điện thoại và nhấn nút **Nạp AI** trong app (hoặc đặt vào `app/src/main/assets/model.tflite` trước khi build APK).

## Ghi chú về LiteRT vs TensorFlow Lite
- Dự án cấu hình mặc định `org.tensorflow:tensorflow-lite:2.16.1` với API `Interpreter` thuần (ổn định, không vướng lỗi khác phiên bản wrapper).
- Khi chạy thực tế, nếu muốn dùng runtime **LiteRT** mới của Google, bạn có thể thay dependency trong `app/build.gradle.kts` sang `com.google.ai.edge.litert:litert` tương thích với package `org.tensorflow.lite.*`.
- Nhớ kiểm tra lại phiên bản AGP / Gradle / CameraX khi build trong môi trường của bạn nếu Android Studio gợi ý nâng cấp.
