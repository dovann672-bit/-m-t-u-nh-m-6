Dat file model nhan dien tau dang TensorFlow Lite (.tflite) vao thu muc nay voi ten:
  model.tflite

Ban cung co the chon file .tflite truc tiep trong ung dung bang nut "Nap AI" ma khong can build lai APK.

De tao model.tflite nhanh tu YOLOv8n (san lop "boat"):
  pip install ultralytics tensorflow
  python scripts/export_model.py
