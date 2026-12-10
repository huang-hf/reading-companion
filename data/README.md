# 数据发布目录

这个目录里的东西是给 App 的「检查更新」用的，**只放数据，不放代码**。

```
data/
  index.json              # 清单：最新是第几版、文件叫什么、sha256 是多少
  weicheng-v2.szr.txt     # 数据本体（SZR1: 压缩文本；也可以是 .json）
```

## 一、生成

```bash
python3 tools/pack_book.py android/app/src/main/assets/weicheng.json \
    data/weicheng-v2.szr.txt --version 2 \
    --patch tools/patch-v2.json \
    --compress \
    --index data/index.json \
    --notes "补充三闾大学 3 条关系"
```

`index.json` 里的 `sha256` 和 `bytes` 由脚本自动算，别手改。

## 二、发到 GitHub

```bash
git init
git add data tools android
git commit -m "init"
git branch -M main
git remote add origin git@github.com:<你的账号>/<仓库名>.git
git push -u origin main
```

推完把 `android/app/src/main/java/com/charoverlay/demo/UpdateChecker.kt` 里的

```kotlin
private const val REPO = "OWNER/REPO"
```

改成 `<你的账号>/<仓库名>`，然后重新出包。

App 会并行试这几个地址，谁先回谁算数：

| 源 | 地址 |
|---|---|
| jsDelivr | `https://cdn.jsdelivr.net/gh/<REPO>@main/data` |
| GitHub | `https://raw.githubusercontent.com/<REPO>/main/data` |

> GitHub 那个在国内大概率不通，所以 jsDelivr 排前面。jsDelivr 有 12 小时缓存，
> 更新完想立刻生效可以访问 `https://purge.jsdelivr.net/gh/<REPO>@main/data/index.json` 刷一下。

## 三、加第三方对象存储（推荐）

jsDelivr 是别人的服务，长久了不靠谱。自己开一个公共读的桶最稳：

- 阿里云 OSS / 腾讯云 COS / 七牛云都行，一个 9KB 的文件，一个月几分钱
- 权限设「公共读」，把 `data/` 里的两个文件传上去
- 默认域名就能用，不用备案（绑自有域名才要）

然后把 `UpdateChecker.kt` 里填上：

```kotlin
private const val OSS_BASE = "https://<bucket>.<region>.aliyuncs.com/data"
```

它排在 jsDelivr 前面。发布新版本时，两个地方都传，谁先回都行。

## 四、注意

- 清单里 **不要写死 `main` 分支的最新内容**：文件名带版本号（`weicheng-v3.szr.txt`），
  这样 CDN 缓存不会把旧文件当成新文件。
- 数据没有签名，能往这个桶/仓库推东西的人就能改所有用户看到的关系。
  要么锁权限，要么以后加签名校验。
- 版本号只能往上走。App 只接受 `version > 当前版本` 的包。
