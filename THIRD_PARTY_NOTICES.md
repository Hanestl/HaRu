# 第三方依赖许可摘要

以下为本项目当前直接使用的 Dart/Flutter 依赖（不含 Flutter SDK 自带包与仅开发期使用的包）。完整许可证文本可在 App 的“关于 → 开源许可”中查看，也可在对应包源码的 `LICENSE` 文件中核对。传递依赖同样会由 Flutter 许可证注册表展示。

| 包 | 版本 | 许可证 |
| --- | ---: | --- |
| google_mlkit_language_id | 1.0.0 | MIT |
| cupertino_icons | 2.0.0 | MIT |
| flutter_riverpod | 3.4.3 | MIT |
| flutter_staggered_grid_view | 0.7.0 | MIT |
| go_router | 18.1.3 | BSD-3-Clause |
| background_downloader | 9.6.6 | BSD-3-Clause |
| dio | 5.11.1 | MIT |
| crypto | 3.0.8 | BSD-3-Clause |
| cookie_jar | 4.0.9 | MIT |
| dio_cookie_manager | 3.5.0 | MIT |
| drift | 2.35.3 | MIT |
| drift_flutter | 0.3.1 | MIT |
| sqlite3 | 3.9.0 | MIT |
| html | 0.15.7 | BSD-3-Clause |
| cached_network_image | 4.0.6 | MIT |
| better_player | 1.33.0 | Apache-2.0 |
| video_player | 2.14.1 | BSD-3-Clause |
| flutter_secure_storage | 11.2.0 | BSD-3-Clause |
| shared_preferences | 2.5.6 | BSD-3-Clause |
| package_info_plus | 10.2.2 | BSD-3-Clause |
| device_info_plus | 13.3.0 | BSD-3-Clause |
| url_launcher | 6.3.3 | BSD-3-Clause |
| connectivity_plus | 7.3.2 | BSD-3-Clause |
| flutter_cache_manager | 3.5.0 | MIT |
| share_plus | 13.3.1 | BSD-3-Clause |
| file_selector | 1.1.0 | BSD-3-Clause |
| path_provider | 2.1.6 | BSD-3-Clause |
| wakelock_plus | 1.8.2 | BSD-3-Clause |
| webview_flutter | 4.14.1 | BSD-3-Clause |
| native_dio_adapter | 1.8.0 | Apache-2.0 |
| material_ui | 1.10.0 | BSD-3-Clause |
| cupertino_ui | 1.1.6 | BSD-3-Clause |
| intl | 0.20.3 | BSD-3-Clause |

本摘要不替代各依赖的完整许可证条款。更新依赖后必须同步更新此表，并重新检查 App 内许可证页。

播放器使用上游官方的 `better_player`（Apache-2.0），不再维护仓库内的本地修改版；原先为规避 ExoPlayer 释放竞态而做的三个补丁已随迁移移除，播放器生命周期守卫改由应用侧 `playerValue` + `addVideoListener` 承担。

## 中文标签词表

`assets/translations/rule34video_tags_zh.json` 由 `sanfangx/Flule34` 仓库提交
`65a05094f4d86c8021c66d06717133e9994b7478` 中的 CSV 清洗生成。源仓库沿用
Flule34 的 MIT 许可证与 Hanestl 版权声明。生成过程和质量统计见
`docs/translation_catalog.md`。

## Hanime1 搜索筛选选项

`tool/data/hanime_search_options/*.json` 与生成的
`lib/core/api/hanime1_search_options.g.dart` 搬运自
`daisukiKaffuChino/Han1meViewer`（Apache-2.0）的
`app/src/main/assets/search_options/` 数据：`genre.json`、`sort_option.json`、
`duration.json`、`release_date.json`、`brands.json`、`tags.json`。
`search_key` 与多语言显示名原样保留（仅 `sort_option.json` 的 `zh-rCN`
两处繁体错字已顺手修正）。分组显示名中的日文文案由本项目补充。
