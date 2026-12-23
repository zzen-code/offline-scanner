# 离线扫描（OfflineScanner）

面向中国大陆 Android 的全离线文档扫描 App。当前完成 **阶段三：离线中文 OCR、真·可搜索双层 PDF 与轻量 AI 找边**。

- 包名：`com.offlinescanner.app`
- 最低系统：Android 8.0（API 26），仅 `arm64-v8a`
- 当前版本：`0.3.0-stage3`（`versionCode = 4`）
- 当前产物：`app/build/outputs/apk/debug/app-debug.apk`
- 阶段三交付文档：[docs/stage3-delivery.md](docs/stage3-delivery.md)
- 阶段三验证记录：[docs/stage3-validation.txt](docs/stage3-validation.txt)
- 阶段 2.5 交付文档：[docs/stage2.5-delivery.md](docs/stage2.5-delivery.md)

## 1. 版本矩阵

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | OpenJDK 17.0.2 | AGP 8.x 要求 |
| Gradle | 8.9 | 与 AGP 8.7.3 匹配 |
| Android Gradle Plugin | 8.7.3 | 稳定支持 compileSdk 35 |
| Kotlin | 2.0.21 | 与 AGP、Compose Compiler 匹配 |
| Compose BOM | 2024.12.01 | Compose UI 1.7.6 / Material3 1.3.1 |
| CameraX | 1.4.1 | Preview / ImageCapture / ImageAnalysis |
| OpenCV | `org.opencv:opencv:4.12.0` | 阶段 2.5 找边/滤镜/透视裁剪 |
| ONNX Runtime | `com.microsoft.onnxruntime:onnxruntime-android:1.22.0` | OCR 与 AI 找边共用；arm64 库 16 KB 对齐 |
| PDFBox-Android | `com.tom-roush:pdfbox-android:2.0.27.0` | 可搜索双层 PDF；含 BouncyCastle 传递依赖 |
| compileSdk / targetSdk | 35 / 35 | Android 15 |
| minSdk | 26 | Android 8.0+ |
| ABI | 仅 `arm64-v8a` | 7 个 arm64 原生库 |

APK 内原生库（均为 `arm64-v8a`）：

```text
libandroidx.graphics.path.so
libc++_shared.so
libimage_processing_util_jni.so
libonnxruntime.so
libonnxruntime4j_jni.so
libopencv_java4.so
libsurface_util_jni.so
```

`zipalign -c -P 16 4` 通过，全部 `.so` 的 ELF `LOAD` 对齐为 `0x4000`（16 KB）。
`onnxruntime 1.22.0` 是刻意选择：1.20.0 的 `libonnxruntime4j_jni.so` 只有 4 KB
ELF 对齐，不满足 Android 15 16 KB page-size 要求。

## 2. 阶段三新增能力

### 2.1 统一端侧推理

- `onnxruntime-android` 同时服务 PP-OCRv4 文本检测/识别和 U²-Netp 文档分割，只打包一套
  推理引擎。
- 模型/字体首次使用时从 APK assets 解包到应用私有目录，逐个校验大小与 SHA-256；
  校验失败显式报错，不伪造 OCR/找边结果。
- 全部模型随 APK 分发，没有运行时下载；Manifest 无 `INTERNET` 权限。

### 2.2 离线中文 OCR

- 模型：PP-OCRv4 mobile 中文检测 `ch_PP-OCRv4_det_mobile.onnx`、识别
  `ch_PP-OCRv4_rec_mobile.onnx`、字典 `ppocr_keys_v1.txt`。
- 管线：DBNet 检测概率图 → 阈值/轮廓/minAreaRect/框内分数/unclip → 文本行排序 →
  透视裁切 → 48px 高识别输入 → CTC 贪心解码 → 置信度过滤 → 阅读顺序排序。
- 输出：
  - `page_{n}_ocr.txt`：整页纯文本，UTF-8；
  - `page_{n}_ocr.json`：逐行 `text`、`confidence`、`box`、四点 `points`（归一化 0～1）；
  - `metadata.json` 仅更新既有 `ocrTextFile` 字段，schema 保持不变。
- OCR JSON 记录 `sourceFile`、`sourceModifiedMs`、`sourceBytes`；重新裁剪/换滤镜会
  自动清除旧 OCR，识别期间页面被替换也会丢弃过期结果，避免新旧坐标错位。
- 文档详情页：批量“识别缺失页 / 重新识别全部”、进度显示、查看整篇识别文字、一键复制全部文字。
- 单页预览页：识别/重新识别本页、复制本页文字。
- OCR 在 `Dispatchers.Default`/`IO` 执行，不占用 `busy`，识别中可返回和浏览。

### 2.3 真·可搜索双层 PDF

- 不再使用 Android 原生 `PdfDocument` 的透明 `drawText()`；改用 PDFBox-Android。
- 底图：按 JPEG 质量 90 编码后通过 `JPEGFactory` 以 DCTDecode **原样嵌入**，避免原生
  `PdfDocument` 的二次压缩/国产 ROM 发糊问题。
- 文字层：有 OCR JSON 的页面在对应位置写入 PDF 文本渲染模式 `3 Tr`
  （`RenderingMode.NEITHER`，不可见但可搜索/复制）。
- 中文：`DroidSansFallbackFull.ttf` 通过 `PDType0Font.load(..., embedSubset = true)`
  以 Type0/CID 字体子集嵌入，保存时由 PDFBox 生成字形子集与 ToUnicode CMap；
  不把整份 CJK 字体写入每份 PDF。
- 未 OCR 页面仍正常输出纯图片页；已有导出 `export_{docId}.pdf` 文件名、`.part`+fsync+
  原子替换和 FileProvider 分享流程保持兼容。
- 支持页面上有文字但字体缺字时降级为 `?`，并记录诊断；不会因此中断整份 PDF。

### 2.4 轻量 AI 找边

- 模型：`u2netp.onnx`（U²-Netp 显著性分割，4.57 MB，输入 `[1,3,320,320]` RGB，
  输出首通道 `[1,1,320,320]`）。
- 运行：输入 320×320，输出显著性图在 960px 工作尺寸做阈值、形态学、凸包/多 epsilon
  近似；得到 0～1 归一化四角后，由 `DocumentDetector` 做面积/凸性/长宽比校验。
- 策略：**AI 优先**；模型不可用、推理失败或候选不合格时，回退阶段 2.5 的
  Canny/LAB/HSV/Sobel 多策略 OpenCV 找边。
- 相机实时分析仍是 4:3 约 960×720、`KEEP_ONLY_LATEST`、约 160ms 节流 + 忙时丢帧；
  不保存分析帧。裁剪页同样先尝试 AI，再用 1280px OpenCV 复核兜底。
- 诊断报告新增：本会话 AI 尝试/命中/OpenCV 兜底次数与平均推理耗时；AI 模型加载/失败
  记录一次，失败后自动禁用 AI 并继续使用 OpenCV。
- 相机预览、1x 变焦、全分辨率拍照和阶段 2.5 滤镜参数未改动。

### 2.5 诊断

- 诊断页环境区新增 ONNX Runtime 初始化版本/耗时/错误。
- 日志含：模型解包与 SHA-256 校验、OCR 模型加载耗时、单页检测/识别耗时与行数/平均
  置信度、OCR 保存、PDF 可搜索页数/文字行数/字体子集/JPEG 质量/大小/耗时、AI 找边
  命中与兜底统计。

## 3. 构建与测试

```bash
export JAVA_HOME="$HOME/.local/opt/jdk-17.0.2"
export ANDROID_HOME="$HOME/.local/opt/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"

./gradlew assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

- Maven 默认 `useAliyunMirror=true`；Gradle Wrapper 默认腾讯云镜像并校验官方 SHA-256。
- 模拟 APK 资产校验/模型核对工具（VPS 可选，不属于 App 依赖）：
  - `tools/stage3_validation.py`：真实 ONNX 权重的 OCR 镜像管线与 U²-Netp 合成图验证；
  - `tools/stage3_pdf_font_check/`：桌面 PDFBox 对 `3 Tr`、字体子集和中文文字抽取的验证。
  - `tools/fetch_stage3_models.sh`：从上游 URL 重新下载并校验/安装上述精确模型与字体。
  - 另保留阶段 2.5 的 `tools/stage25_validation.py`。

## 4. 数据与目录

```text
filesDir/scans/{docId}/
├── metadata.json
├── page_{n}_raw.jpg
├── page_{n}_processed.jpg
├── page_{n}_ocr.txt          # 阶段三
├── page_{n}_ocr.json         # 阶段三（坐标）
└── export_{docId}.pdf
```

- `metadata.json` 字段未新增、未改名，旧 Stage 1/2/2.5 文档可直接读取。
- OCR JSON 为阶段三新文件，按 `page_{n}_ocr.json` 命名，不破坏旧文件。
- 保留原图、成品图、页面编号单调递增、`nextPageNumber` 防覆盖等规则。

## 5. 安全与离线边界

- 最终清单权限仅为 `CAMERA` 和 AndroidX 内部
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`。
- **无 INTERNET、无 ACCESS_NETWORK_STATE、无存储权限**；无 GMS / Firebase / ML Kit /
  Play Services / 云 SDK。
- 无广告、无后端、无运行时模型下载；`allowBackup=false`。
- APK 中 `.so` 仅 7 个，全部 `arm64-v8a`；AAR 的其他 ABI 已被 `abiFilters` 排除。
- 阶段三 APK 约 81.4 MiB；增长来自 ONNX Runtime（约 17.4 MiB）、OCR/AI 模型（约
  18 MiB 压缩后）、PDFBox/字体与 BouncyCastle 等。详见交付文档。

## 6. 真机验收

完整清单见 [docs/stage3-delivery.md](docs/stage3-delivery.md)。真机复测重点：

1. 断网安装，进入诊断页确认 OpenCV、ONNX Runtime 初始化成功。
2. 对清晰中文印刷页执行 OCR，核对准确度、耗时、行数、进度显示、复制全部文字。
3. 重裁剪/换滤镜后确认旧 OCR 被清除并可以重新识别；未修改保存时 OCR 仍有效。
4. 导出多页 PDF，在微信/WPS/Chrome/电脑 Acrobat 中搜索中文并选中复制；检查底图清晰度。
5. 观察相机自动找边叠框；诊断页核对 AI 命中/兜底次数与平均耗时；弱网/浅色桌面继续验证。
6. 检查长文档 OCR、PDF 导出、相机实时 AI 时的内存、发热与耗时，并在 Android 15 设备上确认安装运行。

## 7. 阶段边界

- 阶段三已完成离线中文**印刷体** OCR 与可搜索双层 PDF；手写体、复杂表格结构、竖排
  文本的专门识别未包含，OCR 方向分类器未打包。
- 阶段四（重命名、拖拽调序、性能/内存进一步打磨等）待阶段三真机验收后推进。
- 如 AI 找边真机效果不足，将连同诊断日志再评估专用文档分割模型；当前实现保留
  OpenCV 完整兜底，不会伪造 AI 结果。
