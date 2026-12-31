# 第三方项目与许可

[视译直播的许可证](LICENSE)适用于本项目的原创代码及文档。第三方作品保留各自的许可。

## Android 播放器

频道解析、选台和遥控器交互参考了 [sakana164/mytv-android](https://github.com/sakana164/mytv-android)。保留其 MIT 许可声明如下。

```text
MIT License

Copyright (c) 2020-PRESENT yaoxieyoulei

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

默认构建通过 Maven 获取 [Jellyfin Media3 FFmpeg Decoder 1.8.0+1](https://central.sonatype.com/artifact/org.jellyfin.media3/media3-ffmpeg-decoder/1.8.0%2B1)。该组件声明采用 GPLv3。本仓库未附带该组件的 AAR 或 APK。分发包含该组件的 APK 前，需核对 GPLv3 与 MITNC-1.0 附加限制的兼容性、源码提供义务及实际使用的编解码器许可。

[Gradle Wrapper](https://github.com/gradle/gradle/tree/v8.11.1) 随仓库提供，适用 [Apache License 2.0](licenses/Gradle-Wrapper-Apache-2.0.txt)。

## 识别服务

- [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr/blob/c2e03f26442ab2e4b9e14c3919a85eede2f86d84/LICENSE) 采用 Apache License 2.0。Rust 构建使用 [Cargo.toml](server/Cargo.toml) 指定的 Git 提交。
- 模型下载脚本从 [TelegramMessenger/TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) 获取语音识别、语言检测和语音活动检测文件。模型文件未随本仓库分发。

## 本地翻译

- 英译中使用 [Helsinki-NLP/opus-mt-en-zh](https://huggingface.co/Helsinki-NLP/opus-mt-en-zh) 的 [sankity INT8 转换包](https://huggingface.co/sankity/opus-mt-en-zh-ct2-int8/tree/c0e4249e268c25d78771f0e9784665c7f03c94f3)。权重和分词文件由使用者单独下载，来源及授权声明见模型页。

- [M2M100 418M](https://huggingface.co/facebook/m2m100_418M) 的 [INT8 转换包](https://huggingface.co/mydubber-org/m2m100-418M-ct2-int8/tree/71ff251591f41fa743595db5577a144460d77296) 来自 mydubber-org。下载脚本同时获取该版本的 [LICENSE](https://huggingface.co/mydubber-org/m2m100-418M-ct2-int8/blob/71ff251591f41fa743595db5577a144460d77296/LICENSE)，仓库和服务镜像不附带权重。
- 本地推理使用 [CTranslate2](https://github.com/OpenNMT/CTranslate2)、[ct2rs-sys](https://github.com/jkawamoto/ctranslate2-rs)、[SentencePiece](https://github.com/google/sentencepiece) 及其 [Rust 绑定](https://crates.io/crates/sentencepiece)，中文字形转换使用 [opencc-fmmseg](https://crates.io/crates/opencc-fmmseg) 的内置词典。

更多依赖见 [Android 构建配置](android-tv/app/build.gradle.kts) 和 [Rust 依赖锁文件](server/Cargo.lock)。
