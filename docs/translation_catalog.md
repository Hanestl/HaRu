# Rule34Video 中文标签词表报告

以下统计来自原始导入。当前维护工具为 [Python 生成器](../tool/build_translation_catalog.py)，仅使用标准库。

在仓库根目录执行 `python tool/build_translation_catalog.py`，离线检查随应用发布的 JSON。要复现旧版导入，请从下方固定提交获取 `assets/tags/rule34video_tags_zh.csv` 原始字节，不转换换行符。

```powershell
python tool/build_translation_catalog.py --input source.csv
python tool/build_translation_catalog.py --input source.csv --output candidate.json
```

第一条命令校验 CSV 摘要，复现初始导入并统计当前词表相对初始版本的增删和修订。第二条仅生成初始版本的候选文件，不覆盖现有文件。不要用初始版本直接替换随应用发布的词表。

## 当前发布词表

当前 JSON 有 8,090 条，包含初始导入后的修订。离线检查验证条数、键归一化、排序、重复键和空译文。两条不含汉字的既有译文按键值对摘要精确放行。更新词表时须复核这些约束、数据来源和许可。参见[人工复核报告](manual_translation_review.md)和[翻译候选审计报告](deepseek_translation_review.md)。

## 来源

- 仓库：`sanfangx/Flule34`
- 提交：`65a05094f4d86c8021c66d06717133e9994b7478`
- 原始 CSV SHA-256：`fbea8c77f3074184d8a4d20e079deb7157f9f186c43d22c9a376cdcd0dd14315`
- 原始格式：`ID,Name,ChineseName,VideoCount`

## 初始导入清洗结果

| 指标 | 数量 |
| --- | ---: |
| 原始数据行 | 10696 |
| 最终唯一词条 | 7599 |
| 删除空值行 | 0 |
| 删除中英文相同行 | 1363 |
| 删除不含中文字符的译文 | 24 |
| 删除重复行 | 1710 |
| 英文键发生归一化的行 | 161 |
| 译文保留完整英文原文 | 29 |

## 初始 CSV 清洗规则

- 英文键转为小写；
- 下划线转换为空格；
- 连续空白折叠为单个空格；
- 译文必须包含至少一个中日韩统一表意文字；
- 同一英文键和相同译文只保留一条；
- 同一英文键若出现不同译文，生成过程直接失败，禁止静默覆盖；
- 输出按英文键排序，保证结果稳定。
