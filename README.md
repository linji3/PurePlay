# PurePlay

An ultra-minimalist, ad-free, zero-network-permission Android local video player built with Kotlin & AndroidX Media3 (ExoPlayer).

一款极简、无广告、无联网权限的安卓本地视频播放器，基于 Kotlin 与 AndroidX Media3 (ExoPlayer) 构建，专为替代臃肿、广告繁多的手机自带播放器而打造。

---

## Download / 下载安装

Go to [Releases](../../releases) to download the latest `PurePlay-v1.3.0.apk` (Android 8.0+).

前往 [Releases](../../releases) 页面下载最新版 `PurePlay-v1.3.0.apk`（支持 Android 8.0 及以上系统）。

---

## Features / 核心特性

- **Zero Ads & Zero Network Permission / 零广告、零联网权限**
  No `INTERNET` permission in `AndroidManifest.xml` — 100% offline, no ads, no tracking, no background bloat.
  `AndroidManifest.xml` 中未申请 `INTERNET` 权限，无法联网，纯本地离线运行，无广告、无推送。

- **Broad Format Support / 主流音视频格式支持**
  Powered by Media3 (ExoPlayer) with hardware/software decoder fallback. Supports MP4, MKV, WebM, MOV and more (FLV/AVI/TS depend on the device's system decoders), plus MP3, FLAC, AAC, WAV, OGG, M4A, Opus and AMR audio.
  基于 Media3 (ExoPlayer) 并启用硬/软解回退，支持 MP4、MKV、WebM、MOV 等主流视频格式（FLV、AVI、TS 等取决于设备系统解码器），以及 MP3、FLAC、AAC、WAV、OGG、M4A、Opus、AMR 等音频格式。

- **Background Audio, Album Art & Lyrics / 后台听歌、专辑封面与歌词**
  Built with `MediaSessionService` for background playback, audio focus handling and lock-screen/notification controls. Shows embedded album art, supports offline `.lrc` lyrics (UTF-8/UTF-16/GB18030, enhanced LRC tags, tap-to-seek, ±0.5s offset adjustment), playlist rename, and sequential / repeat-one / shuffle modes.
  基于 `MediaSessionService` 支持后台持续播放、音频焦点与锁屏/通知栏播控；支持读取内嵌专辑封面、离线 `.lrc` 歌词（UTF-8/UTF-16/GB18030、增强型 LRC 标签、点击歌词跳转、±0.5 秒偏移微调）、歌单重命名及顺序 / 单曲 / 随机播放模式。

- **Butter-Smooth Pinch-to-Zoom & Pan / 丝滑双指缩放与拖动**
  Rendered on `TextureView` for 60/120fps fluid `0.75x ~ 6.0x` pinch-to-zoom around the focal point, single/two-finger pan, elastic snap-back below `1.0x`, and one-tap reset.
  采用 `TextureView` 渲染，支持 `0.75x ~ 6.0x` 跟手双指自由缩放与拖动、小于 `1.0x` 松手自动回弹、顶部一键重置缩放。

- **Practical Playback Tools / 实用播放辅助**
  Playback speed (`0.5x ~ 2.0x`), aspect ratio toggle (`适应 Fit / 填充 Crop / 拉伸 Fill`), screen orientation cycle (auto / portrait / landscape), picture-in-picture, touch lock (blocks back key too), clear playback error dialog, audio focus handling, and automatic playback position memory.
  支持倍速调节（`0.5x ~ 2.0x`）、画面比例切换（适应 / 填充 / 拉伸）、屏幕方向循环切换（自动 / 竖屏 / 横屏）、画中画、锁屏防误触（同时拦截返回键）、播放失败提示与重试、音频焦点处理、自动记忆上次播放进度。

- **Modern Permissions & Reliability / 现代权限与稳定性**
  Android 13+ granular media permissions, Android 14 partial photo/video access, rationale and "open settings" flow; atomic playlist storage with legacy migration; automatic skip on unplayable audio; accessible controls and Chinese/English UI strings.
  适配 Android 13+ 细分媒体权限与 Android 14 部分照片/视频访问，提供权限说明与跳转设置；歌单采用原子写入并兼容迁移旧数据；无法播放的音频自动跳过；完善无障碍描述与中英文界面。

- **System Integration / 无缝系统调用**
  Open videos directly from the app or via **"Open with PurePlay"** from your phone's File Manager or Gallery.
  支持桌面打开选片或扫描本地视频，也支持在系统文件管理 / 相册中点击视频「用其他应用打开 → PurePlay」直接播放。

---

## Gesture Controls / 手势操作指南

| Gesture / 手势 | Action (EN) | 功能说明 (中文) |
| --- | --- | --- |
| **Pinch (2 fingers)** | Free zoom (`0.75x ~ 6.0x`) & pan | 双指自由放大 / 缩小画面并拖动 |
| **Double-tap Left** | Rewind 10s (stackable on repeated taps) | 双击左侧倒退 10 秒（连续双击可累加） |
| **Double-tap Right** | Fast-forward 10s (stackable on repeated taps) | 双击右侧快进 10 秒（连续双击可累加） |
| **Double-tap Center** | Play / Pause | 双击屏幕中央播放 / 暂停 |
| **Single-tap** | Show / Hide controls | 单击屏幕显示 / 隐藏控制栏 |
| **Long-press** | Hold for `2.0x` speed, release to restore | 长按屏幕 2.0x 倍速播放，松手恢复 |
| **Horizontal Swipe** | Scrub / Seek preview | 左右滑动调节播放进度 |
| **Vertical Swipe (Left / Right)** | Screen Brightness / Media Volume | 上下滑动（左半屏调亮度 / 右半屏调音量） |

---

## Build from Source / 源码构建

Requirements / 环境要求：JDK 17, Android SDK 34, Gradle 8.7+

```bash
gradle assembleDebug
```

The output APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

编译完成后安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。

---

## License / 开源协议

[MIT License](LICENSE)
