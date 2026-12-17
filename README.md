# Stoney Desk

把横放的 Android 平板变成桌面时钟和音乐遥控器。支持本地网易云音乐，或连接同一家庭网络里运行 YesPlayMusic 的电脑。适用 Android 10 及以上，Android 13 起支持实时折射和地球着色。

[下载安装包和电脑工具](https://github.com/mylonite5837/stoney-desk-public/releases/tag/v0.5.0) · [同一网络使用说明](desktop-lan/README.md)

## 从时钟开始

- 长按空白处打开设置。在唱片区外左右滑动，切换双组件、全屏数字、双城、艺术和夜间时钟。在双组件右侧上下滑动切换卡片。双击时间进入计时，拖动顶部滑块切换计时工具。
- 在「通用 → 双城时钟」选择左右两城，也可一键交换。每颗地球的中心与城市经纬度对应，使用当地时区。昼夜分界线随时间移动，夜灯使用静态地球影像。
- 在「通用」打开天气，选「使用定位」或「选择城市」。未授权时不会默认显示某个城市的天气。天气位置与双城选择独立。
- 在「外观」选择程序绘制的叠峦、晨曦、潮汐或自己的相册。播放音乐时，唱片的颜色决定整屏环境光。
- 每次冷启动回到本地音乐。播放时可自动显示音乐卡片，暂停并闲置五分钟后切回之前的日历或照片。轻点中央唱片展开播放器，横滑切歌。侧边封面依赖播放器提供的队列与图片。

## 连接音乐

1. **本地**　用平板上的网易云音乐播放歌曲，进入「媒体连接」按需授予通知使用权。系统授予的权限范围较广，应用只使用该播放器的媒体会话，不读取通知正文。可以随时撤销。在「媒体诊断」可检查播放器是否返回队列。
2. **同一网络**　在电脑上打开 YesPlayMusic，启用 MCP，运行对应系统的 StoneyDesk-LAN，选择家庭网卡。平板进入「媒体连接 → 同一网络」，输入工具给出的地址和本次配对码。电脑工具重启后配对码会变化。请使用互通的可信家庭网络，勿转发端口。歌词在二级播放器中按需加载。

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
