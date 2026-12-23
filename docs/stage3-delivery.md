# 离线扫描 App · 阶段三交付与验收文档

## 0. 文档信息

| 项目 | 内容 |
| --- | --- |
| 应用 | 离线扫描（OfflineScanner） |
| 包名 | `com.offlinescanner.app` |
| 版本 | `0.3.0-stage3`（`versionCode = 4`） |
| 阶段 | 阶段三：离线中文 OCR、真·可搜索双层 PDF、轻量 AI 找边 |
| 完成日期 | 2026-12-23 |
| 适用设备 | Android 8.0（API 26）及以上，`arm64-v8a` |
| 上一版 | `0.2.1-stage2.5`（`versionCode = 3`） |
| 当前状态 | VPS 编译、30 个 JVM 单元测试、真实模型与 APK 扫描通过；**待真机验收** |

阶段一/二/2.5 的相机 `FIT_CENTER`、`linearZoom = 0f`、全分辨率拍照、三档滤镜、
`metadata.json` 兼容性全部保留。

---

## 1. 交付物

| 交付物 | 位置 |
| --- | --- |
| Debug APK | `app/build/outputs/apk/debug/app-debug.apk` |
| APK 大小 | **85,342,383 字节（约 81.39 MiB / 85.34 MB）** |
| APK SHA-256 | `a83dbca98c76bfd84ecd7f53bb82db42016ac14ec5628c8e3ded3bb042d777a0` |
| 相对阶段 2.5 | 36,452,719 B → 85,342,383 B，**+48,889,664 B（+46.62 MiB）** |
| 构建日期 | 2026-12-23 |
| 验证记录 | `docs/stage3-validation.txt` |
| 可选模型验证脚本 | `tools/stage3_validation.py` |
| 可选 PDF 字体验证 | `tools/stage3_pdf_font_check/` |
| 可选模型下载/校验脚本 | `tools/fetch_stage3_models.sh`（下载后逐个 SHA-256 校验） |
| 运行时依赖树 | `dependencies-debugRuntimeClasspath.txt` |

阶段三 APK 增量主要来自：
- ONNX Runtime arm64 原生库约 17.4 MiB；
- PP-OCRv4 检测/识别模型与 U²-Netp 压缩后约 17.8 MiB；
- 中文回退字体压缩后约 2.4 MiB；
- PDFBox-Android 及其传递依赖 BouncyCastle 的 DEX/资源。

本阶段没有在 APK 中放入重复的第二套推理引擎。

---

## 2. 新增/修改的关键文件

### 2.1 推理与模型资产

| 文件 | 说明 |
| --- | --- |
| `gradle/libs.versions.toml` | ONNX Runtime `1.22.0`、PDFBox `2.0.27.0` |
| `app/build.gradle.kts` | 版本 `0.3.0-stage3` / `versionCode 4`；新增依赖；`jniLibs.useLegacyPackaging = false` |
| `inference/OnnxRuntimeRuntime.kt` | 共用 `OrtEnvironment`，记录初始化版本/耗时/错误 |
| `inference/AssetModelStore.kt` | 从 assets 解包模型/字体，大小 + SHA-256 校验，`.part` 原子替换 |
| `assets/models/ocr/*` | PP-OCRv4 det/rec ONNX + 中文字典 |
| `assets/models/edge/u2netp.onnx` | U²-Netp 显著性分割 |
| `assets/fonts/DroidSansFallbackFull.ttf` | PDF 中文 Type0 字体 |
| `assets/licenses/*` | Apache-2.0、OCR/U²-Net/字体来源说明 |

### 2.2 OCR

| 文件 | 说明 |
| --- | --- |
| `ocr/OcrEngine.kt` | DBNet 检测、透视裁行、PP-OCRv4 识别、CTC、置信度过滤、资源释放 |
| `ocr/OcrModels.kt` | `OcrPageResult` / `OcrLine` / `OcrBox` JSON 模型与编解码 |
| `ocr/OcrPostProcessor.kt` | 纯 Kotlin CTC 解码、阅读顺序排序 |
| `data/Models.kt` | 新增 `ocrJsonFileName(pageNumber)`，既有 `PageMeta` 字段不变 |
| `data/ScanRepository.kt` | OCR 原子写入、`ocrTextFile` 更新、裁剪后 OCR 失效、JSON 与图片来源版本校验 |
| `ui/preview/DocumentViewModel.kt` | 批量/单页 OCR、进度、跨页纯文本、复制文本读取 |
| `ui/preview/DocumentScreen.kt` | OCR 卡片、进度、识别入口、查看文字、复制全部 |
| `ui/preview/PagePreviewScreen.kt` | 单页识别/重新识别、复制本页文字、进度 |
| `ui/ocr/OcrTextScreen.kt` / `OcrTextViewModel.kt` | 多页识别文字查看与复制、空页提示 |
| `ui/components/Clipboard.kt` | 统一剪贴板复制 |

### 2.3 可搜索双层 PDF

| 文件 | 说明 |
| --- | --- |
| `pdf/PdfExporter.kt` | PDFBox 重建；JPEG 90 + DCT 原样嵌入；`3 Tr` 不可见文字层；Type0 子集 |
| `pdf/PdfTextLayout.kt` | OCR 归一化坐标 → PDF 左下原点坐标的纯函数 |
| `data/ScanRepository.kt` | 组装每页底图 + OCR JSON，记录导出模式/可搜索页数/字体子集 |

阶段二的原生 `android.graphics.pdf.PdfDocument` 导出路径已不再使用。

### 2.4 AI 找边

| 文件 | 说明 |
| --- | --- |
| `cv/EdgeSegmenter.kt` | AI 找边统一结果接口 |
| `cv/OnnxDocumentSegmenter.kt` | U²-Netp 320×320 推理、960px 掩膜后处理、异常后禁用并回退 |
| `cv/DocumentDetector.kt` | AI 优先 + 阶段 2.5 多策略 OpenCV 兜底；验证 AI 四边形；AI 耗时字段 |
| `camera/DocumentFrameAnalyzer.kt` | AI 尝试/命中/兜底/平均耗时统计写入诊断 |
| `camera/CameraController.kt`、`ui/camera/CameraScreen.kt` | 注入 AI 找边；相机预览/拍照配置未改 |
| `cv/PageProcessor.kt`、`ui/crop/CropViewModel.kt` | 裁剪页高清找边同样先走 AI |

### 2.5 诊断与测试

- 诊断环境区新增 ONNX Runtime 状态；日志新增 ONNX、Model、OCR、PDF、AIEdge 事件。
- 新增 13 个 JVM 单测，测试总数 30：
  - `ocr/OcrPostProcessorTest`：DBNet 文本框阅读顺序、CTC 解码、FloatBuffer 路径；
  - `ocr/OcrModelsTest`：`page_{n}_ocr.json` 往返、未知字段兼容、来源版本字段；
  - `pdf/PdfTextLayoutTest`：OCR 坐标 → PDF 左下原点、字号/基线/水平缩放；
  - `data/ModelsTest`：旧 metadata 兼容、OCR 预留字段、OCR JSON 文件名。

---

## 3. 模型与字体来源、许可、体积、SHA-256

### 3.1 PP-OCRv4 轻量中文模型

| 文件 | 上游 | 许可 | 大小 | SHA-256 |
| --- | --- | --- | ---: | --- |
| `ch_PP-OCRv4_det_mobile.onnx` | PaddleOCR PP-OCRv4；RapidOCR v3.10.0 转 ONNX | Apache-2.0 | 4,745,517 B | `d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9` |
| `ch_PP-OCRv4_rec_mobile.onnx` | 同上 | Apache-2.0 | 10,857,958 B | `48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b` |
| `ppocr_keys_v1.txt` | PaddleOCR `ppocr/utils/ppocr_keys_v1.txt` | Apache-2.0 | 26,250 B | `a1c84d9bdb9ab29043c58896224d32941783eb821629618416dcb08f12886492` |

来源与核验：

- 模型所有者：<https://github.com/PaddlePaddle/PaddleOCR>（Apache-2.0）。
- ONNX 版本发行方：<https://github.com/RapidAI/RapidOCR>（Apache-2.0），
  模型发布路径为 v3.10.0 的 `onnx/PP-OCRv4/`。
- 上述 SHA-256 与 RapidOCR 仓库 `python/rapidocr/default_models.yaml` 注册的
  `SHA256` 逐项一致，并在下载后、打包后再次随机核对。
- RapidOCR `MODEL_LICENSES.md` 明确列出的模型均为 Apache-2.0。
- 未修改、伪造、空壳或重新训练权重；**运行时不会下载模型**。
- 精确资产的下载、校验与安装脚本：`tools/fetch_stage3_models.sh`；已打包位置：
  `app/src/main/assets/models/`。

### 3.2 U²-Netp AI 找边模型

| 文件 | 来源 | 许可 | 大小 | 校验 |
| --- | --- | --- | ---: | --- |
| `u2netp.onnx` | <https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx> | rembg MIT；U²-Net 上游 Apache-2.0 | 4,574,861 B | SHA-256 `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8`；MD5 `8e83ca70e441ab06c318d82300c84806` |

- MD5 与 rembg `rembg/sessions/u2netp.py` 中固定的校验值一致。
- 输入 `[1,3,320,320]` RGB，Imagenet mean/std；首个输出 `[1,1,320,320]` 显著性图。
- 说明：使用的是 U²-Net 作者开源的显著性模型权重，经 rembg 官方发布渠道分发，
  不是文档专用四角回归权重；真实相机场景的效果与耗时需真机继续确认。

### 3.3 PDF 中文字体

| 文件 | 来源 | 许可 | 大小 | SHA-256 |
| --- | --- | --- | ---: | --- |
| `DroidSansFallbackFull.ttf` | AOSP `platform_frameworks_base` `android-4.4.4_r1`，`data/fonts/` | Apache-2.0 | 4,529,044 B | `97320619b0f1ce4a7cda74cf064a0ce44ef3091287bc42755597e177cccf94c2` |

- 下载后计算 Git blob SHA-1 为 `a9df00585a4e44cf91238b7b31385e7e36e1dea7`，与 AOSP 树条目一致。
- 以 Type0/CID 字体子集嵌入（`embedSubset=true`），保存 PDF 时 PDFBox 只嵌入实际
  用到的字形并写入 `ToUnicode` CMap。
- 4.3 MiB 是完整后备字体的体积，不会每份 PDF 都嵌入整份字体；未使用完整 CJK
  OTF/TTC 字体（避免 10～20 MiB 级字体直接塞进 APK/PDF）。

---

## 4. OCR 实现与行为

### 4.1 管线

1. 解码当前页图（成品图优先，无则原图），采样长边 2400px；原图尺寸另记入 JSON。
2. DBNet 检测：最长边 1600、最小边 736、均值/方差 0.5；概率图阈值 0.3，
   2×2 膨胀，轮廓 minAreaRect，框内均值阈值 0.5，unclip 1.6。
3. 文本行四边形统一按 TL/TR/BR/BL 归一化；透视裁切，必要时 90° 旋转；
   识别输入高 48，宽度 320～1280。
4. PP-OCRv4 识别输出 CTC 贪心解码；`blank=0`、字典 6623 字、末尾空格 token，
   类别数 6625；置信度阈值 0.5。
5. 行阅读顺序：先按 y 分行（55% 行高容差），行内从左到右，行间从上到下。
6. 每行保留 `text`、`confidence`、`box`、`points`；整页保存 `fullText`。

### 4.2 持久化与兼容

```text
filesDir/scans/{docId}/
├── metadata.json
├── page_{n}_raw.jpg
├── page_{n}_processed.jpg
├── page_{n}_ocr.txt          # 整页纯文本 UTF-8
├── page_{n}_ocr.json         # 行级文本/置信度/归一化坐标/源图版本
└── export_{docId}.pdf
```

- `metadata.json` 仅写既有 `PageMeta.ocrTextFile = "page_{n}_ocr.txt"`；**没有新增字段**。
- JSON 新文件按 `page_{n}_ocr.json` 派生，旧 metadata 无需迁移。
- 删除页面会同时删除 raw、processed、ocr txt 与 ocr json。
- 若裁剪/滤镜发生变化，成品图提交后旧 OCR 文本/JSON 被清除，`ocrTextFile` 置空；
  页面进入“未识别”状态并提供重新识别。
- 若用户打开裁剪页但未修改角点/滤镜，沿用旧成品图和 OCR，避免无意义重编码。
- OCR 保存前校验源图文件名、`lastModified` 与字节数；识别期间页面被重新裁剪/替换时
  丢弃本次结果并报错，避免同文件名造成坐标错位。
- OCR JSON 的 `sourceFile` / `sourceModifiedMs` / `sourceBytes` 在 PDF 导出时再次
  校验；过期 JSON 只跳过文字层，底图仍导出。

### 4.3 UI

- 文档详情页 OCR 卡片：
  - 显示“已识别 x/y 页”；
  - “识别缺失页 / 重新识别全部”；
  - 进度条 + “已完成 x/y 页、当前第 n 页、累计 k 行”；
  - “查看文字”（多页查看）、“一键复制全部文字”。
- 单页预览页：
  - “识别本页文字 / 重新识别本页”；
  - “复制本页文字”；
  - 未识别/重新裁剪提示；OCR 进度与返回按钮同时可用。
- OCR 运行在 `Dispatchers.Default`/`IO`，使用独立状态，不占用导出 `busy`；
  返回不会被 OCR 阻塞。PDF 导出在 OCR 进行中暂时禁用，避免导出不完整文字层。

---

## 5. 双层可搜索 PDF 实现与验证

### 5.1 实现

- 库：`com.tom-roush:pdfbox-android:2.0.27.0`（传递依赖 BouncyCastle 1.72）。
- 每页底图：
  - 解码成品图（无则原图）→ 重新编码 JPEG 90；
  - `JPEGFactory.createFromByteArray` 以 DCTDecode 原样嵌入，PDFBox 不二次重编码；
  - 页面长边 842pt，短边按图片宽高比，铺满页面。
- 有 OCR JSON 的页面：
  - `PDType0Font.load(..., true)` 创建中文 Type0/CID 子集；
  - 按 OCR `box` 使用 `PdfTextLayout` 转换为左下原点；
  - 逐行 `setRenderingMode(RenderingMode.NEITHER)`（PDF `3 Tr`）；
  - `setHorizontalScaling` 将不可见文字宽度贴合识别框；
  - 字体和 `ToUnicode` 均由 PDFBox 在保存时生成。
- 未 OCR 页面仍正常导出纯图片页。
- 保留 `export_{docId}.pdf`、`.part` + fsync + 原子替换、FileProvider 分享。
- 记录：可搜索页数、OCR 行数、纯图页数、JPEG 质量、嵌入图片字节、字体文件名/是否子集、
  OCR JSON 缺失/失效页数、耗时/文件大小。

### 5.2 构建机验证（桌面 PDFBox 2.0.27，同一字体/核心 API）

验证源码：`tools/stage3_pdf_font_check/Stage3PdfFontCheck.java`。

```text
invisible_tr_count=1 last_tr=3
contains_first_line=true
contains_chinese_mixed=true
contains_english=true
type0=true
to_unicode=true
font_subset_prefix=true
pdf_bytes=51896
```

- 生成 PDF 内容流中确有 `3 Tr`；`/Subtype /Type0`、`/ToUnicode`、
  `+DroidSansFallback` 子集前缀和 `FontFile2` 均存在。
- `PDFTextStripper` 能从不可见文字层抽取中文与英文。
- 这是桌面 PDFBox 验证，不是 Android PDFBox/JNI 运行；最终以真机微信/WPS/Acrobat/
  Chrome 搜索/选词测试为准。

---

## 6. 轻量 AI 找边

- 引擎：与 OCR 共用 ONNX Runtime 1.22.0；模型 `u2netp.onnx` 4.57 MB。
- 输入：320×320 RGB，ImageNet 归一化。
- 后处理：掩膜 min-max → 阈值 0.5 → 960px 工作图 → 9×9 闭运算 + 5×5 开运算 →
  最大轮廓 → 凸包 → epsilon 0.01～0.1 近似四点；面积 ≥8%、长宽比 ≤4。
- 优先级：AI 成功且通过 `DocumentGeometry` 校验 → 直接返回；
  否则完整运行阶段 2.5 的 Canny/LAB/HSV/Sobel 多策略。
- 异常/模型不可用：记录一次 AIEdge 诊断，后续帧禁用 AI 并继续 OpenCV 兜底。
- 诊断统计：会话内 AI 尝试/命中/OpenCV 兜底次数、平均推理耗时。
- 相机既有 4:3 分析流、FIT_CENTER 预览、1x 变焦、全分辨率 JPEG95 拍照均未修改。
- 真实设备性能提示：VPS 主机 U²-Netp 320×320 推理约 0.7～1.0 s；手机端会因 SoC 和
  内存带宽不同。首次模型加载帧会更慢；诊断页有平均耗时供反馈后调优。

---

## 7. 编译、测试与 APK 安全检查

| 检查 | 结果 |
| --- | --- |
| `./gradlew clean assembleDebug` | **BUILD SUCCESSFUL** |
| `./gradlew :app:testDebugUnitTest` | **BUILD SUCCESSFUL，30 tests，0 failures/errors/skips** |
| `./gradlew :app:dependencies --configuration debugRuntimeClasspath` | 成功；22 个顶层依赖 |
| APK package/version | `com.offlinescanner.app` / `0.3.0-stage3` / versionCode 4 |
| minSdk / targetSdk | 26 / 35 |
| Permissions | `CAMERA` + AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` |
| INTERNET / 存储权限 | 未声明 |
| GMS/Firebase/ML Kit/Play Services | 依赖树与 DEX 二进制扫描均为 **NONE** |
| native ABI | 仅 `arm64-v8a`，7 个 `.so` |
| `zipalign -c -P 16 4` | 通过 |
| ELF `LOAD` 对齐 | 7 个 `.so` 全部 `0x4000`（16 KB） |
| APK SHA-256 | `a83dbca98c76bfd84ecd7f53bb82db42016ac14ec5628c8e3ded3bb042d777a0` |

APK 内 `.so`：

| 文件 | 大小 |
| --- | ---: |
| `lib/arm64-v8a/libandroidx.graphics.path.so` | 10,096 B |
| `lib/arm64-v8a/libc++_shared.so` | 1,292,904 B |
| `lib/arm64-v8a/libimage_processing_util_jni.so` | 29,008 B |
| `lib/arm64-v8a/libonnxruntime.so` | 18,214,224 B |
| `lib/arm64-v8a/libonnxruntime4j_jni.so` | 100,600 B |
| `lib/arm64-v8a/libopencv_java4.so` | 23,465,088 B |
| `lib/arm64-v8a/libsurface_util_jni.so` | 4,832 B |

ONNX Runtime 版本取舍：1.20.0 的 `libonnxruntime4j_jni.so` 只有 4 KB ELF 对齐；
升级到 1.22.0 后该库为 16 KB 对齐，同时保留 arm64-only、无 GMS/网络依赖。最终
`zipalign -P 16` 与全部 ELF `LOAD` 检查均通过。

---

## 8. 阶段三真机验收 Checklist

### 8.1 OCR

- [ ] 断网、首次进入文档并点击 OCR；诊断页应出现 ONNX Runtime 成功版本和 OCR 模型
      加载耗时；首次模型解包/会话加载会略慢，后续页应更快。
- [ ] 清晰中文印刷页（含标点、数字、英文）识别：查看进度不卡、返回可用；
      “查看文字”显示多页结果；“复制全部文字”粘贴到备忘录可读。
- [ ] 核对 OCR 日志：每页检测/识别耗时、候选框数、识别行数、平均置信度和保存文件；
      记录手机型号、页数、总耗时，判断性能。
- [ ] 小字、浅色打印、阴影、倾斜（≤约 15°）、混合中英文各测一次；记录漏行/错字，
      提供诊断日志。竖排文字、手写体和复杂多栏表格为已知限制。
- [ ] 在成品图上看 OCR 对齐：识别框由 OCR JSON 提供，PDF 文字层映射在相同页坐标；
      重新裁剪后旧 OCR 应自动清除并提示重新识别。
- [ ] 单页预览页“识别本页 / 重新识别本页 / 复制本页文字”可用；批量识别进行中打开
      页面预览、返回列表不崩溃（OCR 可在后台继续或被 ViewModel 取消）。
- [ ] 原始未处理页也可 OCR；随后裁剪/换滤镜应清除旧 OCR；只保存不修改时 OCR 保留。

### 8.2 双层 PDF

- [ ] 混合导出：部分页已 OCR、部分页未 OCR；PDF 正常打开，页数正确，未识别页为纯图。
- [ ] 微信发送/打开、WPS、Chrome（Android/桌面）、电脑 Acrobat：搜索“中文短语”
      能定位到对应页；在文字区域拖动可选中/复制中文，粘贴文本正确。
- [ ] 对比阶段 2.5：底图清晰度没有因再次压缩下降；文件大小可接受；PDF 页比例、
      方向正确；长页/多页无内存崩溃。
- [ ] 检查日志：字体显示 `DroidSansFallbackFull.ttf` 且子集嵌入=true、可搜索页数/
      行数、JPEG 质量 90、耗时/大小；未识别页数量正确。
- [ ] 修改部分页裁剪/滤镜后重新导出：新页不再带旧坐标，未改页文字层保留。
- [ ] 分享到其他 App 仍通过 FileProvider，目标 App 能读取并搜索文字。

### 8.3 AI 找边与性能

- [ ] 深色/浅色/木纹/重阴影/低反光桌面各拍摄：观察自动叠框出现频率与稳定性，
      对比阶段 2.5；找边失败仍可手动拖四角。
- [ ] 诊断中查看“AI 找边尝试/命中/OpenCV 兜底/平均推理 ms”和策略命中统计；
      记录 AI 帧率是否可接受、是否发热。
- [ ] 如果手机出现 AI 加载失败/异常，应看到一次 AIEdge 错误日志，之后 OpenCV 找边
      仍工作，应用不崩溃。
- [ ] 裁剪页自动找边同样优先 AI；确认裁剪角点与叠框贴合，不出现异常大框。
- [ ] 观察相机首次打开：AI 模型解包与加载会增加首帧延迟；后续帧应稳定。
      若平均耗时过高，可反馈诊断日志，下一轮考虑专用文档分割模型或降频策略。

### 8.4 包体、内存、离线回归

- [ ] 在 Android 15（最好包含 16 KB page-size 设备/系统）安装并启动，确认
      `libonnxruntime.so` 与 `libonnxruntime4j_jni.so` 加载成功。
- [ ] 20 页 OCR 批量识别、50 页 PDF 导出分别观察内存峰值、发热、耗时、是否被杀。
- [ ] 飞行模式下完成拍照→裁剪→OCR→PDF→分享全流程；确认无任何联网行为。
- [ ] 诊断“复制全部”含：ONNX 初始化、模型解包/校验、OCR 模型加载、每页 OCR 耗时/
      行数、PDF 模式/字体子集、AI 统计、最近崩溃堆栈（如发生）。
- [ ] 阶段 2.5 回归：FIT_CENTER 视野、1x 变焦、全分辨率拍照、ENHANCE/BLACK_WHITE、
      手动裁剪、删除/重裁、PDF 文件名与页面比例不变。

---

## 9. 已知限制与下一轮建议

1. **OCR 仅针对中文印刷体**：未打包方向分类模型（cls），未专门处理竖排、手写、
   多栏阅读顺序、表格结构；识别极长页面时当前按单页整图检测，尺寸上限 1600。
2. **速度**：VPS 上 PP-OCRv4 8 行样例检测约 2.7 s、识别约 3.3 s（CPU），手机实际值
   需真机验证；识别采用逐行推理，尚未做批处理。若真机过慢，下一轮可评估批处理、
   线程数和模型量化，但必须保持真实权重/准确度。
3. **AI 找边模型**：U²-Netp 是通用显著性模型，不是专用纸张四角回归模型。VPS 合成图
   验证命中但真实桌面/光照仍需真机测试；若稳定性不足，可评估专用文档分割/四角
   模型（需先确认真实权重、许可和体积，不得用假权重）。
4. **PDF**：Text 层为轴对齐行框，严重旋转的文本行选区可能不够贴合；字体缺字会以
   `?` 写入不可见层并记录诊断。PDFBox 传递引入 BouncyCastle，APK 体积较大；未来
   可评估在真机回归通过后排除未使用的加密相关依赖，但本阶段以可用性优先，不做
   未经验证的裁剪。
5. **状态**：本阶段仅完成 VPS 构建/测试/模型验证；阶段四重命名、拖拽调序、性能/内存
   打磨需等待本清单真机验收结果。
