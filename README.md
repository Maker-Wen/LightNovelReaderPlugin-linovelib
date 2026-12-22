# LightNovelReaderPlugin-linovelib

面向 [LightNovelReader](https://github.com/dmzz-yyhyy/LightNovelReader) API 3 的 Linovelib 数据源插件，使用 `https://www.bilinovel.net` 简体入口。繁体显示由阅读器的“简繁转换”设置提供。

[![License](https://img.shields.io/badge/license-Apache--2.0-green)](LICENSE)
[![LightNovelReader](https://img.shields.io/badge/LightNovelReader-plugin-blue)](https://github.com/dmzz-yyhyy/LightNovelReader)
[![Plugin API](https://img.shields.io/badge/Plugin%20API-3-orange)](#兼容性)
[![Android](https://img.shields.io/badge/Android-7%2B-3DDC84?logo=android&logoColor=white)](#兼容性)
[![Release](https://img.shields.io/github/v/release/Maker-Wen/LightNovelReaderPlugin-linovelib?include_prereleases&label=release)](https://github.com/Maker-Wen/LightNovelReaderPlugin-linovelib/releases)
[![Downloads](https://img.shields.io/github/downloads/Maker-Wen/LightNovelReaderPlugin-linovelib/total?label=downloads)](https://github.com/Maker-Wen/LightNovelReaderPlugin-linovelib/releases)

## 功能

- 推荐、排行、文库三个栏目，沿用宿主默认布局及实际书单的更多入口。
- 推荐仅展示勇者新推、新书抢鲜、人气完本，保留各组来源的完整书目和顺序；排行保留网站原始顺序及完整书目，含完本榜；文库保留最多 12 本预览。
- 文库展开页依次提供地区、出版社、主题、排序、动画、字数和状态七项单选筛选；地区保留“不限”及四类轻小说，不提供轻改漫画选项；出版社在首屏靠前展示，提供 13 项及“不限”，可与其他条件组合，切换条件后从第一页重新加载。
- 支持关键词、作品 ID 和书籍链接搜索。关键词搜索按网页的下一页链接逐页追加结果，后续页失败时保留已找到的书。搜索结果和展开书单显示网页摘要，进入书籍后再加载完整详情。作品 ID 和书籍链接直接打开书籍。
- 原站要求验证时，按图输入 4 位字母或数字，点“验证并搜索”即可接着查原来的关键词。看不清可以换图。通过后，同一插件实例在原站允许的 30 分钟内复用验证，换词和翻页都有效。若原站提前要求重验，或阅读器进程重启，可能需要再次输入。
- 等待验证码时可以切到桌面，回到阅读器后继续验证。刚启用插件时，如果看到切回桌面的提示，按提示离开再回来一次即可，无需重新搜索。
- 完整章节、文内插图、离线缓存和 EPUB 导出。
- 作者和作品标签可进入关联书单；没有已知链接时回退到关键词搜索。
- 当前代码支持一次性本地迁入上游 TW 数据，详见 [迁入规则](docs/tw-data-migration.md)。

## 兼容性

| 项目 | 约定 |
| --- | --- |
| 宿主 | LightNovelReader API 3；编译契约为 `api:0.3`，API 4 适配另行处理 |
| 系统 | Android 7 / API 24 及以上 |
| 插件包名 | `io.nightfish.lightnovelreader.plugin.linovelib` |
| 数据源 ID | `"linovelib".hashCode()`，即 `-1488977864` |
| 升级身份 | 沿用本项目 `2.0.0` 的包名、源 ID、章节编号和图片目录；覆盖升级还要求签名一致 |

本项目与上游 Linovelib TW 使用相同包名，不能同时安装。TW 的源 ID 为 `282781674`，与本项目不同；其本地数据按 [TW 数据迁入](docs/tw-data-migration.md) 处理。

仓库代码的版本字段见 [构建配置](plugin/build.gradle.kts)，已发布版本以 [Releases](https://github.com/Maker-Wen/LightNovelReaderPlugin-linovelib/releases) 为准。分支中的改动不代表已包含在发行包中。

## 下载与安装

1. 从 [Releases](https://github.com/Maker-Wen/LightNovelReaderPlugin-linovelib/releases) 下载 `*.apk.lnrp`。
2. 使用支持 API 3 的 LightNovelReader 打开该文件。
3. 在“扩展插件”中启用 `Linovelib`。
4. 在数据源中选择 `Linovelib`。
5. 如需繁体显示，在阅读设置中开启“简繁转换”。

从本项目 `2.0.0` 升级时直接导入同签名的新包，不要先卸载。覆盖安装后，请确认插件已重新启用，再彻底退出并重开阅读器。官方阅读器 1.2.4 在同一进程中可能继续使用旧版搜索逻辑。自行构建见 [开发与验证](docs/development.md)。搜索词和站点返回内容均保持原文，插件不做繁简转换。

## 已知限制

| 场景 | 已知表现与证据范围 |
| --- | --- |
| 主题筛选 | 61 个主题选项超出不可滚动弹窗，部分选项和确认操作不可达；地区等较短选项可用 |
| 空结果展示 | 官方 `1.2.4 / 10204004` 在有效空列表返回后仍显示加载条；已确认插件发出 `Empty`、`End` 并结束请求，本轮保留该宿主行为 |
| 详情页出版社关联入口 | 保留 `publishingHouse` 字段，未额外生成出版社标签；官方 `1.2.3c` 的原生出版社回调为空，2026-10-18 模拟器确认点击仍停留在详情，本轮按要求保持现状 |

## 致谢

- [LightNovelReader](https://github.com/dmzz-yyhyy/LightNovelReader)
- [j955229/LightNovelReaderPlugin-linovelib](https://github.com/j955229/LightNovelReaderPlugin-linovelib)

## License

Apache License 2.0，详见 [LICENSE](LICENSE)。
