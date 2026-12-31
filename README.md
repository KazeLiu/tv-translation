# 视译直播 · TV Translation

在 Android TV 上看直播，给没有字幕的节目加上实时字幕。可以给中文新闻配普通话听写字幕，也可以把外语节目翻译成中文，原文和译文一起看。

电视通过 Media3 播放你自己的直播源。启用字幕后，播放器把已经解码的声音发送给局域网里的 Rust 服务，后端无需再次连接直播源。普通话听写可以完全在本地完成。跨语言翻译支持 Ollama、vLLM 或其他提供 OpenAI 兼容接口的服务。

**开发进度**　Android Debug APK 和 Rust Release 已构建成功。已在 MuMu 上用 CCTV-13 验证直播取音、普通话听写和字幕显示，长时间播放稳定性仍待验证。

## 选择使用方式

| 想做什么 | 需要准备 |
| --- | --- |
| 看直播、收藏频道、查看节目单 | Android TV 客户端和自己的 M3U 或 TVBox 订阅，节目单可选 |
| 给普通话节目加中文字幕 | 再部署识别服务，下载 `zh` 模型，无需翻译 API 密钥 |
| 看外语节目和双语字幕 | 下载对应源语言模型，配置翻译服务 |

仓库不提供频道列表、直播源或模型权重。只看直播可以直接跳到 [Android TV](#android-tv)。

## 从普通话字幕开始

在有 Docker Compose、`curl` 和 `gzip` 的 Linux 或 WSL 环境中运行。

```sh
git clone https://github.com/KazeLiu/tv-translation.git
cd tv-translation
sh docker/scripts/download-models.sh zh
cp -n docker/.env.example docker/.env
```

在 `docker/.env` 中将 `PRELOAD_LANGS` 改为 `zh`，并给 `AUTH_TOKEN` 填入自己生成的随机令牌。只下载了中文模型时，保留示例中的日、英、韩预热设置会导致启动失败。

```sh
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --build
curl -fsS http://127.0.0.1:18080/healthz
```

首次构建需要访问 GitHub 和 crates.io。健康检查中的 `languages` 和 `loaded_models` 均出现 `zh` 后，在电视上把源语言设为「中文」，目标设为 `zh-CN`，字幕样式选「仅原文」。此模式只听写，不请求翻译。长句显示最新两行，连续播报时优先按停顿分段，中文最长约 12 秒收一次句，可能在词中间断开。

字幕默认距画面底部 25%，便于避开新闻条。可用电视快捷菜单或「翻译与字幕」中的「字幕距底部」以 5% 为单位调节，手机配置页支持输入 5% 到 45% 之间的整数。

## 添加其他语言和翻译

例如，给现有服务加入日语、英语和韩语模型，在项目根目录执行下面的命令。

```sh
sh docker/scripts/download-models.sh ja en ko
```

在 `docker/.env` 设置下列参数。翻译服务和模型需要单独准备。

| 变量 | 用法 |
| --- | --- |
| `PRELOAD_LANGS` | 例如 `zh,ja,en,ko`，留空按需加载 |
| `TRANSLATOR_BASE_URL` | 默认 `http://host.docker.internal:11434/v1`。从容器内应能访问，程序自动追加 `/chat/completions` |
| `TRANSLATOR_MODEL` | 填翻译服务实际提供的模型名，示例为 `qwen2.5:7b-instruct` |
| `TRANSLATOR_API_KEY` | 翻译服务的密钥，仅保存在后端。电视使用单独的 `AUTH_TOKEN` |
| `TRANSLATOR_TIMEOUT_MS` | 单次翻译超时，默认 4000 毫秒 |

应用配置并重新扫描模型目录。

```sh
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --force-recreate
```

- 默认下载日语、英语/俄语/乌克兰语、韩语、中文、粤语模型以及 Silero VAD 和 TinyLID。可用 `sh docker/scripts/download-models.sh ja en ko fr-de` 选择模型包。脚本跳过已有文件。可选文件名见 [TinyASR 模型目录](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)。
- 启动时扫描挂载目录。补充模型后需重启服务。只下载部分模型时同步调整 `PRELOAD_LANGS`，留空表示不预热。预热模型缺失时服务会报告配置错误。
- `MAX_LOADED_MODELS` 按模型文件计数，默认 4。达到上限时淘汰最近最少使用的空闲模型，全部占用时返回 `model_pool_busy`。空闲约 15 分钟后释放。每个 WebSocket 连接占一个推理工作位，`MAX_SESSIONS` 默认为 4。
- `GET /healthz` 返回已安装语种和当前加载的模型名。健康检查不验证翻译密钥或模型输出。`GET /metrics` 提供工作位、模型数量、收到和处理的音频帧数、服务端队列丢帧数、识别耗时、字幕事件数和翻译错误计数。计数从进程启动时累计，字幕事件包含草稿和定稿。
- 电视调试信息里的「取音至回包」从播放器取出音频开始，计到收到对应识别事件为止。它不包含视频缓冲和字幕绘制时间。
- [WebSocket 协议](server/src/protocol.rs)使用递增的 `generation` 区分频道和线路，以 `segment_id` 匹配定稿和译文。每个音频包包含 16 字节帧头和 40 毫秒的 16 kHz 单声道 PCM。翻译队列满时定稿携带 `translation_error`，保留原文。
- 推理库固定在 [dkaraush/tinyasr 的 c2e03f2](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84)。首次构建需要访问 GitHub 和 crates.io。运行容器不包含模型或翻译引擎。

## Android TV

准备 JDK 17 和 Android SDK 35，在项目根目录执行构建。

```sh
cd android-tv
./gradlew :app:assembleDebug
```

Windows 下改用 `.\gradlew.bat :app:assembleDebug`。安装包位于 `android-tv/app/build/outputs/apk/debug/`。不确定电视的 CPU 架构时，可以选择 `app-universal-debug.apk`，其中包含 arm64-v8a 和 armeabi-v7a 两种架构。

### 用手机配置电视

1. 首次打开时，用同一局域网的手机扫描电视二维码。也可以在浏览器输入电视显示的 `http://电视地址:10481`，再输入配对码。
2. 填入 M3U 或 TVBox 文本订阅地址。节目单支持 XMLTV 和 gzip。地址为空时不请求相应数据。
3. 填入 `ws://服务端地址:18080/ws/translate` 和 `AUTH_TOKEN`。保存后可检测后端，查看 HTTP 延迟和语种。手机页面不回显已存令牌，换地址后需重新填写。
4. 播放时长按确认键，在快捷面板开启当前频道的实时翻译。自动模式先累计约两秒人声，再回放缓冲音频。识别结果在下次选到该频道时复用。切换源语言会清除之前的检测结果。
5. 配置服务的 API 要求 `X-TV-Pin` 请求头，配对码随 Activity 创建。上传接口接收原始 APK，最大 256 MiB，需在电视系统安装器内确认。默认 HTTP 和 WS 适用于可信局域网，避免将端口直接映射到公网。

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

直播地址由电视保存。开启翻译后，电视将音频、频道名和当前节目名发送到识别服务。跨语言翻译会把字幕文本、最近四组原译文、频道名和节目名发送给你选定的翻译接口。需要把这些内容保留在局域网内时，请使用本地翻译服务。

## 构建与更新

- Android 工作流由手动操作或 `v*` 标签触发。仓库需提供 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD` 四个 Actions Secrets。工作流上传 arm64-v8a、armeabi-v7a、universal 三份签名 APK 到 Actions 构建产物。发布新版本前同步修改 Gradle 的版本名和版本号。
- 手机端的更新地址默认留空。可填 `https://api.github.com/repos/所有者/仓库/releases/latest` 或 `https://gitee.com/api/v5/repos/所有者/仓库/releases/latest`。发行版标签使用 `vX.Y.Z`，将工作流生成的 APK 作为发行附件。下载代理为可选的 HTTPS 前缀。
- Docker 工作流构建 linux/amd64 和 linux/arm64。分支上手动触发仅构建，标签构建会推送到 GHCR。

## 尚待验收

- 翻译开关当前会释放并重建播放器以调整音频直通策略，可能短暂中断画面。服务端没有直播源拉流逻辑。需实测单连接限制源、播放连续性、切台和断网恢复。
- 已接入 OpenAI 兼容翻译。其他独立翻译提供商、单独的手机和平板界面、自定义证书策略及部分视觉动效尚未实现。
- 需要验证两个 ARM 架构的解码器和 16 KB 页对齐、遥控器焦点、局域网配置、开机拉起与画中画。300–900 ms 延迟和连续播放 4 小时均为设计目标。

## 许可与致谢

本项目原创代码和文档采用 [MIT + No Claude（MITNC-1.0）](LICENSE) 许可。第 2 条排除了 Anthropic 及条款列明的相关主体，允许其他符合条件的使用者商用。完整范围见 [许可证原文](LICENSE)。

感谢 [mytv-android](https://github.com/sakana164/mytv-android) 提供直播操作设计参考，以及 [TinyASR](https://github.com/dkaraush/tinyasr) 提供流式语音识别能力。第三方组件保留各自许可，分发 APK 前请阅读 [第三方许可说明](THIRD_PARTY_NOTICES.md)，尤其是默认 FFmpeg 解码器的 GPLv3 条款。
