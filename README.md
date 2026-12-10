# 读书伴侣 · Reading Companion

在微信读书里，点一下悬浮球，**看见这一页出现过的人物、他们之间的关系**，
并且关系会**跟着你读到的章节演进**（第 3 章「误认情敌」，第 5 章变成「挚友」，不会剧透后面）。

> 演示书目：钱钟书《围城》。**全书人物关系数据为仿写**，不含任何原文。
> 《围城》仍在版权期（至 2048），本项目严格遵守——只做人物/关系的结构化描述，不复制正文。

<p align="center">
  <img src="docs/images/graph-lanes.png" width="45%" alt="阶段泳道关系图">
  &nbsp;&nbsp;
  <img src="docs/images/relation-card.png" width="45%" alt="点关系标签弹出关系卡">
</p>

---

## 它是什么

一个**阅读辅助悬浮窗**。落到阅读页上以后：

1. 点悬浮球 → 截当前这一屏（本地 OCR，**不联网、不上传**）
2. 认出这一页出现的人名 → 在文字上高亮
3. 点人名 → 人物卡（身份、到这一章为止的处境、关系清单）
4. 点关系标签 → **关系卡**：谁 ── 谁 + 一句话说明；端点即使在屏幕外也能一眼看清

关系图用**阶段泳道**组织：把全书分成六个阶段（归国船上 / 家乡·岳家 / 上海·苏家 /
赴三闾大学 / 三闾大学 / 婚后·上海），人物按关系条数排序，跨阶段的长线默认压暗，
点标签才点亮。

## 核心设计取舍

| 决定 | 为什么 |
|---|---|
| **数据与展示分离** | 制书阶段生成 JSON，客户端零 API key、无编辑入口，按章节渐进披露 |
| **不让用户配置 key** | 人物关系数据预先做好；能粘贴数据包、能联网更新，但不需要懂 token |
| **不支持编辑关系** | 「关系是非常复杂的事情，不能让用户做。」 |
| **跨阶段标签也画、可点** | 否则「端点在屏外」的那条关系根本点不到——这正是最需要点的 |
| **点标签不新增常驻 UI** | 只给已有标签加一个点击行为；其余标签压暗保留，可以换着点 |
| **相机拉不进就不硬缩** | 缩到「最小可读 0.62」还框不下两端时，相机原地不动，靠关系卡 + 边缘小签兜底 |

## 技术栈

- **Android**（minSdk 30 / targetSdk 35），`AccessibilityService.takeScreenshot()`
  + `TYPE_ACCESSIBILITY_OVERLAY` 悬浮窗
- **ML Kit bundled 中文 OCR**：模型直接打进 APK，国内无 GMS 也能用
- 章节识别降级阶梯：`第X章` 精确 → 前 6 行裸数字行 → 沿用上次；**始终朝「少显示」降级**
- 关系图为自绘 `View`：双指缩放（0.5×–3×）、平移、点标签聚焦（`ValueAnimator` 相机缓动）

## 目录

```
android/     安卓工程（App 主体）
data/        书数据更新包（含格式说明）
preview/     浏览器里的设计稿与预览页（无需 Android 也能看）
tools/       制书 / 打包脚本
docs/        产品规格（含每一次取舍的记录，第八节是关系图设计）
```

## 跑起来

### 装 APK

从 [Releases](../../releases) 下载，或自己编（见下）。

### 自己编译

```bash
cd android
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # 或你的 JDK 17/21
export ANDROID_HOME=$HOME/android-sdk
gradle assembleDebug                                # 用系统装的 gradle，或用 Android Studio
# 产物：android/app/build/outputs/apk/debug/app-debug.apk
```

也可以用 Android Studio 直接打开 `android/` 目录。

### 看设计稿 / 预览（不用装 App）

```bash
cd preview && python3 -m http.server 8777
# 浏览器打开 http://localhost:8777/index.html          —— 交互设计稿
#              http://localhost:8777/graph-designs.html —— 四套关系图方案对比
#              http://localhost:8777/graph-focus.html   —— 点标签聚焦的三种做法
```

## 数据格式

一本书 = 一章表 + 人物 + 关系（关系带 `phases`，按章节演进）：

```json
{
  "id": "weicheng", "version": 2, "title": "围城", "author": "钱钟书",
  "chapters": [{ "index": 1, "title": "第一章" }],
  "stages":   [{ "index": 1, "title": "归国船上", "sub": "" }],
  "characters": [{
    "id": "fang", "names": ["方鸿渐"], "short": "鸿渐",
    "revealAt": 1, "stage": 1, "role": "留学生",
    "summary": "…", "byChapter": [{ "at": 1, "text": "…" }]
  }],
  "relations": [{
    "from": "fang", "to": "sun",
    "phases": [
      { "at": 5, "label": "同行", "type": "同事", "kind": "neutral" },
      { "at": 8, "label": "夫妻", "type": "夫妻", "kind": "love" }
    ],
    "note": "…"
  }]
}
```

制书与压缩：

```bash
python3 tools/pack_book.py android/app/src/main/assets/weicheng.json \
        data/weicheng-v3.json --version 3 --compress
```

脚本会校验：人物 id 不重复、关系两端有人、同一对关系不重复、每条关系都有 `phases`
且按章节排序、每个 stage 都有人。

## 已知边界

- 全屏悬浮层会挡住底层 App 的滚动，**点空白处关闭**（已知限制）
- 章节识别在微信读书只显示「八」这类情况时靠降级规则，偶尔需要手动选章节
- 更新源无签名：**能往源里推东西的人就能改所有用户看到的关系**，正式版应加签名
- 只内置了《围城》；换书需要另做一份数据

## 路线图

- [ ] 更新包签名校验
- [ ] 「同名关系一次性圈出」（点「夫妻」点亮全部夫妻对）
- [ ] 关系卡里显示 `note` 之外的类型细分
- [ ] 更多书目

## 免责

非官方项目，与微信读书 / 腾讯无关。仅做本地 OCR 与本地数据展示；
除「检查更新」外不发起网络请求。数据为人工仿写整理，仅供参考。

## License

[MIT](LICENSE)
