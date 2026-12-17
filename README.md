<h1 align="center">Stoney Desk</h1>

<p align="center">把 Android 平板横放在手边，看时间、翻日历，也能顺手切歌。</p>

<p align="center">
  <a href="https://github.com/mylonite5837/stoney-desk-public/releases/latest"><strong>下载 Android 版与电脑工具</strong></a>
  &nbsp; · &nbsp; <a href="#快速上手">快速上手</a>
  &nbsp; · &nbsp; <a href="desktop-lan/README.md">连接 YesPlayMusic</a>
</p>

![双组件桌面，左侧显示时间与日期，右侧显示月历](docs/screenshots/desk.webp)

| 数字时钟 | 双城时钟 |
| :---: | :---: |
| [![数字时钟](docs/screenshots/digital.webp)](docs/screenshots/digital.webp) | [![双城时钟，地球上显示两座城市此刻的昼夜分布](docs/screenshots/world.webp)](docs/screenshots/world.webp) |
| **艺术时钟** | **夜间** |
| [![艺术时钟](docs/screenshots/gallery.webp)](docs/screenshots/gallery.webp) | [![夜间时钟，黑底低亮度红色数字](docs/screenshots/night.webp)](docs/screenshots/night.webp) |

<sub>公开版 0.5.5 · Android 15 平板模拟器运行截图 · 1500 × 1000 · 点击图片查看大图</sub>

## 快速上手

支持 **Android 10 及以上**。Android 13 起支持实时玻璃折射与地球光照。只看时间，无需联网或安装电脑工具。

1. 在[下载页](https://github.com/mylonite5837/stoney-desk-public/releases/latest)选择后缀为 `.apk` 的文件，安装到平板。公开版 0.5.0 可直接覆盖升级。
2. 横放平板，在空白处左右滑动，挑选喜欢的时钟。长按空白处打开设置。
3. 在「外观」选择叠峦、晨曦、潮汐，或使用自己的照片。在「通用」里可以手选天气城市，也可以使用大致位置。

| 想做什么 | 如何操作 |
| --- | --- |
| 在日历、音乐和照片之间切换 | 在双组件桌面的右侧上下滑动 |
| 使用专注计时 | 双击时间，拖动顶部滑块切换计时工具 |
| 同时看两座城市的时间 | 打开「通用 → 双城时钟」，分别选城或交换左右位置 |
| 浏览唱片 | 在唱片区横滑，点中央预览或侧边封面播放。停留 5 秒未选择，自动回到当前曲目 |
| 查看播放器 | 点正在播放的中央封面，向下滑动返回桌面 |

## 连接音乐

每次启动默认使用本地音乐。播放时可自动切到音乐卡片，整屏流光跟随封面配色。暂停并闲置 5 分钟后，桌面会回到之前的日历或照片。

**平板上的网易云音乐**  
先在网易云音乐播放一首歌，再到「媒体连接」授予通知使用权。系统授予的权限范围较广，应用仅使用网易云音乐的媒体会话，不读取通知正文。可随时撤销授权。

**电脑上的 YesPlayMusic**  
电脑和平板需在能直接互访的可信家庭网络中。打开 YesPlayMusic 的 MCP 服务，运行对应系统的 [StoneyDesk-LAN](desktop-lan/README.md)，选择家庭网卡。在平板的「媒体连接 → 同一网络」输入电脑地址和本次配对码。升级时请同步更新电脑工具，每次重启工具后重新配对。请勿转发端口。连接后可在播放器中按需查看歌词。

<details>
<summary>为什么有时看不到相邻封面？</summary>

相邻封面取决于播放器提供的队列和图片。可先在「媒体诊断」查看队列。本地模式会按播放器提供的地址或歌曲编号向网易云音乐请求封面。没有可用队列时，横滑会切换上下首。播放器不支持直接跳转时，跨多首可能短暂听到中间歌曲。

</details>

## 数据和来源

- 设置、所选照片的读取授权与电脑地址保存在设备上。配对码仅在内存中使用。天气请求向 [Open-Meteo](https://open-meteo.com/) 发送城市坐标或经约 0.1 度取整的前台大致位置。在线搜城会发送关键词，城市数据来自 [GeoNames](https://www.geonames.org/)。使用网络服务请遵守其使用条款和数据署名要求。
- 玻璃光学计算参考 [yinzige/liquid-glass](https://github.com/yinzige/liquid-glass) 的 OpticalField，使用 Android 图形层和着色器实现。昼夜贴图来自 [three-globe](https://github.com/vasturiano/three-globe) 示例，致谢 NASA 和 NOAA。贴图校验值、来源及许可见 [earth-assets.sh](earth-assets.sh) 和应用资源中的 earth-credits.txt。

## 构建和验证

使用 JDK 17、Gradle 8.9、Android SDK 35，在仓库根目录执行以下命令。脚本会下载并校验地球贴图。应用运行时可离线显示地球。

```sh
bash earth-assets.sh
cd android
gradle testDebugUnitTest assembleDebug
```

电脑工具以 Python 3.12 构建，在 desktop-lan 目录安装 requirements.txt 中的依赖后，运行 `python -m unittest -v` 和 `python desk_lan.py`。正式版 Android 安装包在构建工作区外签名。


## 验证发布包

可按下载页提供的 SHA256SUMS 核对文件。Android 版的签名证书 SHA-256 指纹为 `821c0c218e632ef47bce486f70cae0896f8182f85252f8f6c0ceccae7e764759`。签名在离线工作区完成，发布流程仅保存与该次构建精确匹配的公开签名块、校验值与版本标识。它会核对来源、文件摘要和签名后再发布。电脑工具为便携程序，未做平台签名或公证。
