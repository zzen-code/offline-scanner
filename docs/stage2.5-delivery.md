# 离线扫描 App · 阶段 2.5 修复与验收文档

## 0. 文档信息

| 项目 | 内容 |
| --- | --- |
| 应用 | 离线扫描（OfflineScanner） |
| 包名 | `com.offlinescanner.app` |
| 版本 | `0.2.1-stage2.5`（`versionCode = 3`） |
| 阶段 | 阶段 2.5：真机问题修复与画质/找边优化 |
| 完成日期 | 2026-12-23 |
| 适用设备 | Android 8.0（API 26）及以上，`arm64-v8a` |
| 上一版 | `0.2.0-stage2`（`versionCode = 2`） |
| 当前状态 | VPS 编译、17 个 JVM 测试、依赖与 APK 扫描通过；**待真机复测** |

对应真机问题：

1. 相机预览明显放大、视野窄。
2. 自动找边几乎不触发（实时与裁剪页都找不到四角）。
3. 阴影区字发虚、噪点多、清晰度不足。
4. 拍照全分辨率正常（保持当前策略，不降档）。

---

## 1. 交付物

| 交付物 | 位置 |
| --- | --- |
| Debug APK | `/home/dsh/workspace/offline-scanner/app/build/outputs/apk/debug/app-debug.apk` |
| APK 大小 | **36,452,719 字节（约 34.76 MiB / 36.45 MB）** |
| APK SHA-256 | `0db01e170741df2df6d6cd75963541d30bae824a39473e727cc35f5f19852186` |
| 工程根目录 | `/home/dsh/workspace/offline-scanner` |
| 合成验证脚本（可选） | `tools/stage25_validation.py` |
| 合成验证记录 | `docs/stage2.5-synthetic-validation.txt` |
| 单元测试报告 | `app/build/test-results/testDebugUnitTest/` |
| 依赖树 | `dependencies-debugRuntimeClasspath.txt` |

版本对比：

| 项目 | 阶段一 | 阶段二 | 阶段 2.5 |
| --- | --- | --- | --- |
| versionName | 0.1.0-stage1 | 0.2.0-stage2 | **0.2.1-stage2.5** |
| versionCode | 1 | 2 | **3** |
| APK 大小 | 11,341,390 B（10.82 MiB） | 36,519,862 B（34.83 MiB） | **36,452,719 B（34.76 MiB）** |
| 相对上一版 | — | +24.01 MiB（引入 OpenCV） | **-0.06 MiB** |

---

## 2. 修改文件清单

| 类别 | 修改 / 新增文件 | 主要变更 |
| --- | --- | --- |
| 版本 | `app/build.gradle.kts` | `versionCode=3`、`versionName=0.2.1-stage2.5` |
| 相机视野 | `camera/CameraController.kt` | PreviewView `FILL_CENTER` → **`FIT_CENTER`**；绑定后 `cameraControl.setLinearZoom(0f)`；日志记录 FIT_CENTER/linearZoom=0 与 ImageCapture 分辨率 |
| 叠框映射 | `cv/PreviewOverlayMapper.kt` | 新增 `PreviewScaleType.FIT_CENTER`（默认）/`FILL_CENTER`（兼容）；FIT 计算上下/左右留黑偏移 |
| 叠框界面 | `ui/camera/CameraScreen.kt` | 叠框改用 FIT_CENTER 映射 |
| 找边算法 | `cv/DocumentDetector.kt` | 多策略重构；凸包 + 多 epsilon + 5～12 顶点简化；面积 8%～95%；LAB L 自适应/Otsu、HSV S、梯度兜底；边框伪四边形过滤；失败归因 |
| 几何 | `cv/DocumentGeometry.kt` | 新增多边形简化到 4 点、长宽比计算/过滤、共用画面边框检测 |
| 实时分析 | `camera/DocumentFrameAnalyzer.kt` | 960px 检测；策略命中、失败原因、最大轮廓占比统计；首次/每 8 秒日志 |
| 诊断存储 | `debug/DiagnosticsLog.kt` | 增加找边策略/失败统计摘要，纳入一键复制报告 |
| 诊断界面 | `ui/logs/DiagnosticsScreen.kt` | 文案更新为包含找边策略与失败统计 |
| 滤镜 | `cv/PageProcessor.kt` | 移除 CLAHE；限增益去阴影 + 分位色阶 + bilateral + USM；黑白大窗口阈值；JPEG 95；预览 1600；裁剪页找边采样 2000/工作图 1280 |
| 裁剪页 | `ui/crop/CropViewModel.kt` | 高清找边日志（策略/失败明细/最大轮廓）；预览长边 1600 |
| 裁剪页 UI | `ui/crop/CropScreen.kt` | 滤镜说明与“预览 1600 / JPEG 95”文案更新 |
| 测试 | `app/src/test/.../DocumentGeometryTest.kt` | 新增多边形简化、长宽比过滤、画框边过滤用例（共 7 个） |
| 测试 | `app/src/test/.../PreviewOverlayMapperTest.kt` | 覆盖 FIT_CENTER 竖屏/横屏、留黑偏移、镜像，并保留 FILL 兼容用例（共 6 个） |
| 文档 | `README.md`、`docs/stage2.5-delivery.md` | 阶段 2.5 说明与验收 |
| 验证工具 | `tools/stage25_validation.py`、`docs/stage2.5-synthetic-validation.txt` | 独立 Python OpenCV 合成图验证脚本与结果（不参与 APK） |

未改动：`metadata.json` schema、文件名规则、Photo Picker/SAF 导入、PDF 导出/FileProvider 分享、OpenCV 依赖坐标与版本、Manifest 权限。

---

## 3. 修复详情

### 3.1 预览放大 / 视野过窄

根因：竖屏时 `FILL_CENTER` 把 4:3 画面等比放大到填满高度，再裁掉左右两侧，导致视野明显变窄。

修复：

- `PreviewView.scaleType = FIT_CENTER`：完整显示 4:3 取景范围，上下（或左右）留黑。
- 绑定完成立即调用 `camera.cameraControl.setLinearZoom(0f)`，明确 1x 默认视野；代码中没有设置 `zoomRatio` 放大。
- `PreviewOverlayMapper` 改为 FIT_CENTER 计算：按 `min(viewW / aspect, viewH)` 缩放，再居中加留黑偏移；叠框角点继续基于正向分析帧归一化坐标，前置摄像头镜像 x。
- 绑定日志会输出：
  `CameraX 绑定成功：Preview scaleType=FIT_CENTER，linearZoom=0f，ImageCapture=...`

### 3.2 自动找边召回率

- 不再依赖单个 Canny 阈值；按优先级尝试多条路径，首条合理命中即返回：
  1. **Canny 多阈值**：灰度 → 高斯 5×5 + bilateral(5,45,45) → 中位数自适应阈值 + 30/90、55/160、20/60 → 闭运算两次 → 轮廓凸包 → 多 epsilon（0.012～0.09）近似。
  2. **LAB L 自适应 + Otsu**：亮度自适应阈值（块大小自适应、C=8）→ 闭运算 → 外轮廓凸包 → 多 epsilon；若失败用 Otsu。
  3. **HSV S**：低饱和纸面（Otsu 反向）与高饱和纸面（Otsu 正向）。
  4. **梯度幅值**：Sobel 幅值 + Otsu。
- 面积窗口：**8%～95%**（原 5%）。
- 凸包近似得到 5～12 个顶点时，用“最小耳三角形面积”迭代删除到 4 点，再走完整几何校验。
- 几何校验新增：
  - 反向/凹/自相交拒绝；
  - 长宽比 >4x 拒绝；
  - **相邻两角共用画面边框拒绝**：亮桌面被错误连通到画框时不再误检。
- 裁剪页：
  - 采样图最长边约 2000px；
  - 在 **长边 1280px** 工作图上运行增强检测（实时预览为 960px）。
- 实时检测与裁剪检测都会记录：

```text
实时找边首次未找到：... 主因=顶点数≠4 且无法简化，最大轮廓 62%，检测耗时 41 ms，共尝试 4 条路径；
明细：canny(30/90,median=172) → 顶点数≠4 且无法简化（最大轮廓 62%）；luma-adaptive(...) → ...；...
```

本次相机会话统计（复制诊断报告时包含）：

```text
本次相机会话累计 N 次：命中 M 次；策略命中 canny(...)=a、luma-otsu(...)=b；
失败原因 无足够大轮廓（<8%）=x、顶点数≠4 且无法简化=y、凸性/退化/方向校验被拒=z、长宽比被拒=w；
本轮最大轮廓面积占比 ..%，最近一次 ..%
```

同时仍保留最近 40 次实时找边耗时（ms）列表，每 8 秒会有一条累计摘要日志。

### 3.3 ENHANCE 重做

全部在 LAB 的 L 通道完成，A/B 色度保留：

1. **移除 CLAHE**（不再放大纸面底噪）。
2. 背景光照估计：降采样到最长边 ≤360px → 椭圆核闭运算 → 高斯 σ=8 → 插值回原尺寸。
3. 归一化：`L / max(background, 248/4.5) × 248`，阴影最大增益限制为 **4.5x**。
4. 分位点色阶：
   - 高光 85% 分位推到白（白点 ≤252）；
   - 低光 2% 分位作为黑点且黑点 ≤80，避免过度压黑；
   - 白点至少比黑点高 50。
5. 轻度保边去噪：`bilateralFilter(L, d=7, σColor=22, σSpace=4)`。
6. 克制锐化：高斯 σ=0.9 + `1.28*L - 0.28*blur(L)`。

### 3.4 BLACK_WHITE 重做

1. 灰度 → 同样的限增益去阴影 + 分位色阶。
2. `bilateralFilter(d=5, σColor=20, σSpace=3)` + 3×3 高斯。
3. 大窗口自适应阈值：
   - `blockSize = round(shortSide / 17.5)`，钳制 **25～75**，强制奇数且不超过短边；
   - `C = 16`。
4. 不做腐蚀/大核开运算，降低细笔画断裂风险。

### 3.5 成品与预览画质

- `page_{n}_processed.jpg` 质量 **95**（阶段二为 92）。
- 裁剪页滤镜预览长边 **1600px**（阶段二为 900px）。
- 预览输入解码上限 2400px，OOM 时 `ImageSampling` 自动提高 `inSampleSize` 重试。
- PDF 嵌入 JPEG 仍为 90 预编码（阶段二约定不变）。

---

## 4. 编译与测试结果

### 4.1 命令

```bash
./gradlew assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

结果：

- `assembleDebug`：**BUILD SUCCESSFUL**，无 Kotlin 编译警告/错误。
- `testDebugUnitTest`：**3 个测试类、17 个测试全部通过，0 失败**。
  - `DocumentGeometryTest`：7（新增简化、长宽比、画框边过滤）
  - `PreviewOverlayMapperTest`：6（FIT_CENTER 竖屏/横屏、留黑、镜像、FILL 兼容与非法输入）
  - `ModelsTest`：4（原有）
- 依赖树无 GMS/Firebase/ML Kit/Play Services。

### 4.2 APK 信息

- 路径：`/home/dsh/workspace/offline-scanner/app/build/outputs/apk/debug/app-debug.apk`
- 包名：`com.offlinescanner.app`
- 版本：`0.2.1-stage2.5`（versionCode 3）
- 大小：36,452,719 字节（34.76 MiB）
- SHA-256：`0db01e170741df2df6d6cd75963541d30bae824a39473e727cc35f5f19852186`
- minSdk 26 / targetSdk 35；native-code 仅 `arm64-v8a`

---

## 5. 无 GMS / 无 INTERNET 复查

### 5.1 依赖树

- 顶层运行时依赖 20 个（未新增依赖；仍为阶段二的依赖集合）。
- 搜索 `gms / firebase / mlkit / play-services / billing`：**NONE**。
- OpenCV 仍为 `org.opencv:opencv:4.12.0`。

### 5.2 APK 扫描

| 检查项 | 结果 |
| --- | --- |
| `com/google/android/gms` | 0 |
| `com/google/firebase` | 0 |
| `com/google/mlkit` | 0 |
| `play-services` | 0 |
| `firebase` / `mlkit` | 0 |
| Manifest 中出现 internet 声明 | false |

Manifest 权限：

- `android.permission.CAMERA`
- `com.offlinescanner.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`（AndroidX 内部权限）

无 `INTERNET`、无存储权限、无新增危险权限。

### 5.3 APK 内 `.so`

```text
lib/arm64-v8a/libandroidx.graphics.path.so          10,096 bytes
lib/arm64-v8a/libc++_shared.so                   1,292,904 bytes
lib/arm64-v8a/libimage_processing_util_jni.so      29,008 bytes
lib/arm64-v8a/libopencv_java4.so                23,465,088 bytes
lib/arm64-v8a/libsurface_util_jni.so                4,832 bytes
```

仅 `arm64-v8a`，无其他 ABI、无重复库。

---

## 6. 合成图本地验证（可选）

使用 `tools/stage25_validation.py` 与 Python `opencv-python-headless 5.1.0` 在 VPS 生成：

- 深色桌面 + 倾斜纸张；
- 浅色/低反差桌面；
- 重阴影 + 传感器噪声。

**注意：这是独立 Python/OpenCV 对相同算法参数进行的参数合理性对照，不是 App 内 Kotlin/OpenCV JNI 的直接执行，也不替代真机验收。**

结果（详情见 `docs/stage2.5-synthetic-validation.txt`）：

| 场景 | 主策略（960 / 1280） | 平均角点误差（1280） | 禁用 Canny 后兜底 |
| --- | --- | --- | --- |
| 深色桌面 | Canny 34/69 → eps 0.012 | 0.0 px | LAB L Otsu，0.7 px |
| 浅色桌面 | Canny 30/90（第 2 条阈值） | 0.8 px | HSV S 反向，0.8 px |
| 重阴影 + 噪声 | Canny 30/59 | 0.0 px | LAB L Otsu，1.0 px |

滤镜指标（透视矫正后的合成图，空白色块）：

| 场景 | 输入均值 / 高频噪声 | ENHANCE 均值 / 高频噪声 | BLACK_WHITE 空白黑点 |
| --- | --- | --- | --- |
| 深色桌面 | 149.0 / 2.5 | 247.4 / 1.6 | 0.00% |
| 浅色桌面 | 183.9 / 2.6 | 249.4 / 1.4 | 0.00% |
| 重阴影 + 噪声 | 105.5 / 2.5 | 244.9 / 2.8 | 0.00% |

（重阴影场景使用旧参数时 ENHANCE 空白色块高频噪声约 5.0；新参数降到 2.8。）

---

## 7. 真机复测 Checklist

### 7.1 相机视野与叠框

- [ ] 竖屏打开相机：预览完整显示 4:3 取景画面，上下能看到黑边；不再像之前那样只看到中间一小块。
- [ ] 纸张放在画面里，四边可以完整放进视野；对比阶段二，明显更容易把整张纸框进去。
- [ ] 预览叠框在纸张上准确贴合；手机旋转到横屏后仍准确；前置摄像头叠框不左右镜像错位。
- [ ] 相机顶部标签仍显示全分辨率；拍完后页面像素尺寸与阶段一/二一致（本项上次已确认，应保持不变）。
- [ ] 诊断日志中可见 `Preview scaleType=FIT_CENTER，linearZoom=0f` 的绑定记录。

### 7.2 找边与失败诊断

- [ ] 分别在深色、浅色、木纹/杂乱桌面放置白纸；实时预览都能较快出现叠框。
- [ ] 光线较弱或纸面有阴影时仍能找边；若没找到，拍摄后裁剪页应再尝试一次高清找边（1280px）。
- [ ] 故意让纸张与桌面颜色接近，判读日志中是否有“无足够大轮廓（<8%）/ 顶点数≠4 且无法简化 / 凸性… / 长宽比被拒”等具体原因与最大轮廓占比。
- [ ] 进入诊断页复制全部报告，末尾应包含“实时找边策略/失败原因统计”和最近 40 次耗时。
- [ ] 找边失败时仍可手动拖拽四角，不影响保存。

### 7.3 裁剪与滤镜画质

- [ ] 裁剪页预览比阶段二更清晰（长边 1600px）；拖动角点后的防抖刷新仍可接受。
- [ ] 同一张有阴影、小字、表格的纸分别切换 `ORIGINAL` / `ENHANCE` / `BLACK_WHITE`。
- [ ] `ENHANCE`：阴影明显变浅或消失、纸面更白；空白区域不再出现明显花斑；小字比阶段二清晰；彩色印章保留颜色。
- [ ] `BLACK_WHITE`：背景干净、空白处基本无黑点；细笔画/小字不断线；表格线清楚。
- [ ] 保存后对比 `page_{n}_processed.jpg` 与阶段二：文字边缘更清晰、文件大小可接受（JPEG 95）。
- [ ] 将同一页先保存 ENHANCE，再改回 ORIGINAL/黑白重新保存，卡片标签与全屏成品预览一致。

### 7.4 PDF 清晰度

- [ ] 用阶段 2.5 生成的成品图导出多页 PDF；打开后放大文字仍清晰，页面比例不变、无多余大白边。
- [ ] 分享到微信/文件管理器/PDF 阅读器，接收方打开正常。
- [ ] 若发现 PDF 比阶段二更糊或体积异常，请反馈诊断日志与源图，便于判断是 PDF 预编码还是 PdfDocument 内部重编码造成的平台差异。

### 7.5 必测回归

- [ ] 飞行模式启动，全流程无联网/GMS 提示。
- [ ] 相册导入 JPG / EXIF 旋转图 / PNG，自动进入裁剪页、方向正确。
- [ ] 删除页/删除整个文档/重新裁剪/强停重开数据保留。
- [ ] 连续拍 5～10 页并导出多页 PDF 不 OOM/崩溃。
- [ ] 诊断报告可“复制全部”，包含 OpenCV 初始化、相机绑定、找边策略/失败统计、成品/PDF 日志与崩溃堆栈。

---

## 8. 已知边界

1. **未真机验证**：VPS 无 Android 设备，以上为编译、JVM 测试、静态扫描与独立 Python 参数验证；实际 CameraX/HAL 取景、JNI OpenCV 与厂商 PdfDocument 行为仍需真机确认。
2. **可选滤镜强度档**：本轮未新增“标准/强去阴影”开关，保持 metadata schema 不变、UI 克制；只提供统一稳健参数。若真机仍有强需求，后续可再加兼容字段与 UI。
3. **PdfDocument 内部再编码**：沿用阶段二说明，嵌入图按 JPEG 90 预编码；不同 ROM 可能有内部重编码差异。
4. **阶段三未开始**：PaddleOCR、中文文本复制与可搜索双层 PDF 不属于本阶段。
5. **版本**：`0.2.1-stage2.5` / `versionCode 3`；本次仅本地工作区修改，是否 commit/push 待确认。

---

*文档版本：v1.0（阶段 2.5） · 生成日期：2026-12-23*
