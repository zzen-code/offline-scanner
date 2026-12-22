# 离线扫描 App · 阶段一交付与验收文档

## 0. 文档信息

| 项目 | 内容 |
| --- | --- |
| 应用名称 | 离线扫描（OfflineScanner） |
| 包名 | `com.offlinescanner.app` |
| 当前版本 | `0.1.0-stage1`（`versionCode = 1`） |
| 当前阶段 | 阶段一：工程骨架、全分辨率拍照、相册导入、原图预览删除与诊断页 |
| 交付日期 | 2026-12-22 |
| 适用系统 | Android 8.0（API 26）及以上，`arm64-v8a` 设备 |
| 目标市场 | 中国大陆 Android，全离线、零服务器、无水印 |
| 构建环境 | Debian 13 x86_64；OpenJDK 17.0.2；Gradle 8.9；AGP 8.7.3；Android SDK 35 |
| 当前状态 | VPS 编译、静态检查和 JVM 单元测试通过；**真机验收待完成** |

> 本阶段**不包含**自动找边、透视拉平、滤镜、PDF 导出和 OCR。这些属于阶段二、阶段三，验收时不应作为阶段一缺陷记录。

---

## 1. 阶段交付物

| 交付物 | 位置 / 说明 |
| --- | --- |
| Debug APK | `/home/dsh/workspace/offline-scanner/app/build/outputs/apk/debug/app-debug.apk` |
| APK 大小 | 11,341,390 字节（约 10.82 MiB） |
| APK SHA-256 | `2603d72089b84451b37dc90d7dbe26cd7bd77110b58d55a11c2f4c767b2ae038` |
| 工程根目录 | `/home/dsh/workspace/offline-scanner` |
| 工程说明 | `/home/dsh/workspace/offline-scanner/README.md` |
| 依赖树报告 | `/home/dsh/workspace/offline-scanner/dependencies-debugRuntimeClasspath.txt` |
| 单元测试报告 | `/home/dsh/workspace/offline-scanner/app/build/test-results/testDebugUnitTest/` |

APK 为 debug 签名，可直接安装到开启了“允许安装未知来源应用”的 Android 8.0+ arm64 真机。不需要 Google Play 服务。

---

## 2. 环境与版本矩阵

### 2.1 版本选择

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | OpenJDK 17.0.2 | AGP 8.x 要求 JDK 17 |
| Gradle | 8.9 | 与 AGP 8.7.3 匹配的官方推荐版本 |
| Android Gradle Plugin | 8.7.3 | 稳定支持 compileSdk 35、JDK 17、Gradle 8.9 |
| Kotlin | 2.0.21 | 与 AGP 8.7.3、Compose Compiler 插件匹配 |
| Compose BOM | 2024.12.01 | 解析为 Compose UI 1.7.6、Material3 1.3.1 |
| CameraX | 1.4.1 | 稳定版，支持 `ResolutionSelector` 和最高分辨率策略 |
| compileSdk / targetSdk | 35 / 35 | Android 15 稳定 SDK |
| minSdk | 26 | Android 8.0 及以上 |
| 原生 ABI 过滤 | 仅 `arm64-v8a` | 在 `defaultConfig.ndk.abiFilters` 中固定 |
| Kotlinx Serialization JSON | 1.7.3 | `metadata.json` 与诊断日志序列化 |
| ExifInterface | 1.3.7 | 读取 EXIF 方向 |

### 2.2 VPS 环境处理

VPS 初始没有 JDK、Android SDK 和 Gradle，当前用户也没有密码 sudo 权限。因此构建工具都安装在用户目录，不修改系统目录：

- `~/.local/opt/jdk-17.0.2`
- `~/.local/opt/android-sdk`
  - command-line tools 19.0
  - `platforms;android-35`
  - `build-tools;35.0.0`
  - `platform-tools`（安装但未使用 adb）
- Gradle 8.9 通过 Wrapper 使用

没有安装 Android Studio，没有创建或启动模拟器，没有执行 adb 真机调试。

### 2.3 镜像与网络

- Maven：`settings.gradle.kts` 保留阿里云镜像开关；`gradle.properties` 中 `useAliyunMirror=true` 为本 VPS 实测后的默认值。网络条件好时可改为 `false`。
- Gradle Wrapper：默认从腾讯云镜像下载 Gradle 8.9，并配置官方 SHA-256 校验；[gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties) 中保留了切回官方源的说明。
- 未使用任何代理或自定义二进制。

---

## 3. 阶段一功能清单

| 功能 | 状态 | 说明 |
| --- | --- | --- |
| 工程骨架 | 已完成 | Kotlin + Compose + Material 3 + ViewModel / StateFlow + Navigation |
| 文档列表页 | 已完成 | 按最近更新时间排序，首页缩略图、页数、创建时间、空状态 |
| 相机权限流程 | 已完成 | 首次进入请求 CAMERA；拒绝后可重新授权或跳转系统设置 |
| CameraX 预览 | 已完成 | `Preview` 只负责取景，不保存预览帧 |
| 全分辨率拍照 | 已完成 | `ImageCapture`，`CAPTURE_MODE_MAXIMIZE_QUALITY`、`HIGHEST_AVAILABLE_STRATEGY`、JPEG 95、4:3 优先并自动回退 |
| EXIF 方向矫正 | 已完成 | 带旋转/镜像标记的图片实际旋转像素；方向正常的 JPEG 原字节保留；非 JPEG 转正向 JPEG |
| 相册选图导入 | 已完成 | 系统 Photo Picker / SAF，可多选最多 20 张，不需要存储权限 |
| 新建文档 / 追加页面 | 已完成 | 首页导入生成新文档；文档详情页可拍照追加或从相册添加 |
| 文档详情页 | 已完成 | 页面列表、页数、像素尺寸、来源、文件大小、滤镜标签 |
| 原图预览 | 已完成 | 全屏黑底预览；原始文件全分辨率保存，界面按屏幕尺寸采样显示 |
| 删除页面 | 已完成 | 单页删除并更新元数据；页面文件编号保持稳定、不重排 |
| 删除整个文档 | 已完成 | 目录先原子移入 `filesDir/trash`，再更新列表并尽力清理 |
| 全局异常捕获 | 已完成 | 未捕获异常先写入本地诊断日志，再交还系统默认处理器 |
| 诊断日志页 | 已完成 | 设备信息、OpenCV 状态、每张原图尺寸/耗时、最近日志、复制全部、清空 |
| FileProvider | 已配置 | authority `com.offlinescanner.app.fileprovider`，`exported=false`，仅暴露 `scans/`，为阶段二分享做准备 |
| OpenCV 找边与滤镜 | 未开始 | 阶段二 |
| PDF 导出与分享 | 未开始 | 阶段二 |
| 离线 OCR 与双层 PDF | 未开始 | 阶段三 |

---

## 4. 数据结构与目录约定

### 4.1 文档目录

```text
filesDir/scans/{docId}/
├── metadata.json
├── page_{n}_raw.jpg
├── page_{n}_processed.jpg   # 阶段二起生成
├── page_{n}_ocr.txt         # 阶段三起生成
└── export_{docId}.pdf       # 阶段二起生成
```

- 每个文档一个独立目录，目录名即 `docId`。
- 元数据和诊断日志均采用“临时文件 + fsync + 原子替换”写入。
- 删除文档时先原子移动到 `filesDir/trash`，避免半删除状态；应用启动刷新列表时清理 trash。
- 页面编号单调递增，删除页面后不重排，使用 `nextPageNumber` 记录下一个编号，避免文件覆盖。
- 清理页面时先更新元数据，再删除无引用文件；宁可遗留孤立文件，也不留下指向空文件的元数据。

### 4.2 metadata.json

当前序列化字段：

```json
{
  "schemaVersion": 1,
  "docId": "uuid",
  "name": "扫描件 2026-12-22 11:30",
  "createdAt": 1797900000000,
  "updatedAt": 1797900000000,
  "pages": [
    {
      "id": "uuid",
      "rawFile": "page_1_raw.jpg",
      "processedFile": null,
      "filter": "ORIGINAL",
      "corners": [
        {"x": 0.0, "y": 0.0},
        {"x": 1.0, "y": 0.0},
        {"x": 1.0, "y": 1.0},
        {"x": 0.0, "y": 1.0}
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

- 角点顺序固定：**左上、右上、右下、左下**。
- 角点坐标统一为 0.0～1.0 归一化坐标；阶段一默认整页四角，阶段二由找边或手动拖拽覆盖。
- 滤镜枚举固定为 `ORIGINAL`、`ENHANCE`、`BLACK_WHITE`。
- 页面顺序即展示/导出顺序。
- `processedFile`、`ocrTextFile` 在阶段一为 `null`，后续阶段写入。

### 4.3 包结构

```text
com.offlinescanner.app
├── camera/    CameraController：CameraX 生命周期、绑定与拍照封装
├── cv/        ImageNormalizer：EXIF 方向矫正与全分辨率 JPEG 归一化
├── data/      Models、ScanRepository
├── debug/     DiagnosticsLog、全局异常捕获
├── ocr/       阶段三预留
├── pdf/       阶段二预留
└── ui/        list、camera、preview、logs、components、Theme、AppNav
```

---

## 5. 关键实现说明

### 5.1 预览与拍照分离

- 取景只使用 CameraX `Preview`，`PreviewView` 负责显示。
- 拍照使用独立 `ImageCapture`，通过 `OutputFileOptions` 写入缓存临时文件，再由后台线程进行 EXIF 矫正和入库。
- 应用中没有保存预览帧的代码路径，因此成品不会来自低清预览。

### 5.2 拍照分辨率与方向

- `ImageCapture.Builder` 配置：
  - `setCaptureMode(CAPTURE_MODE_MAXIMIZE_QUALITY)`
  - `setJpegQuality(95)`
  - `setResolutionSelector(ResolutionSelector(HIGHEST_AVAILABLE_STRATEGY, RATIO_4_3_FALLBACK_AUTO_STRATEGY))`
- 相机页捕获分辨率可用时，顶部显示“全分辨率 · 宽×高”；未就绪时显示“全分辨率 · 最高画质”。
- 每次拍照前更新 `targetRotation`，并读取相机输出 EXIF 方向。
- 方向处理：
  - EXIF 方向正常的 JPEG：原样拷贝，不进行二次 JPEG 压缩。
  - 带旋转/镜像：解码全分辨率 Bitmap，按 EXIF 方向矩阵旋转，JPEG 质量 95 重编码。
  - PNG / WebP / HEIC：转为 JPEG；透明像素铺白底。
  - EXIF 读取失败：按默认正向重编码，不继承未知方向。
- 像素尺寸不降采样；若超大图导致内存不足，会失败并在诊断日志中记录原因，不会静默降低分辨率。

### 5.3 相册导入

- 使用 `ActivityResultContracts.PickMultipleVisualMedia(20)`，图片选择器不可用时回退系统文件选择，不需要 `READ_MEDIA_IMAGES` 或存储权限。
- 选中的 URI 在 `Dispatchers.IO` 上复制到缓存临时文件，再走与相机相同的 `ImageNormalizer` 管线。
- 首页导入会新建一个文档，所有选中图片作为同一文档的页面；文档详情页“相册添加”追加到当前文档末尾。
- 多选时单张失败不影响其余图片入库，结果提示成功页数和失败张数。

### 5.4 线程、内存与原子性

- 图片解码、EXIF 矫正、文件读写、元数据写入和文档删除均在 `Dispatchers.IO` 上执行。
- 数据修改通过 `Mutex` 串行化，避免多入口并发修改同一文档。
- 缩略图和全屏预览使用采样解码，并在离开 Compose 组合时 `Bitmap.recycle()`。
- 原图文件保持全分辨率，预览采样仅用于显示。
- 所有相机/相册临时文件在处理结束的 `finally` 中清理。
- 阶段一尚未引入 OpenCV `Mat`；阶段二会按同样原则及时 `Mat.release()`。

### 5.5 诊断与崩溃记录

- 日志入口：首页右上角 **i** 图标。
- 环境信息：应用版本、系统版本、设备型号、支持 ABI、OpenCV 状态、异常捕获状态。
- 处理日志：每张图片记录来源、原图分辨率、EXIF 方向、是否重编码、文件大小、处理耗时。
- 崩溃日志：全局 `UncaughtExceptionHandler` 在转交系统处理器前同步写入日志；阶段一日志最多保留 200 条。
- 一键复制：顶部“复制全部”或环境卡片“复制全部诊断信息”，复制纯文本报告，可直接粘贴发送。
- 清空：环境卡片中的“清空日志”，带确认弹窗。
- **OpenCV 状态在阶段一显示为“未接入（阶段二接入）”**，这是如实显示，不是初始化失败。

---

## 6. 编译与测试结果

### 6.1 编译

```bash
cd /home/dsh/workspace/offline-scanner
export JAVA_HOME="$HOME/.local/opt/jdk-17.0.2"
export ANDROID_HOME="$HOME/.local/opt/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew assembleDebug
```

最终结果：

```text
BUILD SUCCESSFUL
37 actionable tasks: 3 executed, 34 up-to-date
```

- APK 路径：`/home/dsh/workspace/offline-scanner/app/build/outputs/apk/debug/app-debug.apk`
- 文件大小：11,341,390 字节
- SHA-256：`2603d72089b84451b37dc90d7dbe26cd7bd77110b58d55a11c2f4c767b2ae038`

### 6.2 单元测试

```bash
./gradlew :app:testDebugUnitTest
```

结果：`ModelsTest` 共 **4 个测试，全部通过，0 失败**。

覆盖内容：

1. `metadata.json` 往返序列化，保持页面顺序、滤镜、角点、OCR 路径与文件名。
2. 旧元数据缺失可选字段时回退到阶段一默认值。
3. 导入结果提示（全成功、部分失败、全部失败）。
4. 固定输出文件名规则（raw / processed / OCR / PDF）。

测试仅覆盖 JVM 纯逻辑；CameraX、系统权限、真实图片解码和文件目录行为需真机验收。

### 6.3 APK 元数据

- 包名：`com.offlinescanner.app`
- 版本：`0.1.0-stage1`（versionCode 1）
- minSdk：26
- targetSdk：35
- 原生代码 ABI：`arm64-v8a`
- 原生库：仅 3 个 AndroidX/CameraX 自带 `.so`
  - `libandroidx.graphics.path.so`
  - `libimage_processing_util_jni.so`
  - `libsurface_util_jni.so`
- 未包含 OpenCV 库。

---

## 7. 无 GMS 与离线属性核查

### 7.1 依赖树

执行：

```bash
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

结果保存于 `dependencies-debugRuntimeClasspath.txt`。

- 顶层运行时依赖 19 个。
- 对 `gms`、`firebase`、`mlkit`、`play-services`、`billing` 的搜索结果为 **NONE**。
- 依赖组成为 AndroidX、Kotlin、Kotlinx Serialization、CameraX、ExifInterface 等。

### 7.2 APK 内容扫描

对 APK 内所有 DEX、XML、JSON、properties、txt 扫描：

| 特征 | 命中数 |
| --- | --- |
| `com/google/android/gms` | 0 |
| `com/google/firebase` | 0 |
| `com/google/mlkit` | 0 |
| `play-services` | 0 |
| `firebase` | 0 |
| `mlkit` | 0 |

### 7.3 Manifest 权限

- 应用声明：`android.permission.CAMERA`
- AndroidX Core 自动注入：`com.offlinescanner.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`
  - 这是 AndroidX 内部组件权限，不是 GMS 权限，也不涉及网络。
- 没有 `INTERNET` 权限。
- 没有存储权限。
- APK 内 Manifest 不包含 internet 权限声明。

### 7.4 离线边界

- 不引入 Google Play 服务、Firebase、ML Kit、广告 SDK 或云端 API。
- 不搭建后端、不做账号登录、不做云同步。
- 相册读取使用系统授权 URI，图片最终保存在应用私有目录。
- 系统备份关闭：`allowBackup=false`。
- 当前阶段不下载任何外部模型权重，不创建空模型或假权重文件。

---

## 8. 真机安装与验收 Checklist

> 建议使用固定测试图集，每轮版本都用同一批图片对比，便于判断处理效果是否退化。

### 8.1 安装与启动

- [ ] 关闭网络（飞行模式），传输并安装 APK。
- [ ] 首次启动能进入首页，不要求登录、不要求联网、不弹出 GMS 相关提示。
- [ ] 首页标题显示“离线扫描”和“本地处理 · 不上传”。
- [ ] 首次点击“拍照扫描”时正确申请相机权限。

### 8.2 权限流程

- [ ] 拒绝相机权限后能正常停留在权限说明页，不闪退。
- [ ] 点击“授权相机”可重新申请权限。
- [ ] 点击“打开系统设置”后能进入应用设置页；授权后返回应用，相机界面自动出现。
- [ ] 诊断日志中出现相机权限被拒绝/已授权的警告或信息记录。

### 8.3 相机与全分辨率拍照

- [ ] 相机预览正常，顶部显示“全分辨率 · 宽×高”或“全分辨率 · 最高画质”。
- [ ] 竖屏拍一张；保存完成后进入文档详情页，显示 1 页。
- [ ] 页面属性显示“相机”、实际像素尺寸、“原图”标签和文件大小。
- [ ] 拍照时手机横向旋转后再拍一张，进入预览后图片方向仍正确，不横倒、不倒置。
- [ ] 保存过程中显示“正在保存全分辨率原图…”遮罩，期间不能误触返回；完成后自动跳转。
- [ ] 如果设备无前置摄像头，切到前置时显示“没有可用的前置摄像头”，切回后置可继续使用。

### 8.4 相册导入与追加页面

建议准备三张固定图：

1. 一张普通 JPG 文档照片；
2. 一张由手机拍摄、带 EXIF 旋转方向（方向 6 或 8）的 JPG；
3. 一张带文字的 PNG（可含透明背景）。

验证：

- [ ] 首页右上角相册图标或空状态“从相册导入”选择 2～3 张：成功生成一个新文档，提示“已导入 N 页”。
- [ ] 新文档位于列表顶部，缩略图、页数、创建时间正确。
- [ ] 打开该文档，页数与所选图片数量一致，无存储权限申请弹窗。
- [ ] 打开文档后点“相册添加”，选择固定测试图，追加到当前文档末尾。
- [ ] EXIF 旋转的 JPG 预览方向正确；PNG 转为 JPEG 后内容完整、透明区域呈白色。
- [ ] 多选时故意混入一张损坏或非图片文件（若选择器允许），其余图片仍成功入库，并提示部分失败。

### 8.5 原图预览与删除

- [ ] 点击任意页面卡片，进入黑底“原图预览”，顶部显示该页真实像素尺寸和文件大小。
- [ ] 返回后仍停留在当前文档页，列表顺序不变。
- [ ] 删除某一页并确认：该页消失，其余页面保留。
- [ ] 删除最后一页：文档保留为空文档页，底部仍可继续拍摄或相册添加（阶段一设计）。
- [ ] 删除整个文档并确认：返回首页，该文档从列表消失。
- [ ] 文档删除后重新进入应用，已删除文档不再出现。

### 8.6 诊断日志与持久化

- [ ] 进入“诊断日志”，环境卡片 OpenCV 状态显示“未接入（阶段二接入）”。
- [ ] 完成一次拍照或相册导入后，日志中有 `Image` 记录，包含分辨率、EXIF 方向、是否重编码、处理耗时和文件大小。
- [ ] 点击“复制全部”或“复制全部诊断信息”，可粘贴出完整报告（含环境信息和最近日志）。
- [ ] 点击“清空日志”并确认，日志列表清空，环境信息仍正常显示。
- [ ] 强制停止应用后重新打开，未清空的文档与日志仍在。
- [ ] 如果使用中发生闪退，重新打开后诊断页应有“崩溃”级别记录和堆栈。

---

## 9. 本轮不验收的内容

以下内容在阶段一尚未实现，显示为空或没有入口属于正常现象：

- 自动找边、实时边框叠加、透视拉平。
- 手动拖拽四角。
- 原图 / 增亮增强 / 黑白文档三档滤镜。
- 多页 PDF 导出、系统分享。
- 离线 OCR、文字复制、可搜索双层 PDF。
- 文档重命名、多页拖拽排序、预览帧率优化。

这些内容按阶段二、三、四推进；阶段一验收通过后再进入下一阶段。

---

## 10. 问题反馈格式

遇到问题时，请提供：

1. 复现步骤（操作顺序）；
2. 预期结果与实际结果；
3. 诊断日志页“复制全部”的完整文本；
4. 发生问题的图片（如果与相册导入相关），或至少说明图片类型、来源和是否带 EXIF 旋转；
5. 手机型号与 Android 版本（诊断报告已自动包含）。

---

## 11. 后续阶段规划

- **阶段二**：集成 OpenCV（arm64-v8a）；低清 `ImageAnalysis` 找边叠框；归一化角点映射；`warpPerspective` 透视拉平；手动拖拽四角；三档滤镜；多页高清 PDF 导出（JPEG 85～92）；系统分享；纯几何逻辑单元测试。
- **阶段三**：PaddleOCR Lite 中文印刷体模型离线识别；纯文本复制；真正跨阅读器可搜索的双层 PDF。
- **阶段四**：文档重命名、删除、排序、多页拖拽调序；预览帧率节流；Bitmap/Mat 生命周期与泄漏排查。

---

*文档版本：v1.0（阶段一交付） · 生成日期：2026-12-22*
