# 数据发布目录

这个目录里的东西是给 App 的「检查更新」用的，**只放数据，不放代码**。

```
data/
  index.json              # 清单：最新是第几版、文件叫什么、sha256 是多少
  weicheng-v3.szr.txt     # 数据本体（SZR1: 压缩文本；也可以是 .json）
  zhigeniao-v1.szr.txt
```

## 一、生成

```bash
python3 tools/pack_book.py android/app/src/main/assets/books/zhigeniao.json \
    data/zhigeniao-v1.szr.txt --version 1 --date 2026-12-14 \
    --compress \
    --index data/index.json \
    --notes "首次发布，含 31 章、30 位人物和 48 条关系"
```

脚本按书籍 `id` 新增或替换清单记录，保留其他书，自动计算 `sha256` 和 `bytes`。发布下一版时递增版本号并使用新文件名。

## 二、发到 GitHub

把清单和新文件一起提交到 `huang-hf/reading-companion` 的 `main` 分支。App 并行检查以下两个源，在等待时间内选择当前书的最高版本。

| 源 | 地址 |
|---|---|
| jsDelivr | `https://cdn.jsdelivr.net/gh/huang-hf/reading-companion@main/data` |
| GitHub Raw | `https://raw.githubusercontent.com/huang-hf/reading-companion/main/data` |

发布后核对两处 `index.json` 的版本和数据包校验值。如果 jsDelivr 还在返回旧清单，可请求刷新 `https://purge.jsdelivr.net/gh/huang-hf/reading-companion@main/data/index.json`，然后再次核对。

## 三、注意

- 清单里 **不要写死 `main` 分支的最新内容**：文件名带版本号（`weicheng-v3.szr.txt`），
  这样 CDN 缓存不会把旧文件当成新文件。
- 数据没有签名，能往仓库推东西的人就能改所有用户看到的关系。
  要么锁权限，要么以后加签名校验。
- 版本号只能往上走。App 只接受 `version > 当前版本` 的包。
