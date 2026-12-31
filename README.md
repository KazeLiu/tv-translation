# 视译直播 · TV Translation

在 Android TV 上看直播，给没有字幕的节目加上实时字幕。可以给中文新闻配普通话听写字幕，也可以把外语节目翻译成中文，原文和译文一起看。

电视通过 Media3 播放你自己的直播源。启用字幕后，播放器把已经解码的声音发送给局域网里的 Rust 服务，后端无需再次连接直播源。TinyASR 听写，英译中优先用 OPUS-MT 专项包，通用 M2M100 可选装。下载模型后可在同一进程内离线运行，无需翻译 API 密钥、Python 或显卡直通。

**开发进度**　此前已在 MuMu 上用 CCTV-13 验证直播取音、普通话听写和字幕显示。Windows 原生 Release 已用英文合成语音验证 WebSocket 识别与英译中。Docker 镜像、电视外语直播和长时间播放稳定性待验证。

## 选择使用方式

| 想做什么 | 需要准备 |
| --- | --- |
| 看直播、收藏频道、查看节目单 | Android TV 客户端和自己的 M3U 或 TVBox 订阅，节目单可选 |
| 给普通话节目加中文字幕 | 再部署识别服务，下载 `zh` 模型，无需翻译 API 密钥 |
| 看英语节目和双语字幕 | 下载英语听写包 `en` 和翻译包 `en-zh` |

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

## 离线翻译

### Windows Docker 快速开始

在使用 Linux 容器的 Docker 主机上，从仓库根目录打开 PowerShell。首次使用时复制配置，已有配置可直接保留。

```powershell
if (!(Test-Path docker/.env)) { Copy-Item docker/.env.example docker/.env }
```

编辑 `docker/.env`，设置私密的 `AUTH_TOKEN`。预热语言填 `PRELOAD_LANGS=en` 或留空。确认 `TRANSLATOR_PROVIDER=local`，然后执行以下命令。

```powershell
docker compose --env-file docker/.env -f docker/docker-compose.yml run --rm --build download-models en en-zh
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --build
Invoke-RestMethod http://127.0.0.1:18080/healthz | ConvertTo-Json -Depth 4
```

下载容器只在手动运行时写入 `docker/models`，服务容器以只读方式挂载该目录。确认 `translation.models.opus` 为 `installed` 或 `loaded`。电视端源语言选英语，目标选简体中文，字幕样式选双语或译文。仅原文模式跳过翻译。首次请求才加载权重，加载后同一进程复用。未安装的包显示为 `null`。

### 从电视或手机加载模型

在电视「翻译与字幕」中设置服务地址和访问令牌。点击「翻译模型」在自动、英译中专项、通用 M2M100 间切换，也可以在播放时通过快捷面板的「模型」切换。该偏好对所有频道生效，切换时会更新当前字幕会话。模型权重保存在服务器。

选择「加载并试译英语」，服务将用当前模型把 “The next train arrives at noon.” 翻译为简体中文，显示译文和耗时。这个操作无需启用频道字幕。试译后可用「测试翻译服务连通性」确认模型状态。手机配置页同样支持选择模型和试译，请先保存设置再试译。使用外部翻译服务时试译也会请求该服务。

### Linux / WSL 或已有听写服务

下载所需的识别包和翻译包。已有英语听写包时可以单独执行 `sh docker/scripts/download-models.sh en-zh`。

```sh
sh docker/scripts/download-models.sh en en-zh
docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --build --force-recreate
```

### 配置和行为

- `en-zh` 下载 [OPUS-MT 英译中 INT8](https://huggingface.co/sankity/opus-mt-en-zh-ct2-int8)，约 82.5 MB，保存在 `/models/opus-en-zh`。仅英译中时不用下载通用包。英语识别权重包含俄、乌语，共用一个 TinyASR 文件。
- `translation` 单独下载 [M2M100 418M INT8](https://huggingface.co/mydubber-org/m2m100-418M-ct2-int8/tree/71ff251591f41fa743595db5577a144460d77296)，约 496 MB。脚本校验 SHA-256。已有文件校验失败时会停止，请核对报错文件后移走损坏的副本再下载。
- `channel.switch` 和试译 POST 可传 `translation_model`。省略或 `auto` 时，英语到中文优先选已安装的专项包，否则查找通用包。指定 `opus` 或 `m2m100` 时严格使用该包。只会加载服务器本地文件，不触发网络下载。默认 `TRANSLATOR_THREADS=2`，同时执行一次推理。`TRANSLATOR_TIMEOUT_MS=4000` 包含等待和冷加载时间。超时、缺少模型或加载失败时保留原文，不请求外部服务。
- Rust 服务通过本地绑定调用 CTranslate2 和 SentencePiece。Dockerfile 已包含编译环境。直接编译服务源码时，需准备 CMake 3.24 或更高版本、C++17 编译器和 OpenMP 运行库。
- 翻译按句进行。支持的语言取自模型词表，中文译文按 `zh-CN` 或 `zh-TW` 转换字形。粤语 `yue` 可听写，当前翻译包没有对应的独立语言标记，跨语言翻译会报告 `translation_language_unsupported`。
- 本地跨语言翻译优先采用识别器的自然句界。连续播报超过约 4 秒后尝试在停顿处分段，6 秒后缩短停顿要求，约 9 秒强制收句，可能在词中间切开。新定稿会取代尚未完成的旧句。草稿翻译只在客户端请求 `translate_partial` 时启用，使用 TinyASR 二次解码的前缀。当前电视客户端默认只请求定稿翻译。

### 英译中整句与术语

可选配置文件为 `docker/models/en-zh.json`，UTF-8 编码。重启服务后生效。以下示例适用于本地英译中，其他语向和外部服务不读取这些规则。

```json
{
  "sentences": {"Good morning, everyone.": "大家早上好。"},
  "terms": [
    {"source": "BBC World Service", "from": "英国广播公司世界服务公司", "to": "BBC 国际广播电台"}
  ]
}
```

整句匹配去除首尾空白，区分大小写和标点。命中时直接使用指定译文。否则按顺序修正术语，原文包含 `source` 且译文包含 `from` 时替换为 `to`，最后再转换简繁。可通过 `/healthz` 的 `translation.glossary_entries` 核对条数。文件格式有误时 `glossary_error` 会提示，仍可正常推理。

### 不连接电视单独试译

以下接口使用 `Authorization: Bearer <AUTH_TOKEN>`。PowerShell 示例从当前进程的 `AUTH_TOKEN` 环境变量读取令牌，Docker 的 `.env` 文件不会自动设置该变量。

```powershell
$headers = @{ Authorization = "Bearer $env:AUTH_TOKEN" }
$api = "http://127.0.0.1:18080/api/translation"
Invoke-RestMethod "$api/status" -Headers $headers
Invoke-RestMethod "$api/languages" -Headers $headers
$body = @{ source_lang = 'en'; target_lang = 'zh-CN'; text = 'The next train arrives at noon.' } | ConvertTo-Json
Invoke-RestMethod "$api/test" -Method Post -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

`live_sources` 是能用于翻译的已安装识别语种，`model_languages` 是已安装翻译模型涉及的语种，不代表任意方向都可翻译。试译需明确指定源语言，文本最多 4096 字节，响应含 `translated` 和 `translate_ms`。同语种直接返回原文，检查翻译时请用不同的源语言和目标语言。

### CPU 选型与延迟排查

Windows 原生 Release、Ryzen 7 5800H、OPUS-MT INT8、单客户端串行试译。每次启动先翻译火车到站提示，再用同一组 6 句英文短句测热推理。下表为单轮服务端耗时，包含本地分词和中文转换，不含听写、网络和电视绘制。

| 翻译线程 | 首次请求 | 热请求平均 | 热请求范围 |
| --- | ---: | ---: | ---: |
| 2 | 1854 ms | 962 ms | 880–1119 ms |
| 4 | 1464 ms | 556 ms | 532–627 ms |

本轮保持 CPU 推理，未集成 CUDA。新建 `.env` 的示例用 4 线程，未配置时仍为 2。已有设置不自动更改。i3-12300T 上可分别比较 2 和 4，关注实际播放时的丢帧和超时。先在电视上试译一次可以提前加载模型。默认超时 4 秒，通用模型在本次笔记本上冷启动试译曾耗时 5.3 秒，选用该包时可按服务器实测调高超时。

`/metrics` 中 `tv_translation_duration_seconds` 为成功请求累计直方图，含冷启动。观察 `tv_translation_queue_seconds_total`（取得工作位前累计等待）、`tv_translation_load_seconds_total`（模型加载累计耗时）、`tv_translation_timeouts_total`、`tv_asr_dropped_frames_total` 的增量以区分排队、首次加载和算力不足。因超时或被取代而未取得工作位的等待不计入累计等待时间。

### 给其他服务器的模型安装说明

1. 保留现有 `docker/.env`、模型和令牌。先查看 `/healthz` 的 `languages` 与 `translation.models`。以下命令在仓库根目录运行，要求 Docker Compose 使用 Linux 容器。
2. 只选需要的语种。当前集成的专项包为英语到中文的 `en-zh`。日、韩、葡到中文可共用一个 `translation` 包，分别配套 TinyASR 识别包 `ja`、`ko`、`pt`。葡萄牙语映射到 `en-es-it-pt`。下载脚本会验证通用翻译包，已有文件不重复下载。运行前请核对 [TinyASR 现有文件名](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)，不要将其他模型改名当作专项包。
3. 例如只添加日语，执行 `docker compose --env-file docker/.env -f docker/docker-compose.yml run --rm --build download-models ja translation`。需要韩语或葡语时把 `ja` 换成 `ko` 或 `pt`。三者都需要时可以一次传入 `ja ko pt translation`。
4. 设置 `TRANSLATOR_PROVIDER=local`。预热语言只填实际安装的听写语言，或留空。执行 `docker compose --env-file docker/.env -f docker/docker-compose.yml up -d --build --force-recreate tv-asr-server`，等待健康检查通过。
5. 确认 `translation.models.m2m100` 为 `installed` 或 `loaded`。按上面的接口示例传入对应源语言、真实文本、目标 `zh-CN` 和 `translation_model=m2m100`。核对译文和耗时，复查健康状态变为 `loaded`。电视选“自动优先小模型”或“通用 M2M100”。语种未列在电视手动菜单时，选自动识别。
6. 专项模型有各自的分词器、词表、方向和语言标记。日、韩、葡的独立专项包尚未适配，不能仅靠放入权重自动添加。上述三个语向是服务器接入步骤，本轮实测限于英文到中文。

### 已有外部翻译配置的迁移

旧版 Compose 固定使用外部接口。升级后默认使用本地模型，即使保留了旧地址或密钥也不会请求该地址。需要继续使用原服务时，显式设置 `TRANSLATOR_PROVIDER=openai_compat`，并按下表配置。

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

### 服务运行说明

- 下载脚本无参数时只下载日语、英语/俄语/乌克兰语、韩语、中文、粤语识别模型以及 Silero VAD 和 TinyLID。可用 `sh docker/scripts/download-models.sh ja en ko fr-de` 选择模型包。脚本跳过已有的识别文件。可选文件名见 [TinyASR 模型目录](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)。
- 启动时扫描挂载目录。补充模型后需重启服务。只下载部分模型时同步调整 `PRELOAD_LANGS`，留空表示不预热。预热模型缺失时服务会报告配置错误。
- `MAX_LOADED_MODELS` 按模型文件计数，默认 4。达到上限时淘汰最近最少使用的空闲模型，全部占用时返回 `model_pool_busy`。空闲约 15 分钟后释放。每个 WebSocket 连接占一个推理工作位，`MAX_SESSIONS` 默认为 4。
- `GET /healthz` 返回识别语种、已加载的识别包和翻译状态。顶层 `status` 表示听写服务存活，翻译模型缺失时仍可听写。健康检查不验证模型输出。`GET /metrics` 除识别指标外，还提供翻译成功、错误、超时、缓存命中、被取代的任务数和成功请求累计耗时。计数从进程启动时累计，翻译请求含独立试译，直接返回原文和缓存命中不计入推理成功次数。
- 电视调试信息里的「取音至回包」从播放器取出音频开始，计到收到对应识别事件为止。它不包含视频缓冲和字幕绘制时间。
- [WebSocket 协议](server/src/protocol.rs)使用递增的 `generation` 区分频道和线路，以 `segment_id` 匹配定稿和译文。每个音频包包含 16 字节帧头和 40 毫秒的 16 kHz 单声道 PCM。翻译队列满时定稿携带 `translation_error`，保留原文。
- 识别库固定在 [dkaraush/tinyasr 的 c2e03f2](https://github.com/dkaraush/tinyasr/tree/c2e03f26442ab2e4b9e14c3919a85eede2f86d84)。首次构建需要访问 GitHub 和 crates.io。镜像内置翻译引擎，模型单独下载。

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

直播地址由电视保存。开启字幕后，电视将音频、频道名和当前节目名发送到识别服务。默认本地模式在服务进程内翻译当前句。显式开启 `openai_compat` 后，跨语言翻译才会把字幕文本、最近四组原译文、频道名和节目名发送给配置的翻译接口。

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
