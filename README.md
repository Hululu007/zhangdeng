<p align="center">
  <img src="assets/zhangdeng-icon.svg" width="96" height="96" alt="掌灯 Lamplit Logo" />
</p>

<h1 align="center">掌灯（Lamplit）</h1>

<p align="center">
  静候好片，为你掌一盏放映灯。<br/>
  一款极简暗调、纯净无广告的原生 Android 影视播放器，提供手机 / 平板版与 TV 大屏版（Kotlin + Jetpack Compose + Media3）。
</p>

<p align="center">
  <a href="https://github.com/Jianzichen/zhangdeng/releases/latest">
    <img src="https://img.shields.io/github/v/release/Jianzichen/zhangdeng?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=E9B872&labelColor=16130F&style=flat-square" alt="最新版本" />
  </a>
  <a href="https://github.com/Jianzichen/zhangdeng/releases">
    <img src="https://img.shields.io/github/downloads/Jianzichen/zhangdeng/total?label=%E6%80%BB%E4%B8%8B%E8%BD%BD%E6%AC%A1%E6%95%B0&color=E9B872&labelColor=16130F&style=flat-square" alt="总下载次数" />
  </a>
  <img src="https://img.shields.io/badge/Phone%20%2F%20Pad-Android%208.0%2B-E9B872?labelColor=16130F&style=flat-square" alt="Phone Android 8.0+" />
  <img src="https://img.shields.io/badge/TV%20%2F%20%E6%8A%95%E5%BD%B1%20%2F%20%E8%93%9D%E5%85%89%E6%9C%BA-Android%205.0%2B-E9B872?labelColor=16130F&style=flat-square" alt="TV Android 5.0+" />
</p>

---

## 下载安装

- **手机 / 平板版最新 APK（v0.3.3）**：[zhangdeng-v0.3.3-release.apk](https://github.com/Jianzichen/zhangdeng/releases/download/v0.3.3/zhangdeng-v0.3.3-release.apk)（Android 8.0+）
- **TV 大屏版最新 APK（v0.2.3）**：[zhangdeng-tv-v0.2.3-release.apk](https://github.com/Jianzichen/zhangdeng/releases/download/tv-v0.2.3/zhangdeng-tv-v0.2.3-release.apk)（Android 5.0+，兼容智能电视、4K 投影仪、蓝光机与机顶盒）
- **全部历史版本与更新日志**：[GitHub Releases](https://github.com/Jianzichen/zhangdeng/releases)

> 手机 / 平板端安装后可在 **「我的 → 右上角设置 → 关于 → 检查更新」** 一键检测新版本；TV 端可在 **「设置 → 缓存与更新 → 检查新版本」** 检测更新。

## 免责声明
**掌灯为纯壳本地播放器工具，不内置、不提供、不托管任何影视片源或内容。** 所有影视源与直播源配置均由用户自行导入，请确保所导入的外部配置来源合法合规。

## 核心特性

### 手机 / 平板版（`:app-phone`）
- **纯净无广告**：无开屏广告、无弹窗、无强制登录，冷启动直达内容。
- **高清封面与影院美学**：统一 `PosterUrlUpgrader` 高清封面管线（失败自动回退原图，无横图启用类型匹配 `CinemaMoodPalette` 影院暖光底，杜绝竖图拉伸），提供 **4×2 电影票** 与 **2×2 迷你海报** 双尺寸桌面继续观看小组件（PNG 真透明圆角 + 封面 URL 强校验）。
- **极速秒开与续播直达**：Room v7→v8 继续观看快照（`routeFlag` / `rawPlayUrl`）+ 8 分钟直链内存缓存 + 首页 Top-3 与播中下一集两级预热 + HTTP 444 单站直刷；严格区分普通话/粤语/英语版本，杜绝跨源错配；双端统一 0-based `EpisodeMatcher`。
- **多方式导入源**：支持标准 JSON / MacCMS 影视源配置，提供剪贴板智能识别、离线竖屏扫码、本地文件导入。
- **首页高度自定义**：支持热播剧集、热播电影、动漫、少儿、短剧、全球热门（TMDB 优先 + 豆瓣免 Key 兜底），自由开关与调整板块顺序，下拉刷新与暖黑骨架屏。
- **极速流式搜索**：本地缓存秒出 + 14 路并发在线流式搜索，自动拦截失效源站脏数据并按匹配度排序，流式出结果即展示类型筛选芯片。
- **顺手播放体验与晚高峰防卡顿**：
  - 双击暂停/播放、左右滑动控进度、左侧亮度/右侧音量调节、全屏长按 `2.0×` 倍速、锁屏、比例切换、时间/电量 HUD、自动连播倒计时
  - **三层零门槛字幕**：内嵌字幕优选与样式调整 / Assrt 在线搜索（GB18030 自动解码 + 偏移微调）/ 局域网秒推字幕到 TV
  - 智能检测跳过片头片尾（双端同步）、睡眠定时（30s 渐弱）、深夜动态压限与人声增强、熄屏听剧、PixelCopy 纯净截图与胶片明信片
  - 晚高峰防卡顿三件套：播中严重卡顿自动切线/跨源续播（拥堵源 15 分钟冷却）、90–150 秒大前瞻缓冲、按硬件分级的进程内 HLS 多线程分片预取（遇 429/503 自动熔断降级，设置页可开关）
  - 短剧默认竖屏 / 正片默认横屏 + 顶部一键切换横竖屏，支持画中画（PiP）、断点续播、DLNA 投屏、家庭接力（Handoff）与 HLS（m3u8）离线缓存
- **发现与影院级动效**：「掌灯抽片」盲盒、基于 `SimilarMediaRanker` 的「相似可播推荐」、私人片单 CRUD 与观影足迹详情（含 3 秒撤销 Snackbar）；统一 GPU 加速 `LamplitMotion` 动效体系。
- **多端无感同步与本地防丢备份**：同 Wi-Fi 下与 Pad / TV 零账号无感双向同步观看进度、追剧、影视源与首页板块，三层非空字段保护绝不洗白封面或跨集污染播放地址；支持 `.json` 一键导出恢复。
- **追剧与历史**：支持「我追的剧」更新检测与系统通知提醒、「观看历史」全量管理。
- **手机端连接 TV**：在「我的 → 设置 → 连接掌灯 TV」中扫码配对局域网内的掌灯 TV，支持一键同步源、无线方向键遥控与推送搜索词直达 TV 搜索。

### TV 大屏版（`:app-tv`）
- **客厅画廊与遥控器交互**：专为 10 英尺大屏设计的 2:3 高清海报墙、双环聚焦光晕与覆盖式左侧导航栏；内置全局 720dp 逻辑密度归一化，自动适配 1080p 电视与高 DPI 4K 投影仪（如坚果等），不放大、不裁切；搜索结果支持宽/窄屏 3/2 列自适应。
- **高清封面与极速续播**：硬件自适应高清封面尺寸（旗舰/标准 `540×810`，`LOW_RAM_STB` 降级 `320×480`）、无横图 `CinemaMoodPalette` 影院暖光底、快照极速续播与两级预热；播片页支持退后台自动暂停保存与全程手机无线遥控/推搜直达。
- **发现与观影增强**：内置首页「掌灯抽片」盲盒、「相似可播推荐」（含防跨片竞态）、深夜动态压限、睡眠定时、LAN 字幕接收与「长辈极简模式」。
- **手机扫码免输入控制台**：内置局域网轻量控制台，手机浏览器或掌灯手机 App 扫码即可远程增删切换 TV 影视源/直播源、调整全部设置项、开关首页板块、清理缓存与远程搜片。
- **电视直播与长辈模式**：支持独立 M3U / TXT / TVBox JSON 直播源管理、GB18030 自动转码与本地容灾缓存；热复用 `ExoPlayer` + IPv4 优先 DNS + 相邻台预热实现极速换台，支持常用收藏、EPG、画面比例切换、0–9 数字键直达与开机直达电视直播；频道抽屉采用平级焦点布局并支持切后台自动暂停。
- **硬件自适应三档分级**：自动识别蓝光旗舰播放机 / 标准智能电视 / 1GB 轻量机顶盒，动态调节缓冲与海报色彩精度（`ARGB_8888` / `RGB_565`）；兼容 Android 5.0–15 老旧设备 TLS 与 HDMI 杜比 / DTS 源码直通保护。

## 目录结构
- `android/`：原生 Android 客户端源码（`:app-phone` 手机/平板端 + `:app-tv` 电视/投影端 + `:core:*` 共用底层多模块架构）
- `assets/`：掌灯矢量图标（SVG）

## 构建方式
```bash
cd android

# 手机 / 平板版 Release APK
./gradlew :app-phone:assembleRelease

# TV 大屏版 Release APK
./gradlew :app-tv:assembleRelease
```
输出 APK 分别位于：
- 手机 / 平板版：`android/app-phone/build/outputs/apk/release/zhangdeng-v0.3.3-release.apk`
- TV 大屏版：`android/app-tv/build/outputs/apk/release/zhangdeng-tv-v0.2.3-release.apk`
