# 离线扫描（OfflineScanner）

面向中国大陆 Android 的全离线文档扫描 App。当前完成 **阶段 2.5：真机问题修复与画质/找边优化**（建立在阶段二自动找边、透视矫正、手动裁剪、三档滤镜与 PDF 导出之上）。

- 包名：`com.offlinescanner.app`
- 最低系统：Android 8.0（API 26），仅 `arm64-v8a`
- 当前版本：`0.2.1-stage2.5`（`versionCode = 3`）
- 当前产物：`app/build/outputs/apk/debug/app-debug.apk`
- 阶段二文档：[docs/stage2-delivery.md](docs/stage2-delivery.md)
- 阶段 2.5 交付文档：[docs/stage2.5-delivery.md](docs/stage2.5-delivery.md)
- 阶段 2.5 合成图验证记录：[docs/stage2.5-synthetic-validation.txt](docs/stage2.5-synthetic-validation.txt)

## 1. 版本矩阵

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | OpenJDK 17.0.2 | AGP 8.x 要求 JDK 17 |
| Gradle | 8.9 | 与 AGP 8.7.3 匹配 |
| Android Gradle Plugin | 8.7.3 | 稳定支持 compileSdk 35 |
| Kotlin | 2.0.21 | 与 AGP、Compose Compiler 插件匹配 |
| Compose BOM | 2024.12.01 | Compose UI 1.7.6 / Material3 1.3.1 |
| CameraX | 1.4.1 | Preview / ImageCapture / ImageAnalysis |
| OpenCV | `org.opencv:opencv:4.12.0` | 官方 Maven 坐标；`OpenCVLoader.initLocal()` |
| compileSdk / targetSdk | 35 / 35 | Android 15 |
| minSdk | 26 | Android 8.0+ |
| ABI | 仅 `arm64-v8a` | 5 个 arm64 原生库 |

阶段 2.5 APK 内原生库：

```text
lib/arm64-v8a/libandroidx.graphics.path.so
lib/arm64-v8a/libc++_shared.so
lib/arm64-v8a/libimage_processing_util_jni.so
lib/arm64-v8a/libopencv_java4.so
lib/arm64-v8a/libsurface_util_jni.so
```

OpenCV AAR 的其他 ABI 已被 `ndk.abiFilters` 排除。

## 2. 构建与测试

```bash
export JAVA_HOME="$HOME/.local/opt/jdk-17.0.2"
export ANDROID_HOME="$HOME/.local/opt/android-sdk"
export PATH="$JAVA_HOME/bin:$PATH"

./gradlew assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

- Maven 默认 `useAliyunMirror=true`；Gradle Wrapper 默认腾讯云镜像并校验官方 SHA-256。
- Wrapper 切官方源的方法见 `gradle/wrapper/gradle-wrapper.properties`。
- 可选合成图验证工具：[tools/stage25_validation.py](tools/stage25_validation.py)（需要 Python OpenCV，不属于 App 依赖）。

## 3. 阶段一/二基础能力（保留）

- CameraX `Preview` + 全分辨率 `ImageCapture`；拍照路径保持 `CAPTURE_MODE_MAXIMIZE_QUALITY`、JPEG 95、`HIGHEST_AVAILABLE_STRATEGY`，没有因为实时找边而改写或降档（真机已确认）。
- EXIF 方向矫正、相册 Photo Picker/SAF 导入、应用私有目录存储、原子元数据、页面/文档删除。
- OpenCV `initLocal()` 初始化，诊断页显示真实版本/耗时；无 GMS/Firebase/ML Kit/INTERNET。
- 实时找边只使用低分辨率分析帧，不保存分析帧或预览帧。
- 手动四角、透视拉平、三档滤镜、成品图 `page_{n}_processed.jpg`、多页 PDF 与 FileProvider 分享。
- `metadata.json` schema 与文件命名保持不变。

## 4. 阶段 2.5 修复与优化

### 4.1 修复相机预览“放大”/视野过窄

- `PreviewView.scaleType` 从 `FILL_CENTER` 改为 **`FIT_CENTER`**：完整显示 4:3 真实取景画面；手机竖屏时上下留黑，不再把画面两边裁掉。
- 绑定相机后显式执行 `cameraControl.setLinearZoom(0f)`，确保 1x 默认视野；没有设置 `zoomRatio` 放大。
- `PreviewOverlayMapper` 支持 `FIT_CENTER`（默认）与 `FILL_CENTER`（兼容模式）；FIT 会计算上下/左右留黑偏移，使叠框准确落在实际取景画面内。
- `PreviewOverlayMapperTest` 覆盖 FIT 竖屏/横屏、FILL 兼容、前置镜像与非法输入。

### 4.2 自动找边召回率增强与失败诊断

`DocumentDetector` 改为多策略按优先级尝试，命中第一个合理四边形即返回：

1. **Canny 多阈值**：灰度 → 高斯 + bilateral 去噪 → 中位数自适应阈值 + 固定多组阈值（如 30/90、55/160、20/60）→ 闭运算连接断边 → 轮廓凸包 → 多 `epsilon`（0.012～0.09）`approxPolyDP`。
2. **亮度通道**：LAB L → 自适应阈值 → 闭运算 → 外轮廓凸包 → 多 `epsilon`；失败再用 Otsu 亮度分割。
3. **低反差兜底**：HSV S 通道（低饱和纸面/高饱和背景）与灰度梯度幅值（Sobel + Otsu）。

几何与筛选：

- 面积下限从 5% 放宽到 **8%～95%**，稍远拍摄的纸张也能保留。
- 凸包顶点略多于 4（5～12）时，用“最小耳三角形面积损失”删除顶点近似为 4 点，再校验几何。
- 继续过滤反向、凹、自相交、越界、长宽比超过 4x 的四边形。
- 新增“相邻角点共用画面边框”拒绝：亮桌面被错误连通到画框时不会当作纸边，而是回退手动裁剪。
- **裁剪页高清重检**：`PageProcessor.detectRawCorners` 解码约 2000px 采样图，用长边 **1280px** 工作图重新跑完整增强检测；实时预览使用 960px。
- **可观测诊断**：
  - 每次实时检测记录耗时采样（复制报告含最近 40 次）；
  - 记录本次会话累计检测/命中次数、各策略命中次数、各失败原因计数、本轮最大轮廓面积占比与最近占比；
  - 首次成功/失败日志包含策略名与每个失败策略的明细（面积不在 8%～95%、顶点数≠4 且无法简化、凸性/退化被拒、长宽比被拒），每 8 秒输出一次汇总；
  - 裁剪页日志记录高清找边的策略/最大轮廓/耗时/尝试路径，失败记录明细。

### 4.3 ENHANCE 重做（降噪 + 去阴影 + 色阶 + 克制锐化）

- **彻底移除 CLAHE**，不再用局部对比度放大白纸底噪。
- 小图（最长边 ≤360px）上用大核闭运算 + 高斯估计背景光照，再插值回全尺寸，避免大图卷积。
- 除法归一化带底噪保护：目标 248，最大阴影增益限制在 **4.5x**，暗部噪声不会被无限放大。
- 分位点色阶（仅 L 通道）：
  - 高光分位 85% 推至纯白（白点上限 252），黑场温和压深（低光分位 2%，黑点不超过 80）；
  - A/B 色度通道保留，彩色印章/彩字不会被二值化。
- 之后做 L 通道 `bilateralFilter(d=7, σColor=22, σSpace=4)` 与轻微 USM（1.28 / -0.28，σ=0.9），不放大色度噪声。
- 成品 JPEG 质量提升到 **95**；PDF 阶段仍以 90 预编码嵌入。

### 4.4 BLACK_WHITE 重做

- 先做同样的限增益去阴影归一化 + 分位色阶；
- 轻量 `bilateralFilter(d=5, σColor=20, σSpace=3)` + 3×3 高斯平滑；
- 大窗口自适应阈值：块大小按短边约 1/17.5 计算并钳制为奇数的 **25～75**，`C=16`；
- 相比旧版减少白底黑点与细笔画断裂，未加激进的腐蚀/大核开运算。

### 4.5 预览/成品画质

- `PageProcessor.PREVIEW_LONG_EDGE = 1600`，裁剪页预览输出长边 1600px，避免用户在小预览里误判成片发虚。
- 预览输入采样上限 2400px；`ImageSampling` 保留 OOM 时提高 `inSampleSize` 的重试回退。
- 成品保存始终走全分辨率原图，JPEG 95；预览仍只走采样图，不改变成品流程。

## 5. 合成图本地验证（VPS，独立 Python OpenCV）

用 `tools/stage25_validation.py` 生成三种场景（深色桌面、浅色桌面、重阴影+噪声），用与 Kotlin 相同的参数逻辑验证（仅用于参数合理性，不是 App 运行时依赖）：

- 三场景在 960px 与 1280px 下均由 Canny 主策略命中；1280px 角点平均误差 0.0～0.8px。
- 禁用 Canny 后：深色/重阴影由亮度 Otsu 找回，浅色桌面由饱和度 Otsu 找回（0.7～1.0px 误差），且亮桌面误区不再出现（边框边拒绝生效）。
- 重阴影合成图空白色块：ENHANCE 均值 105.5 → 244.9；高频噪声标准差由旧参数约 5.0 降到 2.8（原始输入为 2.5）；BLACK_WHITE 空白区域黑点为 0.00%。
- 验证图片仅保存在 VPS `/tmp/stage25-validation`，不进入 APK。

## 6. 数据与目录（schema 不变）

```text
filesDir/scans/{docId}/
├── metadata.json
├── page_{n}_raw.jpg
├── page_{n}_processed.jpg
├── page_{n}_ocr.txt          # 阶段三
└── export_{docId}.pdf
```

- `corners` 固定顺序 TL/TR/BR/BL，归一化 0.0～1.0；`filter` 枚举不变。
- 阶段 2.5 未新增字段、未更改文件名、未破坏阶段一/二数据。
- 页面编号单调递增，删除后不重排；`nextPageNumber` 防覆盖。

## 7. 离线与依赖边界

- Manifest 仅 `CAMERA` + AndroidX 内部动态接收器权限；**无 INTERNET、无存储权限**。
- 无 GMS / Firebase / ML Kit / 广告 / 云端 API / 后端；`allowBackup=false`。
- 运行时依赖不新增（仍为 AndroidX、Kotlin、Kotlinx Serialization、CameraX、ExifInterface、OpenCV 4.12.0）。
- 未引入 PaddleOCR、OCR 模型、可搜索双层 PDF；这些属于阶段三。
- 未新增任何外部模型权重；OpenCV 为官方 Maven AAR。

## 8. 真机复测重点

详见 [docs/stage2.5-delivery.md](docs/stage2.5-delivery.md)，核心检查：

1. 相机视野明显变宽、上下黑边完整显示 4:3 画面；叠框与纸角一致；横竖屏、前置镜像正确；拍照分辨率仍与阶段一一致。
2. 深色、浅色、杂乱、弱光/阴影桌面各测试找边；成功时显示叠框并进入裁剪；失败时日志有失败原因统计与策略明细。
3. 裁剪页高清找边更易识别；拖动四角与放大镜正常；整体裁剪/重裁入口正常。
4. 同一张带阴影小字文档对比 ENHANCE 与 BLACK_WHITE：白纸底噪减少、细笔画更清晰、黑白无明显黑点、彩色印章保留。
5. 裁剪页预览更清楚（1600px），保存生成 JPEG 95 成品；导出/分享 PDF 页面比例与清晰度正常，微信/文件管理器可打开。
6. 诊断日志「复制全部」包含：相机绑定日志（FIT_CENTER、linearZoom=0）、找边策略命中/失败原因统计、最大轮廓占比、耗时采样、成品/PDF 记录。

## 9. 阶段边界

- 阶段三：离线 OCR（PaddleOCR Lite 中文印刷体）与真正可跨阅读器搜索/复制的双层 PDF。
- 阶段四：重命名、拖拽调序、性能/内存进一步打磨。
- 可选滤镜强度档位未在本轮新增，保持 metadata schema 与 UI 克制；如真机仍觉得去阴影强度需要两档，可在下一轮加入并扩展兼容字段。
