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

直播内核通过 Maven 引入，原生库不随源码提交：

- [IJKPlayer Android](https://github.com/jdpxiaoming/ijkrtspdemo)：`io.github.jdpxiaoming:ijkplayer-{java,arm64,armv7a}:0.0.26`，发布元数据声明 LGPL-2.1。
- [libmpv-android](https://github.com/jarnedemeulemeester/libmpv-android)：仅随 `-PwithMpv=true` 构建引入 `dev.jdtech.mpv:libmpv:0.5.1`。该版本封装层的发布元数据声明 MIT。打包的原生 mpv、FFmpeg 及其他编解码组件须分别核对许可。

[Gradle Wrapper](https://github.com/gradle/gradle/tree/v8.11.1) 随仓库提供，适用 [Apache License 2.0](android-tv/licenses/Gradle-Wrapper-Apache-2.0.txt)。

更多依赖见 [Android 构建配置](android-tv/app/build.gradle.kts)。
