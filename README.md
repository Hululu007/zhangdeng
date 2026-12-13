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

- **手机 / 平板版最新 APK（v0.2.8）**：[zhangdeng-v0.2.8-release.apk](https://github.com/Jianzichen/zhangdeng/releases/download/v0.2.8/zhangdeng-v0.2.8-release.apk)（Android 8.0+）
- **TV 大屏版最新 APK（v0.1.5）**：[zhangdeng-tv-v0.1.5-release.apk](https://github.com/Jianzichen/zhangdeng/releases/download/tv-v0.1.5/zhangdeng-tv-v0.1.5-release.apk)（Android 5.0+，兼容智能电视、4K 投影仪、蓝光机与机顶盒）
- **全部历史版本与更新日志**：[GitHub Releases](https://github.com/Jianzichen/zhangdeng/releases/latest)

> 手机 / 平板端安装后可在 **「我的 → 右上角设置 → 关于 → 检查更新」** 一键检测新版本；TV 端可在 **「设置 → 缓存与更新 → 检查新版本」** 检测更新。

## 免责声明
**掌灯为纯壳本地播放器工具，不内置、不提供、不托管任何影视片源或内容。** 所有影视源与直播源配置均由用户自行导入，请确保所导入的外部配置来源合法合规。

## 核心特性

### 手机 / 平板版（`:app-phone`）
- **纯净无广告**：无开屏广告、无弹窗、无强制登录，冷启动直达内容。
- **多方式导入源**：支持标准 JSON / MacCMS 影视源配置，提供剪贴板智能识别、离线竖屏扫码、本地文件导入。
- **首页高度自定义**：支持热播剧集、热播电影、动漫、少儿、短剧、全球热门（TMDB 优先 + 豆瓣免 Key 兜底），自由开关与调整板块顺序。
- **极速流式搜索**：本地缓存秒出 + 14 路并发在线流式搜索，自动拦截失效源站脏数据并按匹配度排序。
- **顺手播放体验**：
  - 右半屏长按 `2.0×` 快进、左半屏长按 `2.0×` 快退
  - 短剧默认竖屏 / 正片默认横屏 + 顶部一键切换横竖屏
  - 画中画（PiP）、断点续播、DLNA 客厅投屏、HLS（m3u8）离线缓存
- **追剧与历史**：支持「我追的剧」更新检测与系统通知提醒、「观看历史」全量管理。
- **手机端连接 TV**：在「我的 → 设置 → 连接掌灯 TV」中扫码配对局域网内的掌灯 TV，支持一键将手机端影视源同步至电视。

### TV 大屏版（`:app-tv`）
- **客厅画廊与遥控器交互**：专为 10 英尺大屏设计的 2:3 高清海报墙、双环聚焦光晕与覆盖式左侧导航栏；内置全局 720dp 逻辑密度归一化，自动适配 1080p 电视与高 DPI 4K 投影仪（如坚果等），不放大、不裁切。
- **手机扫码免输入控制台**：内置局域网轻量控制台，手机浏览器或掌灯手机 App 扫码即可远程增删切换 TV 影视源/直播源、调整全部设置项、开关首页板块、清理缓存与远程搜片。
- **电视直播与长辈模式**：支持独立 M3U / TXT / TVBox JSON 直播源管理、GB18030 自动转码与本地容灾缓存；热复用 `ExoPlayer` + IPv4 优先 DNS + 相邻台预热实现极速换台，支持 0–9 数字键直达与开机直达电视直播。
- **硬件自适应三档分级**：自动识别蓝光旗舰播放机 / 标准智能电视 / 1GB 轻量机顶盒，动态调节缓冲与海报色彩精度（`ARGB_8888` / `RGB_565`）；兼容 Android 5.0–15 老旧设备 TLS 与 HDMI 杜比 / DTS 源码直通保护。

## 目录结构
- `android/`：原生 Android 客户端源码（`:app-phone` 手机/平板端 + `:app-tv` 电视/投影端 + `:core:*` 共用底层多模块架构）
- `assets/`：掌灯矢量图标（SVG）

## 更新日志

### 手机 / 平板版 v0.2.8 & TV 版 v0.1.5（2026-12-12）
- **修复 `v0.2.7` / `tv-v0.1.4` 启动闪退**：为 `:core:data` 补齐 `kotlin.serialization` 编译插件以生成多端同步协议序列化器，并为局域网同步协程补充全局异常保护，彻底杜绝同步异常导致主进程闪退。

### 手机 / 平板版 v0.2.7 & TV 版 v0.1.4（2026-12-11）
- **局域网多端家庭无感同步（手机 / Pad / TV）**：零账号、纯本地。同 Wi-Fi 下自动发现设备，首次扫码或输入家庭码入组后永久无感双向同步「继续观看进度、追剧、影视源配置与首页板块」；影视源默认智能去重合并（新增/同源更新/删除墓碑/空库防误清空保护），并提供「以本机源覆盖全屋」手动兜底；TV 端自动保留本机「短剧」开关不被覆盖。
- **播放页一键接力（Handoff）**：手机/Pad 播放页点击投屏按钮，可直接将当前影片 + 集数 + 毫秒进度接力至同组 TV 或 Pad 原生起播，手机锁屏/切后台不断播。
- **本地一键备份与防丢恢复**：手机/Pad 端支持将全部观影记录、追剧、影视源与首页板块导出为 `.json` 备份文件，卸载重装或换新机可一键恢复（家庭组内其他设备亦天然互为局域网热备）。

### 手机 / 平板版 v0.2.6 & TV 版 v0.1.3（2026-12-09）
- **宿主影子 `Notify` 静默拦截第三方爬虫公告 Toast**：通过 `DexClassLoader` 双亲委派机制预置 `com.github.catvod.utils.Notify`，将第三方 Type-3 爬虫的 `Notify.show(...)` 提示静默落盘至 `SpiderNotifyShadow` 审计日志而不弹系统 Toast，不改 `spider.jar`、不引入任何 Hook。

### 手机 / 平板版 v0.2.5 & TV 版 v0.1.2（2026-12-09）
- **双端统一「应用内下载 → 直接拉起安装」**：
  - 手机 / 平板端彻底移除跳转浏览器逻辑，支持已下载 APK 断点复用与首次「允许安装未知应用」引导后一键秒装；
  - TV 端补齐国内多镜像自动加速兜底（`ghfast.top` / `gh-proxy.com` / `gh-proxy.org`）、主线程拉起安装、Android 5/6 蓝光机 `file://` 兼容与 Android 8+ 投影仪未知来源权限引导。

### 手机 / 平板版 v0.2.4（2026-12-08）
- **应用内一键下载安装更新**：点击「立即更新」不再跳转浏览器打开 GitHub，直接在应用内显示实时下载进度条（内置 GitHub 国内镜像自动加速兜底），下载完成后通过 `FileProvider` 直接调起系统安装器。
- **全列表防串包检查更新**：升级为扫描最近 15 条 Release 并自动跳过 `tv-*` 标签与 TV 安装包，即使 TV 版标为 Latest 也不会影响手机/Pad 端检查更新。

### 手机 / 平板版 v0.2.3（2026-12-08）
- **新增「连接掌灯 TV」**：在「我的 → 设置 → 连接掌灯 TV」中支持手机 / Pad 扫码配对局域网内的掌灯 TV，并一键将手机/Pad 已有影视源同步推送至电视。
- **Pad 端「继续观看」背景清晰化**：高清化 TMDB / 豆瓣 / 爱奇艺背景图；宽屏设备仅有竖版海报时改用暖黑琥珀柔光底 + 右侧高清未畸变海报渐变，彻底消除拉伸发糊。
- **隐藏第三方爬虫注入浮条**：新增 `SpiderOverlaySilencer` 静默隐藏部分第三方 Type-3 爬虫 JAR 启动时强行插入顶部的蓝青色「正在初始化本地代理」发光条。
- **短剧动漫净化**：修复长篇连载国漫因集数较多被误归为短剧的问题，过滤混入短剧的《吞噬星空》《仙逆》《完美世界》等热门国漫与动画。
- **检查更新隔离**：排除 `zhangdeng-tv-*.apk` 附件，确保手机/Pad 与 TV 版双端在线检查更新互不干扰。

### TV 版 v0.1.1（2026-12-08）
- **隐藏第三方爬虫注入浮条**：同步接入 `SpiderOverlaySilencer`，屏蔽第三方 Type-3 爬虫初始化时插入顶部的蓝青色发光条。
- **短剧动漫净化**：同步升级分类过滤规则，避免长篇国漫混入短剧板块。

### TV 版 v0.1.0（2026-12-07）
- **掌灯 TV 大屏版首发**：独立 `:app-tv` 模块（`minSdk = 21`，兼容 Android 5.0–15），与手机端共用 `:core:*` 解析与播放底层，同时严格隔离两端配置与构建。
- **大屏全流程体验**：涵盖首页（继续观看动态舞台 + 多行海报墙）、电视直播、片库、拼音首字母搜索、追剧与历史、详情选集换源、全屏遥控播放器（5s 播控隐藏 / 15s 下一集倒计时 / 5m 暂停防烧屏）与 5 分组设置页。
- **手机扫码联动**：新增局域网控制台与手机端「连接掌灯 TV」原生配对页，支持手机源一键推到电视。
- **多设备实机调优**：已完成开博尔 4K 蓝光机（Android 6.0.1 API 23）与坚果 4K 投影仪（Android 11 API 30）实机联调，修复旧系统 TLS/字幕字体、高 DPI 投影仪缩放比例、桌面图标锯齿及 Type-3 爬虫 R8 保留规则。

### v0.2.2（2026-12-06）
- **平板 / Pad 全面兼容**：支持华为 MatePad / 小米平板 / 三星 Tab 等平板原生全屏与多窗，`≥600dp` 宽屏自动切换为左侧 `NavigationRail` 导航栏、多列海报墙及居中限宽详情/设置页；播放器与扫码页顺应平板自然方向。
- **搜索框实时片名联想 + 搜索历史分区隔离**：输入文字实时联想热门片名（本地热播优先 + 豆瓣热门补全，点击即搜）；首页 / 片库 / 短剧三端搜索联想与搜索历史均严格隔离（片库过滤短剧，短剧仅出短剧）。
- **播放器体验增强**：新增屏幕左右滑动手势控制播放进度（居中实时显示目标时间与快进/快退秒数）；修复手机横屏播放返回主界面后未自动恢复竖屏的问题。
- **分类净化**：过滤混入国产电影/片库的体育赛事（NBA/CBA/五大联赛等）以及混入短剧页的动漫/年番（如《斗破苍穹年番》）。
- **双通道容灾检查更新**：GitHub API 限流或异常时自动切换 `releases/latest` 重定向解析，检查更新更稳定。

### v0.2.1（2026-12-04）
- **修复底部白边与顶栏图标配色**：强制深色透明系统栏，解决华为/鸿蒙、小米/澎湃、OPPO、vivo 在系统浅色模式下的底部白边与顶栏黑字问题。
- **折叠屏与挖孔屏适配**：解除竖屏锁死，开启完整 `resizeableActivity` 与 `configChanges`，折叠屏展开无缝全屏且不重启；补齐底部安全区。
- **启动无感检测更新**：每次打开 App 自动静默检测 GitHub Releases 新版本，有更新时弹窗提示并支持一键下载。
- **导入/新增源自动极速刷新**：导入或新增影视源后立即取消旧任务并以新源全量并发刷新，自动补跑热播匹配。

### v0.2.0（2026-12-04）
- **首页极速刷新 & 自定义板块**：三路并行刷新与流式落库；支持热播剧集/电影/动漫/少儿/短剧/全球热门（TMDB 优先 + 豆瓣免 Key 兜底）自由开关与排序；后台自动高清化海报。
- **极速流式搜索**：本地秒出 + 14 路并发在线流式搜索，自动拦截失效源站脏数据并按匹配度排序。
- **完整设置与个人中心**：独立「设置」页（影视源、TMDB 状态、首页板块、清理缓存、关于与检查更新），「我追的剧」与「观看历史」支持全量二级页管理。

## 构建方式
```bash
cd android

# 手机 / 平板版 Release APK
./gradlew :app-phone:assembleRelease

# TV 大屏版 Release APK
./gradlew :app-tv:assembleRelease
```
输出 APK 分别位于：
- 手机 / 平板版：`android/app-phone/build/outputs/apk/release/zhangdeng-v0.2.8-release.apk`
- TV 大屏版：`android/app-tv/build/outputs/apk/release/zhangdeng-tv-v0.1.5-release.apk`
