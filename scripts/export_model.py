"""
Script xuất model nhận diện tàu (YOLOv8n mặc định có lớp 'boat', hoặc file .pt bạn tự huấn luyện)
sang định dạng TensorFlow Lite (.tflite) để đưa vào app Android.

Cài đặt:
    pip install ultralytics tensorflow

Chạy mặc định (tự tải yolov8n.pt):
    python scripts/export_model.py

Hoặc dùng model tàu tự train (vd tàu cá / sà lan / tàu hàng):
    python scripts/export_model.py best.pt
"""
import os
import shutil
import sys
from ultralytics import YOLO

weights = sys.argv[1] if len(sys.argv) > 1 else "yolov8n.pt"
imgsz = int(sys.argv[2]) if len(sys.argv) > 2 else 640

print(f"Đang nạp model: {weights} (imgsz={imgsz})")
model = YOLO(weights)

# Xuất sang TFLite float32 (ổn định nhất trên đa số máy Android)
exported_path = model.export(format="tflite", imgsz=imgsz)
print(f"Đã xuất: {exported_path}")

dest_dir = os.path.join("app", "src", "main", "assets")
os.makedirs(dest_dir, exist_ok=True)
dest_model = os.path.join(dest_dir, "model.tflite")
shutil.copy2(exported_path, dest_model)
print(f"Đã chép vào: {dest_model}")

# Xuất kèm danh sách nhãn nếu dùng model custom
labels_path = os.path.join(dest_dir, "labels.txt")
if hasattr(model, "names") and isinstance(model.names, dict):
    with open(labels_path, "w", encoding="utf-8") as f:
        for i in sorted(model.names.keys()):
            f.write(str(model.names[i]).strip() + "\n")
    print(f"Đã cập nhật nhãn lớp vào: {labels_path}")
