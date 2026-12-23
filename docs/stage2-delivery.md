# 离线扫描 App · 阶段二交付与验收文档

> **历史文档**：阶段 2.5 已修复预览视野、提升找边召回并重做去阴影滤镜，最新交付内容见 [stage2.5-delivery.md](stage2.5-delivery.md)。本文保留为阶段二记录。

## 0. 文档信息

| 项目 | 内容 |
| --- | --- |
| 应用 | 离线扫描（OfflineScanner） |
| 包名 | `com.offlinescanner.app` |
| 版本 | `0.2.0-stage2`（`versionCode = 2`） |
| 阶段 | 阶段二：OpenCV 自动找边、透视矫正、手动裁剪、三档滤镜、高清 PDF 导出与系统分享 |
| 完成日期 | 2026-12-23 |
| 适用设备 | Android 8.0（API 26）及以上，`arm64-v8a` |
| 构建环境 | Debian 13 x86_64；OpenJDK 17.0.2；Gradle 8.9；AGP 8.7.3；Kotlin 2.0.21；compileSdk/targetSdk 35 |
| 当前状态 | VPS 编译、单元测试、依赖与 APK 扫描全部通过；**待真机验收** |

阶段一交付文档（历史）：[stage1-delivery.md](stage1-delivery.md)

---

## 1. 交付物

| 交付物 | 位置 |
| --- | --- |
| Debug APK | `/home/dsh/workspace/offline-scanner/app/build/outputs/apk/debug/app-debug.apk` |
| APK 大小 | **36,519,862 字节（约 34.83 MiB / 36.52 MB）** |
| APK SHA-256 | `bfcc84f374557ce830fd10500448c913e121548e7095c6992c0a824ea847bc55` |
| 工程根目录 | `/home/dsh/workspace/offline-scanner` |
| 工程说明 | `README.md` |
| 依赖树 | `dependencies-debugRuntimeClasspath.txt` |
| 单元测试结果 | `app/build/test-results/testDebugUnitTest/` |
| 本阶段报告 | `docs/stage2-delivery.md` |

与阶段一 APK 对比：

| 项目 | 阶段一 | 阶段二 | 变化 |
| --- | --- | --- | --- |
| 大小 | 11,341,390 字节（10.82 MiB） | 36,519,862 字节（34.83 MiB） | +25,178,472 字节（+24.01 MiB） |
| versionName | 0.1.0-stage1 | 0.2.0-stage2 | — |
| 原生库数量 | 3 | 5 | 增加 `libopencv_java4.so`、`libc++_shared.so` |
| 运行时顶层依赖数 | 19 | 20 | 增加 `org.opencv:opencv:4.12.0` |

---

## 2. 新增 / 修改的关键文件

### 2.1 构建与依赖

- `gradle/libs.versions.toml`：新增 `opencv = "4.12.0"` 与 `org.opencv:opencv`。
- `app/build.gradle.kts`：版本升级为 `0.2.0-stage2` / `versionCode 2`；加入 OpenCV；保留 `abiFilters = arm64-v8a` 与既有内存参数。
- `gradle.properties`：保留 `useAliyunMirror=true`、低内存构建配置与 Wrapper 的腾讯云镜像/官方 SHA-256。
- `AndroidManifest.xml`：**未改动**；仍只有 `CAMERA`，无 `INTERNET`，FileProvider 继续暴露私有 `scans/`。

### 2.2 OpenCV 初始化与诊断

- 新增 `cv/OpenCvRuntime.kt`：进程级调用 `OpenCVLoader.initLocal()`，记录版本、耗时、失败堆栈。
- 修改 `OfflineScannerApp.kt`：启动时先安装崩溃捕获，再初始化 OpenCV，再创建数据仓库。
- 修改 `ui/logs/DiagnosticsViewModel.kt` / `DiagnosticsScreen.kt`：OpenCV 状态改为真实初始化结果、版本与耗时。
- 修改 `debug/DiagnosticsLog.kt`：新增实时找边耗时内存采样（最近 40 次 + 累计/未找到次数），并纳入一键复制报告。

### 2.3 实时找边与叠加框

- 修改 `camera/CameraController.kt`：保留原 `ImageCapture` 全分辨率配置；新增低清 `ImageAnalysis`（目标 960×720、4:3、`KEEP_ONLY_LATEST`），约 160ms 节流与忙时丢帧；取消/重建时清理分析器。
- 新增 `camera/DocumentFrameAnalyzer.kt`：`ImageProxy.toBitmap()` 后按 `imageInfo.rotationDegrees` 转为正向，再检测；每次检测写入诊断采样。
- 新增 `camera/EdgeOverlayState.kt`：角点、正向帧宽高比、检测耗时与命中状态。
- 修改 `ui/camera/CameraScreen.kt`：Compose Canvas 叠加半透明轮廓、边线与角点；按分析帧宽高比和 `FILL_CENTER` 规则计算显示矩形；前置摄像头镜像 x；底部显示“已框选文档 / 实时找边不可用”等状态。
- 新增 `cv/PreviewOverlayMapper.kt`：叠加框坐标映射纯逻辑，并有 JVM 测试。
- 修改 `ui/camera/CameraViewModel.kt`：拍照保存事件携带新页面 `pageId`，用于直接进入裁剪页。

### 2.4 检测、几何与成品处理

- 新增 `cv/DocumentGeometry.kt`：四角稳定排序、像素/归一化互转、面积/凸性/顺时针方向校验、退化/越界过滤、目标宽高计算。
- 新增 `cv/DocumentDetector.kt`：缩小 → 灰度 → 高斯模糊 → Canny → 闭运算/膨胀 → 轮廓近似与最大合理四边形筛选；Canny 失败时回退自适应阈值与 Otsu 分割。
- 新增 `cv/ImageSampling.kt`：统一缩略图/编辑预览/预览渲染的采样解码与 OOM 重试。
- 新增 `cv/PageProcessor.kt`：
  - 全分辨率原图 → 透视拉平 → ORIGINAL / ENHANCE / BLACK_WHITE → JPEG 92 成品图；
  - ENHANCE：LAB 的 L 通道背景光照估计（闭运算 + 高斯模糊）去阴影 → CLAHE(2.0, 8×8) → 轻微 USM（1.25 / -0.25）；
  - BLACK_WHITE：去阴影归一化 → 3×3 高斯 → 温和自适应阈值（块大小随分辨率调整，无强腐蚀）；
  - 所有 `Mat` 在 `finally` 中 release，Bitmap 在调用方或 finally 中 recycle；
  - 预览基于采样图，保存始终基于全分辨率原图。
- 修改 `data/Models.kt`：增加从 `page_{n}_raw.jpg` 解析编号、推导 `page_{n}_processed.jpg` 的兼容 helper；schema 不变。
- 修改 `data/ScanRepository.kt`：
  - `processPage`：校验角点 → 生成成品图 → 备份旧成品 → 原子写 `metadata.json`（`corners`、`filter`、`processedFile`、`updatedAt`）→ 失败回滚；
  - `exportPdf`：按页面顺序选择成品图，缺失时回退原图，调用 PDF 导出器并记录日志。

### 2.5 裁剪、滤镜页面与入口

- 新增 `ui/crop/CropScreen.kt`：
  - 正向原图采样编辑区 + 4 个角点/连线 + 裁剪区域外压暗；
  - 34dp 拖拽热区，拖动时在远离手指的一侧显示局部放大镜与十字；
  - 非法角点实时提示并禁用保存；
  - 三档滤镜一键切换；
  - 约 160ms 防抖预览、预览尺寸/加载与错误提示；
  - 保存按钮与保存中遮罩/返回拦截。
- 新增 `ui/crop/CropViewModel.kt`：
  - 自动找边（未处理页）或沿用已保存角点（已处理页）；
  - 角点拖动/滤镜预览生成（串行、请求序号去重、`NonCancellable` + 结果回收）；
  - 保存成品图并发出完成事件；
  - 预览 Bitmap 由 ViewModel 延迟回收，避免配置变更时仍被 Composition 使用。
- 修改 `ui/AppNav.kt`：新增 `crop/{docId}/{pageId}?fromNew=...` 路由；相机保存后移除相机页并进入裁剪页；从首页/详情/相册导入均可进入裁剪页；返回逻辑根据是否新文档切换。
- 修改 `ui/list/HomeViewModel.kt` / `HomeScreen.kt`：首页相册导入成功后进入首个新页面的裁剪页。
- 修改 `ui/preview/DocumentViewModel.kt` / `DocumentScreen.kt`：
  - 相册追加成功后对首个新页自动打开裁剪；
  - 每页「查看」「裁剪 / 滤镜 / 重新裁剪」入口；
  - 未处理页显示“待处理”，成品页显示滤镜标签；
  - 「导出 PDF」「分享 PDF」按钮；
  - 处理/导出期间禁用返回与操作。
- 修改 `ui/preview/PagePreviewScreen.kt`：优先展示成品图并显示滤镜标签/字节数；没有成品时回退原图。

### 2.6 PDF 与分享

- 新增 `pdf/PdfExporter.kt`：Android 原生 `PdfDocument`，逐页长边 842pt，按图片严格比例铺满页面；JPEG 质量 90 预编码；`.part` + fsync + 原子替换；每页 Bitmap 立即 recycle。
- FileProvider 复用阶段一配置；分享使用 `content://` URI + `FLAG_GRANT_READ_URI_PERMISSION` 调起系统分享面板。

---

## 3. OpenCV 集成方式

- 坐标：`org.opencv:opencv:4.12.0`（Maven Central / 阿里云 Maven 镜像），通过 Gradle 依赖引入，**不是手工放入的未知 AAR**。
- 初始化：`OpenCVLoader.initLocal()`；未使用已废弃的 `initDebug()`，不依赖 OpenCV Manager。
- 运行库：
  - `libopencv_java4.so`（arm64-v8a，23,465,088 字节）
  - `libc++_shared.so`（arm64-v8a，1,292,904 字节）
  - OpenCV AAR 的 `armeabi-v7a / x86 / x86_64` 库被 `abiFilters` 排除，未进入 APK。
- 兼容性：OpenCV AAR `minSdk` 为 21，本应用 minSdk 26；`compileSdk 35 / JDK 17 / Kotlin 2.0.21` 下编译、打包均通过。
- 未引入 OCR 模型、PaddleOCR、ML Kit 或任何云端 SDK；未创建任何空模型/假权重。
- 加载的 OpenCV arm64 `.so` 段对齐为 16KB（`LOAD ... 0x4000`），可用于 Android 15 的 16KB page-size 设备检查。

---

## 4. 编译与单元测试结果

### 4.1 编译

```bash
./gradlew assembleDebug
```

结果：`BUILD SUCCESSFUL`。最终无 Kotlin 编译警告/错误，APK 已生成。

### 4.2 JVM 单元测试

```bash
./gradlew :app:testDebugUnitTest
```

结果：3 个测试类、**12 个测试全部通过，0 失败**。

| 测试类 | 数量 | 覆盖 |
| --- | --- | --- |
| `DocumentGeometryTest` | 4 | 四角稳定排序、归一化/像素互转、目标尺寸与长边上限、退化/越界/反向/自相交过滤 |
| `PreviewOverlayMapperTest` | 4 | `FILL_CENTER` 横竖屏裁剪偏移、前置镜像、非法输入 |
| `ModelsTest` | 4 | 阶段一元数据往返、缺省兼容、导入提示、固定文件名 |

说明：CameraX、OpenCV 原生调用、PdfDocument、FileProvider 分享必须真机验证，JVM 测试不能替代。

---

## 5. 无 GMS / 无 INTERNET 复查

### 5.1 依赖树

```bash
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

结果见 `dependencies-debugRuntimeClasspath.txt`：

- 顶层运行时依赖 20 个，新增唯一外部大依赖为 `org.opencv:opencv:4.12.0`。
- 搜索 `gms / firebase / mlkit / play-services / billing`：**NONE**。

### 5.2 APK 反扫描

对 APK 内所有 `.dex`、`.xml`、`.json`、`.properties`、`.txt` 条目扫描：

| 特征 | 命中数 |
| --- | --- |
| `com/google/android/gms` | 0 |
| `com/google/firebase` | 0 |
| `com/google/mlkit` | 0 |
| `play-services` | 0 |
| `firebase` | 0 |
| `mlkit` | 0 |
| `org/opencv`（DEX） | 3 个 DEX，确认 OpenCV Java API 已打包 |

### 5.3 Manifest 与权限

- `versionCode=2`，`versionName=0.2.0-stage2`，`minSdk=26`，`targetSdk=35`，`native-code=arm64-v8a`。
- 权限只有：
  - `android.permission.CAMERA`
  - `com.offlinescanner.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`（AndroidX 自动注入的内部组件权限）
- **没有 `INTERNET`**；APK 内 Manifest 未出现 internet 声明。
- 仍不需要存储权限；相册通过系统选择器/SAF，PDF 通过 FileProvider 分享。

### 5.4 APK 内 `.so` 列表

```text
lib/arm64-v8a/libandroidx.graphics.path.so          10,096 bytes
lib/arm64-v8a/libc++_shared.so                   1,292,904 bytes
lib/arm64-v8a/libimage_processing_util_jni.so      29,008 bytes
lib/arm64-v8a/libopencv_java4.so                23,465,088 bytes
lib/arm64-v8a/libsurface_util_jni.so                4,832 bytes
```

仅存在 `arm64-v8a`，无其他 ABI；未出现重复 `.so` 合并错误。

---

## 6. 实现说明与平台边界

1. **全分辨率拍照路径保持不变**：`ImageCapture` 仍使用 `CAPTURE_MODE_MAXIMIZE_QUALITY`、JPEG 95、`HIGHEST_AVAILABLE_STRATEGY`。`ImageAnalysis` 只使用低清流，不保存分析帧。
2. 个别机型的 CameraX 硬件流组合可能限制 “Preview + ImageAnalysis + 高分辨率 ImageCapture” 同时使用；拍照后请核对页面像素尺寸，如明显低于阶段一，请把诊断报告与顶部分辨率标签发回。这是设备/相机 HAL 组合差异，不在相册导入路径中。
3. **自动找边失败**：返回 null，裁剪页使用整页四角并给出提示；用户可拖动四角。相机预览叠框会消失，但不影响拍照。
4. **成品图尺寸**：按原图四边实际像素距离计算，长边超过 3500px 才等比缩小；小于上限不放大。`processedFile` 保存全分辨率成品，JPEG 质量 92。
5. **PDF 尺寸与质量**：每页长边 842pt，短边按图片比例计算；先以 JPEG 90 预编码再交给原生 `PdfDocument`。不同 ROM 的 `PdfDocument` 可能内部再编码，这是 Android 公开 API 的限制；如果真机发现 PDF 过大或不够清晰，可据验收结果调整预编码质量或后续改为自写 PDF 图像流（不改变“原生 PdfDocument”阶段要求）。
6. **角点顺序**：固定左上、右上、右下、左下（屏幕坐标顺时针）；反向、凹、自相交、越界或面积过小的四边形会被拒绝，不能保存。
7. **相册导入后的自动裁剪**：首页新建文档或详情追加时，首个新页自动进入裁剪页；其余页面留在文档详情显示「待处理」，可逐页进入「裁剪 / 滤镜」。
8. **阶段二不包含**：OCR、可搜索双层 PDF、文档重命名、拖拽调序、曲面展平、去手写/去手指等；验收时不要把这些当作阶段二缺陷。

---

## 7. 真机验收 Checklist

建议固定一组测试图（正常 JPG、带 EXIF 方向 6/8 的 JPG、透明 PNG、A4 合同/发票/PPT 各一张），先用同一组图对比阶段一与阶段二。

### 7.1 安装与兼容

- [ ] 飞行模式下安装 APK 并启动，无联网要求、无 GMS 提示。
- [ ] 打开诊断日志，OpenCV 显示真实版本 `v4.12.0` 和初始化耗时（不是“未接入”）；失败时应显示失败原因/堆栈并可复制。
- [ ] 阶段一已有文档仍能打开，旧 `metadata.json` 没有丢失。

### 7.2 实时找边叠框

- [ ] 相机预览中出现半透明四边形轮廓、边线与四个角点；提示在“已框选文档 / 让文档尽量占满取景框”之间切换。
- [ ] 纸张放在浅色桌面、深色桌面、低光/阴影下各测试一次；在正常光下角点明显贴合纸张，极少错位。
- [ ] 手机旋转成横屏后重新进入相机，叠框仍在正确位置；前置摄像头测试一次，叠框未左右镜像错位。
- [ ] 连续预览一段时间不频繁掉帧/明显发热；画面移动时叠框延迟在可接受范围内（约 6 次/秒检测）。
- [ ] 预览帧中无“保存预览图”路径；拍照结果像素尺寸仍是全分辨率（对照相机顶部标签与页面属性）。

### 7.3 自动找边、手动拖拽与保存

- [ ] 相机拍照后直接进入「裁剪与滤镜」页；提示“已自动识别文档边缘”或“未识别到完整文档，已使用整页四角”。
- [ ] 自动识别失败时仍能拖动四个角点；拖动热区足够大，纸张角不贴手也可抓住。
- [ ] 拖动时任一角点时，另一侧出现局部放大镜/十字，能避开手指看到真实纸角；边线与角点跟随。
- [ ] 故意把角点拖成交叉/凹形/极小区域，预览提示无效且「保存成品图」按钮禁用。
- [ ] 保存后进入文档详情，页面卡片显示滤镜标签；缩略图和「查看」显示成品图，页面不再标“待处理”。
- [ ] 点击「重新裁剪」再次进入裁剪页，角点、滤镜与第一次保存的一致。

### 7.4 三档滤镜画质

- [ ] `ORIGINAL`：透视拉平正确，文字清晰、颜色接近原图、无明显黑边/白边。
- [ ] `ENHANCE`：阴影明显减轻，纸面更亮更均匀，文字边缘锐利但没有明显白边；细笔画/小字不断线。
- [ ] `BLACK_WHITE`：背景干净、黑字清晰；无大面积黑白噪点，细笔画不因过度二值化断裂。
- [ ] 拖动角点或切换滤镜后，预览在约 0.2～1 秒内更新；预览卡顿主要来自低端机 CPU，但不影响保存全分辨率成品。
- [ ] 将同一页先在 ORIGINAL 保存，再切到 ENHANCE / BLACK_WHITE 重新保存，文档卡片与全屏预览都同步更新。

### 7.5 相册导入

- [ ] 首页从相册导入 2～3 张固定测试图：导入完成后自动进入首个新页的裁剪页；返回/保存后文档详情页面数正确。
- [ ] 详情页「相册添加」一次选择 2 张：进入首个新页裁剪页；其余页保持「待处理」，可手动逐页裁剪。
- [ ] 带 EXIF 旋转的 JPG 显示方向正确；透明 PNG 转 JPEG 后白底、内容完整。
- [ ] 全流程无存储权限申请弹窗。

### 7.6 PDF 导出与分享

- [ ] 文档包含 2 页以上（其中至少 1 页已处理、1 页未处理），点击「导出 PDF」；提示真实文件名、页数、大小。
- [ ] 诊断日志出现 PDF 导出记录：页数、耗时、文件大小、回退原图页数。
- [ ] 点击「分享 PDF」，系统分享面板出现；分享到微信/文件管理器/PDF 阅读器均能打开。
- [ ] PDF 页数与文档页数一致；页面比例与图片一致，无拉伸、无额外大白边/黑边；文字放大后仍清晰，文件大小合理。
- [ ] 文件被其他应用打开时不出现 FileProvider `FileUriExposedException` 或权限拒绝。
- [ ] 如条件允许，用电脑 PDF 阅读器确认可复制文字/可搜索（阶段二未做 OCR，纯扫描件 PDF 不可搜索属于正常）。

### 7.7 稳定性与日志

- [ ] 连续拍摄 5～10 页、每页裁剪并保存，不崩溃、不 OOM；返回首页后文档排序正确。
- [ ] 导出 5 页以上 PDF，观察内存与耗时；期间返回键被禁用，导出完成后恢复正常。
- [ ] 强制停止 App 后重开，文档、成品图和 PDF 仍在。
- [ ] 诊断日志「复制全部」可贴出以下信息：OpenCV 初始化、实时找边最近 40 次耗时、每次成品图滤镜/分辨率/耗时、PDF 页数/耗时/回退原图页数、最近崩溃堆栈。
- [ ] 如出现问题时，请附上：复现步骤、预期/实际、诊断报告全文、对应测试图，便于定位。

### 7.8 本轮不验收

- 中文 OCR 识别与复制、双层可搜索 PDF（阶段三）。
- 文档重命名、多页拖拽调序、曲书展平、去手写/去手指/去摩尔纹（后续阶段）。

---

## 8. 后续计划

- **阶段三**：PaddleOCR Lite 中文印刷体离线模型；OCR 结果保存 `page_{n}_ocr.txt` 并更新 `ocrTextFile`；真正跨阅读器可搜索/可选词复制的双层 PDF。
- **阶段四**：文档重命名、删除、排序、多页拖拽；预览帧率节流；Bitmap/Mat 生命周期与内存进一步优化。

---

*文档版本：v1.0（阶段二交付） · 生成日期：2026-12-23*
