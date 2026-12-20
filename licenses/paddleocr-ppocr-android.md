# PaddleOCR Android OCR provenance

This app vendors only the engine sources needed for device-local card OCR. It does not copy the
official demo UI or any multi-module platform.

## Source

- Upstream: `PaddlePaddle/PaddleOCR`
- Commit: `dab3fe35379033fdcb2d0e9572fac0b36c9a9ebf`
- Files: `deploy/ppocr-android/ppocr-sdk/src/main/java/com/paddle/ocr/**`
- License: Apache License 2.0; full text in `licenses/PaddleOCR-LICENSE.txt`.
- Local package: `com.toptomcruise.missy.v2.ocr.paddle`
- Local changes: package/import rename only (`com.toptomcruise.missy.ocr` ->
  `com.toptomcruise.missy.v2.ocr`). OCR pre/post-processing, ONNX sessions, and model
  configuration parsing remain the upstream implementation. The upstream demo app is not included.
- Copyright headers are retained in every vendored source file.

## Models

PP-OCRv6_small detection and recognition ONNX assets are embedded at
`android/app/src/main/assets/ocr/small/`:

- `det/inference.onnx`
- `rec/inference.onnx`
- `rec/inference.yml` (recognition dictionary)

Official download URLs:

- `https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/PP-OCRv6_small_det_onnx_infer.tar`
- `https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/PP-OCRv6_small_rec_onnx_infer.tar`

The models are distributed by the PaddleOCR project under the same Apache License 2.0. They run
entirely on the device; there is no cloud OCR or desktop-process dependency.

SHA-256 of the embedded files (identical to the files inside the official tarballs above):

- `det/inference.onnx`: `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e`
- `rec/inference.onnx`: `5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634`
- `rec/inference.yml`: `ab078671bb49f06228eadccd34f1bb501e157f7a047095ffb943ba81512c77d1`

## Runtime dependencies

- ONNX Runtime Android `1.21.1` (MIT): `com.microsoft.onnxruntime:onnxruntime-android`.
  Upstream: `microsoft/onnxruntime` tag `v1.21.1` (<https://github.com/microsoft/onnxruntime/tree/v1.21.1>).
  Full license text: `licenses/ONNXRuntime-LICENSE.txt`.
- OpenCV Android `4.13.0` (Apache License 2.0): `org.opencv:opencv`.
  Upstream: `opencv/opencv` tag `4.13.0` (<https://github.com/opencv/opencv/tree/4.13.0>).
  Full license text: `licenses/OpenCV-LICENSE.txt`.

The official Android document pins OpenCV `4.5.3`. That AAR's `libopencv_java4.so` has 4 KB LOAD
alignment (`0x1000`), which is not compatible with 16 KB-page Android 15+ devices. OpenCV `4.13.0`
from the official `org.opencv:opencv` coordinates has 16 KB alignment (`0x4000`) for arm64-v8a and
x86_64. The vendored Java API usage is unchanged. ONNX Runtime `1.21.1` is also 16 KB aligned.
This deviation is intentional for API 35 native-library compatibility; it is not an ML Kit or
cloud substitution.

## Build scope

Release packages only `arm64-v8a` (Pixel 7); debug also packages `x86_64` (API 35 emulator) for
local instrumentation tests. Camera photos use a FileProvider under `cache/ocr-card/`; the
FileProvider and its XML paths are added with the camera UI in #192. OCR text is returned to the
caller and never logged, stored in the CRM database, or uploaded by this engine.
