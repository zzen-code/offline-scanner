# 离线扫描（OfflineScanner）

面向中国大陆 Android 的全离线文档扫描 App。当前完成 **阶段一：工程骨架、全分辨率拍照、相册导入、原图预览删除与诊断日志**。

- 域名/包名：`com.offlinescanner.app`
- 最低系统：Android 8.0（API 26）
- 当前版本：`0.1.0-stage1`（`versionCode = 1`）
- 当前阶段产物：`app/build/outputs/apk/debug/app-debug.apk`

## 1. 版本矩阵与兼容性

| 组件 | 版本 | 选择依据 |
| --- | --- | --- |
| JDK | 17（本 VPS 安装 OpenJDK 17.0.2） | AGP 8.x 要求 JDK 17 |
| Gradle | 8.9 | AGP 8.7.3 要求的最低/推荐 Gradle 版本 |
| Android Gradle Plugin | 8.7.3 | 稳定支持 compileSdk 35、JDK 17、Gradle 8.9 |
| Kotlin | 2.0.21 | 与 AGP 8.7.3、Compose Compiler Gradle 插件匹配 |
| Compose BOM | 2024.12.01 | 使用该 BOM 管理的稳定 Compose 组件 |
| CameraX | 1.4.1 | 稳定版，支持 `ResolutionSelector` 与最高分辨率策略 |
| compileSdk / targetSdk | 35 / 35 | Android 15 稳定 SDK |
| minSdk | 26 | 项目硬性要求 Android 8.0+ |
| ABI 过滤 | 仅 `arm64-v8a` | 为阶段二 OpenCV 原生库预留；阶段一 APK 中仅含 AndroidX/CameraX 自带的 3 个 arm64 `.so` |

本 VPS 不具备 `sudo`，JDK、Android SDK 与 Gradle 均安装在当前用户目录：

- `~/.local/opt/jdk-17.0.2`
- `~/.local/opt/android-sdk`（command-line-tools 19.0、platforms;android-35、build-tools;35.0.0）
- 环境变量示例：

```bash
export JAVA_HOME="$HOME/.local/opt/jdk-17.0.2"
export ANDROID_HOME="$HOME/.local/opt/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"
```

`local.properties` 中的 `sdk.dir` 指向本 VPS 的 SDK 路径，实际提交代码时应按本机环境修改或删除。

## 2. 构建

```bash
./gradlew assembleDebug
```

或只编译、跑单元测试：

```bash
./gradlew :app:compileDebugKotlin
./gradlew :app:testDebugUnitTest
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`。

### 镜像开关

- Maven：`settings.gradle.kts` 同时支持阿里云镜像。本 VPS 实测官方源下载较慢，`gradle.properties` 中默认 `useAliyunMirror=true`；如网络条件好、希望直连 Google Maven / Maven Central，改为 `false` 即可。
- Gradle Wrapper：`gradle/wrapper/gradle-wrapper.properties` 默认使用腾讯云镜像并校验官方 SHA-256。如需官方源，把 `distributionUrl` 改为
  `https://services.gradle.org/distributions/gradle-8.9-bin.zip`，校验和不变。

## 3. 阶段一功能

- 文档列表：按最近更新时间排序，显示首页缩略图、页数、创建时间；空状态引导。
- 相机：CameraX `Preview` + `ImageCapture` 分离；`CAPTURE_MODE_MAXIMIZE_QUALITY`、`HIGHEST_AVAILABLE_STRATEGY`、JPEG 95、4:3 优先并自动回退，拍照结果保存为全分辨率原图。
- Exif 矫正：对带旋转/镜像标记的图片真实旋转像素后转正向 JPEG；原本方向正常的 JPEG 原字节保留；PNG/WebP/HEIC 等转 JPEG，透明区域铺白底。
- 相册导入：系统 Photo Picker / SAF，可多选（最多 20 张），不需要存储权限；可新建文档，也可在文档详情中追加页面。
- 原图预览与删除：页面卡片、全屏采样预览（原始文件始终全分辨率）、单页删除、整文档删除。
- 诊断日志页：环境信息、OpenCV 状态（阶段一明确显示未接入）、原图尺寸与处理耗时、最近崩溃堆栈；支持一键复制、清空。
- 全局异常捕获：未捕获异常先写入本地日志，再交给系统默认处理器。

## 4. 目录与数据结构

```text
filesDir/scans/{docId}/
├── metadata.json
├── page_{n}_raw.jpg
├── page_{n}_processed.jpg   # 阶段二起生成
├── page_{n}_ocr.txt         # 阶段三起生成
└── export_{docId}.pdf       # 阶段二起生成
```

`metadata.json` 示例（`encodeDefaults=true`，字段均会写出）：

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

- 角点顺序固定为：左上、右上、右下、左下，坐标范围 `0.0～1.0`。阶段一使用整页默认角点，阶段二由找边/手动拖拽覆盖。
- 页面文件名编号单调递增，删除页面后不重排，`nextPageNumber` 记录下一个可用编号，避免重命名造成覆盖或元数据错位。
- 删除文档时先把文档目录原子移入 `filesDir/trash`，再更新列表并尽力清理，避免半删除状态。
- 所有写元数据/诊断日志的操作均使用“临时文件 + fsync + 原子替换”。

代码包结构：

```text
ui/          Compose 页面：list、camera、preview、logs、components、Theme、AppNav
camera/      CameraX 绑定与拍照封装
cv/          ImageNormalizer（阶段二继续加入找边、透视与滤镜）
data/        Models、ScanRepository
debug/       DiagnosticsLog、崩溃捕获
ocr/         阶段三预留
pdf/         阶段二预留
```

## 5. 离线、隐私与依赖边界

- 未声明 `INTERNET` 权限，应用没有联网能力。
- 不引入 Google Play 服务（GMS）、Firebase、ML Kit、广告或云 API。
- 当前仅依赖 AndroidX、Kotlin 标准库、Kotlinx Serialization、CameraX、ExifInterface。
- 阶段一不下载任何外部模型权重，不引入 OpenCV / OCR 原生 SDK；未创建任何空模型、假权重或假占位逻辑。
- 应用关闭系统备份（`allowBackup=false`），扫描件保存在应用私有目录，其他应用无法直接访问。

## 6. 阶段边界

阶段一**尚未实现**（按计划后续完成）：

- OpenCV 找边叠框、角点排序、透视拉平与手动拖拽四角（阶段二）
- 原图 / 增亮增强 / 黑白文档三档滤镜与成品图（阶段二）
- 多页 PDF 导出与 FileProvider 系统分享（阶段二；FileProvider 配置已就绪）
- 中文离线 OCR 与可搜索双层 PDF（阶段三）
- 重命名、多页拖拽排序等体验打磨（阶段四）

诊断页中的 OpenCV 状态因此显示为“未接入（阶段二接入）”，不伪造初始化成功。

## 7. 真机诊断方式

1. 进入首页右上角 **i** 图标 → 诊断日志。
2. 点击“复制全部”或“复制全部诊断信息”，粘贴发送即可。
3. 日志会记录：应用/系统/设备/ABI、OpenCV 状态、拍照绑定错误、图片处理失败原因、每张原图分辨率、Exif 方向、是否重编码、耗时、文件大小，以及未捕获异常堆栈。
