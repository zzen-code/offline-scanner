# 离线扫描（OfflineScanner）

面向中国大陆 Android 的全离线文档扫描 App。当前完成 **阶段二：OpenCV 自动找边、透视矫正、手动四角、三档滤镜与高清 PDF 导出**。

- 包名：`com.offlinescanner.app`
- 最低系统：Android 8.0（API 26），仅 `arm64-v8a`
- 当前版本：`0.2.0-stage2`（`versionCode = 2`）
- 当前产物：`app/build/outputs/apk/debug/app-debug.apk`
- 阶段一交付文档：[docs/stage1-delivery.md](docs/stage1-delivery.md)
- 阶段二交付文档：[docs/stage2-delivery.md](docs/stage2-delivery.md)

## 1. 版本矩阵

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | OpenJDK 17.0.2 | AGP 8.x 要求 JDK 17 |
| Gradle | 8.9 | 与 AGP 8.7.3 匹配 |
| Android Gradle Plugin | 8.7.3 | 稳定支持 compileSdk 35 |
| Kotlin | 2.0.21 | 与 AGP、Compose Compiler 插件匹配 |
| Compose BOM | 2024.12.01 | Compose UI 1.7.6 / Material3 1.3.1 |
| CameraX | 1.4.1 | Preview / ImageCapture / ImageAnalysis |
| OpenCV | `org.opencv:opencv:4.12.0` | 官方 Maven Central AAR；`OpenCVLoader.initLocal()` |
| compileSdk / targetSdk | 35 / 35 | Android 15 稳定 SDK |
| minSdk | 26 | Android 8.0+ |
| ABI | 仅 `arm64-v8a` | 阶段二 APK 含 5 个 arm64 原生库 |

阶段二 APK 内原生库：

```text
lib/arm64-v8a/libandroidx.graphics.path.so
lib/arm64-v8a/libc++_shared.so
lib/arm64-v8a/libimage_processing_util_jni.so
lib/arm64-v8a/libopencv_java4.so
lib/arm64-v8a/libsurface_util_jni.so
```

OpenCV AAR 自带 `armeabi-v7a`、`x86`、`x86_64` 等其他 ABI，但通过 `ndk.abiFilters` 过滤后**不会进入 APK**。

### VPS 构建环境

本 VPS 无 `sudo`，构建工具安装在用户目录：

- `~/.local/opt/jdk-17.0.2`
- `~/.local/opt/android-sdk`：command-line-tools 19.0、`platforms;android-35`、`build-tools;35.0.0`
- 未安装/启动 Android Studio、模拟器，也未使用 adb 真机调试。

```bash
export JAVA_HOME="$HOME/.local/opt/jdk-17.0.2"
export ANDROID_HOME="$HOME/.local/opt/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"
```

`local.properties` 仅指向本 VPS SDK 路径，提交到其他机器时按本机环境调整。

## 2. 构建与测试

```bash
./gradlew assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`。

镜像开关：

- Maven：`gradle.properties` 默认 `useAliyunMirror=true`（本 VPS 官方源较慢）；网络条件好时可在 `settings.gradle.kts` 支持的基础上改为 `false`。
- Gradle Wrapper：默认腾讯云镜像并校验官方 SHA-256；切回官方源的说明见 `gradle/wrapper/gradle-wrapper.properties`。

## 3. 阶段一基础能力（保留）

- 文档列表、缩略图、页数、创建时间与空状态。
- CameraX `Preview` 与全分辨率 `ImageCapture`；`CAPTURE_MODE_MAXIMIZE_QUALITY`、JPEG 95、最高可用分辨率。
- EXIF 方向矫正：方向正常的 JPEG 保留原始字节；带旋转/镜像标记的图片真实旋转像素；非 JPEG 转 JPEG，透明区域铺白底。
- 相册导入：系统 Photo Picker / SAF，最多 20 张，不需要存储权限。
- 原图安全存储、元数据原子写入、单页/整文档删除、回收目录清理。
- 全局未捕获异常落盘、诊断日志页、一键复制报告。

## 4. 阶段二新增能力

### 4.1 OpenCV 与诊断

- 依赖 `org.opencv:opencv:4.12.0`，应用启动时调用 `OpenCVLoader.initLocal()`。
- 诊断页显示真实初始化结果：`已初始化 · v4.12.0 · X ms` 或失败原因/堆栈；失败不会伪造成成功。
- 实时找边每次检测的耗时记录在内存采样中，复制出的诊断报告附带最近 40 次耗时、累计次数与未找到次数。
- 诊断日志还记录：自动找边耗时、成品图滤镜/分辨率/耗时/大小、PDF 页数/耗时/大小/回退原图页数。

### 4.2 实时找边叠框

- CameraX 新增低分辨率、4:3、`STRATEGY_KEEP_ONLY_LATEST` 的 `ImageAnalysis`，约 160ms 节流并带忙时丢帧。
- `ImageAnalysis` 仅用于找边，不保存分析帧；拍照仍只走 `ImageCapture` 全分辨率路径。
- 处理 `imageInfo.rotationDegrees`：先把分析帧旋转到正向，再检测与归一化。
- Compose Canvas 叠框按 `PreviewView` 的 `FILL_CENTER` 规则计算显示矩形和裁剪偏移；前置摄像头对 x 做镜像。
- 检测角点统一输出 0.0～1.0 归一化坐标；前置/后置、竖屏/横屏均已适配。

### 4.3 文档检测与几何

- `DocumentDetector`：缩小工作图（最长边 800）→ 灰度 → 高斯模糊 → Canny → 闭运算/膨胀 → 轮廓筛选最大合理四边形；Canny 失败时回退自适应阈值与 Otsu 亮度分割。
- 过滤：轮廓面积过小/过大、贴满画面四边的边框候选、非四边形、非凸、角点越界、面积过小。
- `DocumentGeometry` 为纯 Kotlin 几何：
  - 四角稳定排序为左上、右上、右下、左下（屏幕坐标顺时针）；
  - 归一化坐标与像素坐标互转、越界钳制；
  - 目标宽高按上下/左右四条边实际像素距离计算；
  - 长边上限 3500px，超过才等比缩小，较小原图不做无意义放大；
  - 非法/反向/退化/自相交四边形返回无效。
- 透视拉平用 `warpPerspective`，目标尺寸由 `DocumentGeometry.targetSize` 计算，插值 `INTER_CUBIC`，边界复制避免黑边。

### 4.4 裁剪与滤镜

- 相机新拍完成后直接进入裁剪与滤镜页；相册导入（首页新文档或文档详情追加）成功后，首个新页自动进入裁剪页。
- 文档详情中每页都有「裁剪 / 滤镜」或「重新裁剪」按钮，可随时重新编辑。
- 编辑区显示正向原图采样、四角与连线、裁剪区域外压暗；拖动热区半径 34dp，拖动时在另一侧显示局部放大镜与十字，避免手指遮挡纸角。
- 角点非法时实时提示并禁用保存。
- 三档滤镜：
  - `ORIGINAL`：保留颜色与纸面质感，仅透视拉平。
  - `ENHANCE`：LAB 亮度背景光照估计 + 去阴影归一化 + CLAHE(2.0, 8×8) + 轻微 USM 锐化，保留色度与细笔画。
  - `BLACK_WHITE`：去阴影归一化后高斯平滑，再做自适应阈值（阈值窗口随分辨率调整、无强腐蚀），降低噪点与断笔。
- 拖动角点/切换滤镜后约 160ms 防抖生成快速预览（使用采样原图）；保存时始终从全分辨率原图生成 `page_{n}_processed.jpg`，JPEG 质量 92。
- 保存后原子更新 `metadata.json` 的 `corners`、`filter`、`processedFile`；旧成品先备份，失败时回滚。

### 4.5 多页 PDF 与分享

- 文档详情页提供「导出 PDF」和「分享 PDF」，页面按 `pages` 顺序导出。
- 优先使用 `processedFile`；不存在时回退 `rawFile`，并在诊断日志记录回退页数。
- 使用 Android 原生 `PdfDocument` 写入 `export_{docId}.pdf`。
- 每页长边 842pt，短边按该图片宽高比计算；图片等比铺满整页，无拉伸、无额外留边。
- 页面图先按 JPEG 质量 **90** 预编码，再交给 `PdfDocument`（控制在 85～92）。
  - 说明：部分 Android ROM 的 `PdfDocument` 内部会再次编码，无法通过公开 API 指定最终压缩参数；本应用控制进入原生文档管线的嵌入图质量为 90。
- 分享通过已配置的 FileProvider（`${applicationId}.fileprovider`）生成 `content://` URI、授予临时读权限并调起系统分享面板；支持微信、文件管理器、PDF 阅读器等。

## 5. 数据与目录（保持阶段一 schema）

```text
filesDir/scans/{docId}/
├── metadata.json
├── page_{n}_raw.jpg          # 阶段一：全分辨率正向原图
├── page_{n}_processed.jpg    # 阶段二：裁剪/滤镜成品图
├── page_{n}_ocr.txt          # 阶段三
└── export_{docId}.pdf        # 阶段二：多页 PDF
```

`metadata.json` 关键字段保持兼容：

```json
{
  "schemaVersion": 1,
  "docId": "uuid",
  "name": "扫描件 2026-12-23 09:30",
  "createdAt": 1797900000000,
  "updatedAt": 1797900000000,
  "pages": [
    {
      "id": "uuid",
      "rawFile": "page_1_raw.jpg",
      "processedFile": "page_1_processed.jpg",
      "filter": "ENHANCE",
      "corners": [
        {"x": 0.08, "y": 0.06},
        {"x": 0.92, "y": 0.08},
        {"x": 0.9, "y": 0.93},
        {"x": 0.07, "y": 0.91}
      ],
      "ocrTextFile": null,
      "width": 3000,
      "height": 4000,
      "source": "CAMERA",
      "addedAt": 1797900000000
    }
  ],
  "nextPageNumber": 2
}
```

- 新字段没有增加；阶段一数据可直接读取。未处理页面的 `processedFile` 仍为 `null`。
- 角点固定顺序：左上、右上、右下、左下；归一化 0.0～1.0，相对正向原图。
- 页面编号单调递增，删除后不重排；`nextPageNumber` 避免覆盖。
- `export_{docId}.pdf` 为可重新生成的派生文件，不写入元数据。

## 6. 代码结构

```text
ui/           list、camera、crop、preview、logs、components、AppNav、Theme
camera/       CameraController、DocumentFrameAnalyzer、EdgeOverlayState
cv/           OpenCvRuntime、DocumentGeometry、DocumentDetector、PreviewOverlayMapper
              PageProcessor、ImageNormalizer、ImageSampling
pdf/          PdfExporter
data/         Models、ScanRepository
debug/        DiagnosticsLog、崩溃捕获
ocr/          阶段三预留
```

## 7. 离线、隐私与依赖边界

- Manifest 仅声明 `CAMERA`（另含 AndroidX 自动注入的非导出动态接收器内部权限）；**没有 INTERNET 权限**。
- 无 GMS、Firebase、ML Kit、广告 SDK、云端 API；不搭建后端；不需要账号。
- 阶段二运行时依赖：AndroidX、Kotlin、Kotlinx Serialization、CameraX、ExifInterface、`org.opencv:opencv:4.12.0`。
- 未引入 PaddleOCR、OCR 模型权重或双层可搜索 PDF；这些属于阶段三。
- 不下载外部模型权重；OpenCV 为官方 Maven AAR，不是来源不明的预编译包。
- 所有扫描文件与 PDF 只保存在应用私有目录，`allowBackup=false`。

## 8. 阶段边界

阶段二**未包含**（留待后续）：

- 中文离线 OCR、纯文本复制、真正可搜索的双层 PDF（阶段三）。
- 文档重命名、多页拖拽调序、预览帧率/内存进一步打磨（阶段四）。
- 厚书曲面展平、去手指、去手写笔迹、去摩尔纹等高级恢复。

## 9. 真机验收与诊断

1. 安装 `app/build/outputs/apk/debug/app-debug.apk`（arm64-v8a, Android 8.0+）。
2. 按 `docs/stage2-delivery.md` 的 Checklist 测试找边框、手动拖角、三档滤镜、多页 PDF 与微信分享。
3. 问题反馈：首页右上角 **i** → 诊断日志 →「复制全部」，粘贴发送即可。报告包含 OpenCV 初始化耗时/版本、最近实时找边耗时样本、成品图处理耗时与最近崩溃堆栈。
