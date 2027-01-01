# 视译直播 · TV Translation

在 Android TV 上看直播，给没有字幕的节目加上实时字幕。可以给中文新闻配普通话听写字幕，也可以把外语节目翻译成中文，原文和译文一起看。

[Android TV 客户端](android-tv/) 使用 Media3 播放你提供的直播源。只看直播、收藏频道或查看节目单，不需要部署字幕服务。仓库不提供直播源或频道列表。

实时听写和翻译由独立的 [KazeSpeech（风语）](https://github.com/KazeLiu/kaze-speech) 提供。开启字幕后，电视把已解码的音频发送给服务，不需要服务端再次连接直播源。

## 构建 Android TV 客户端

准备 JDK 17 和 Android SDK 35，在项目根目录执行构建。

```sh
cd android-tv
./gradlew :app:assembleDebug
```

Windows 下改用 `.\gradlew.bat :app:assembleDebug`。安装包位于 `android-tv/app/build/outputs/apk/debug/`。不确定电视的 CPU 架构时，可以选择 `app-universal-debug.apk`，其中包含 arm64-v8a 和 armeabi-v7a 两种架构。

## 用手机配置电视

1. 首次打开时，用同一局域网的手机扫描电视二维码。也可以在浏览器输入电视显示的 `http://电视地址:10481`，再输入配对码。
2. 填入 M3U 或 TVBox 文本订阅地址。节目单支持 XMLTV 和 gzip。地址为空时不请求相应数据。
3. 保存设置后即可选台播放。需要实时字幕时，再配置下方的翻译服务。

配置服务的 API 要求 `X-TV-Pin` 请求头，配对码随 Activity 创建。上传接口接收原始 APK，最大 256 MiB，需在电视系统安装器内确认。默认 HTTP 和 WS 适用于可信局域网，避免将端口直接映射到公网。

### 实时字幕（可选）

1. 按 [KazeSpeech 部署说明](https://github.com/KazeLiu/kaze-speech#readme) 准备 TinyASR 和 Index-Translate-2B。
2. 在电视「翻译与字幕」或手机配置页填写服务根地址（如 `ws://192.168.1.2:18080`）和访问令牌 `AUTH_TOKEN`。可先检测服务，再试译并保存。手机页面不回显已存令牌，换地址后需重新填写。
3. 播放时长按确认键，在快捷面板开启当前频道的实时翻译。普通话听写选择「中文」和「仅原文」；英译中选择「英语」和「简体中文」，再选择双语或仅译文。

自动识别会先累计约两秒人声，再回放缓冲音频。置信度达到 50% 时，下次选到该频道会复用识别结果；置信度较低时仅供本次播放使用。切换源语言会清除之前的检测结果。

### 遥控器与触屏操作

| 操作 | 功能 |
| --- | --- |
| 上下键、数字键 | 换台、按频道号选台 |
| 左右键 | 同频道切线路 |
| 短按确认、长按频道卡片 | 选台、切换收藏 |
| 菜单键、长按确认或长按下键 | 翻译、源语言、目标语言、线路、画面比例、字幕和更多设置 |
| 单击、长按、上下或左右滑动 | 选台、快捷面板、换台或切线路 |
| 返回键 | 关闭浮层 |

### 代理与 GitHub 订阅

在手机配置页的「网络代理」中按需填写，留空关闭。保存后会自动重新加载订阅和节目单。GitHub 文件页的 `blob` 链接会自动转换为 Raw 地址，历史记录保留原链接。

| 设置 | 格式和作用 |
| --- | --- |
| 总代理 | `http://192.168.1.10:7890` 或 `socks5://192.168.1.10:1080`。填写电视可访问的代理主机和端口，支持无需认证的代理。用于订阅、节目单、台标、HTTP/HLS 播放、外网字幕服务和更新。局域网 IP 直连，RTSP 沿用原播放器连接。 |
| GitHub 加速前缀 | 以 `/` 结尾的 HTTPS 前缀，仅拼接到 `github.com`、`githubusercontent.com` 及其子域的内容请求前。第三方加速服务能看到这些请求的完整链接。 |
| 更新专用代理前缀 | 在「安装应用」内填写。仅检查版本和下载 APK 时优先使用，避免与 GitHub 加速前缀重复拼接。 |

## 数据流与隐私

直播地址由电视保存。开启字幕后，电视将音频、频道名和当前节目名发送到识别服务。翻译时，风语将当前字幕文本发送至配置的 Index-Translate-2B 实例。仅原文跳过翻译。客户端在请求头中携带访问令牌，跨网络访问应使用 `wss://`。

## 发布与更新

- Android 工作流由手动操作或 `v*` 标签触发。仓库需提供 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD` 四个 Actions Secrets。工作流上传 arm64-v8a、armeabi-v7a、universal 三份签名 APK 到 Actions 构建产物。发布新版本前同步修改 Gradle 的版本名和版本号。
- 手机端的更新地址默认留空。可填 `https://api.github.com/repos/所有者/仓库/releases/latest` 或 `https://gitee.com/api/v5/repos/所有者/仓库/releases/latest`。发行版标签使用 `vX.Y.Z`，将工作流生成的 APK 作为发行附件。下载代理为可选的 HTTPS 前缀。

## 尚待验收

- 翻译开关当前会释放并重建播放器以调整音频直通策略，可能短暂中断画面。需实测单连接限制源、播放连续性、切台和断网恢复。
- 需要验证两个 ARM 架构的解码器和 16 KB 页对齐、遥控器焦点、局域网配置、开机拉起与画中画。300–900 ms 延迟和连续播放 4 小时均为设计目标。

## 许可与致谢

本项目原创代码和文档采用 [MIT + No Claude（MITNC-1.0）](LICENSE) 许可。第 2 条排除了 Anthropic 及条款列明的相关主体，允许其他符合条件的使用者商用。完整范围见 [许可证原文](LICENSE)。

感谢 [mytv-android](https://github.com/sakana164/mytv-android) 提供直播操作设计参考。第三方组件保留各自许可，分发 APK 前请阅读 [第三方许可说明](THIRD_PARTY_NOTICES.md)，尤其是默认 FFmpeg 解码器的 GPLv3 条款。
