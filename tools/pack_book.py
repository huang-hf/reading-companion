#!/usr/bin/env python3
"""把书数据打成可分发的数据包（.json），顺手做结构校验。

用法：
    python3 tools/pack_book.py 源文件 输出文件 --version 2 [--patch 补丁.json]

补丁文件格式（可选，按 id / 人物对 合并，重复的覆盖）：
    {
      "relations": [ { "from": "...", "to": "...", "phases": [...], "note": "..." } ],
      "characters": [ { "id": "...", ... } ]
    }

校验项：id、version、章、阶段、人物、关系；关系两端必须有人；
同一个人物对不能重复；每个阶段至少要有一个人。
"""
import json
import sys
import argparse
from datetime import date
from pathlib import Path


def die(msg):
    print("校验失败：" + msg, file=sys.stderr)
    sys.exit(1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src")
    ap.add_argument("out")
    ap.add_argument("--version", type=int, required=True)
    ap.add_argument("--patch")
    ap.add_argument("--compress", action="store_true",
                    help="输出 SZR1: 开头的压缩文本，方便在手机上复制粘贴")
    ap.add_argument("--index", help="同时写一份更新清单 index.json")
    ap.add_argument("--notes", default="", help="写进清单的更新说明")
    ap.add_argument("--id", default=None)
    ap.add_argument("--date", default=date.today().isoformat())
    a = ap.parse_args()

    b = json.load(open(a.src, encoding="utf-8"))

    if a.patch:
        p = json.load(open(a.patch, encoding="utf-8"))
        if "characters" in p:
            by_id = {c["id"]: c for c in b["characters"]}
            for c in p["characters"]:
                by_id[c["id"]] = c
            b["characters"] = list(by_id.values())
        if "relations" in p:
            def key(r):
                return tuple(sorted((r["from"], r["to"])))
            by_key = {key(r): r for r in b["relations"]}
            for r in p["relations"]:
                by_key[key(r)] = r
            b["relations"] = list(by_key.values())

    b["id"] = a.id or b.get("id") or "weicheng"
    b["version"] = a.version
    b["updatedAt"] = a.date

    # ---- 校验
    for k in ("id", "version", "title", "chapters", "characters", "relations"):
        if k not in b:
            die(f"缺少字段 {k}")
    ids = [c["id"] for c in b["characters"]]
    if len(ids) != len(set(ids)):
        die("人物 id 有重复")
    stages = {s["index"] for s in b.get("stages", [])}
    for c in b["characters"]:
        if c.get("stage", 1) not in stages:
            die(f"人物 {c['id']} 的 stage 不在 stages 里")
        if not c.get("names"):
            die(f"人物 {c['id']} 没有名字")
    seen = set()
    for r in b["relations"]:
        if r["from"] not in ids or r["to"] not in ids:
            die(f"关系 {r['from']}-{r['to']} 指向不存在的人")
        key = tuple(sorted((r["from"], r["to"])))
        if key in seen:
            die(f"关系 {key} 重复")
        seen.add(key)
        if not r.get("phases"):
            die(f"关系 {key} 没有 phases")
        for ph in r["phases"]:
            if not ph.get("label"):
                die(f"关系 {key} 有空标签")
            if ph.get("kind") not in ("kin", "love", "friend", "bad", "harm", "neutral"):
                die(f"关系 {key} 的 kind 不认识：{ph.get('kind')}")
        if [p["at"] for p in r["phases"]] != sorted(p["at"] for p in r["phases"]):
            die(f"关系 {key} 的 phases 没有按章节排序")
    used = {c.get("stage", 1) for c in b["characters"]}
    empty = stages - used
    if empty:
        print(f"提醒：阶段 {sorted(empty)} 没有人", file=sys.stderr)

    if a.index:
        index = Path(a.index)
        manifest = json.loads(index.read_text(encoding='utf-8')) if index.exists() else {'books': []}
        books = manifest['books']
        positions = {item['id']: i for i, item in enumerate(books)}
        if len(positions) != len(books):
            die('更新清单中书籍 id 重复')
        pos = positions.get(b['id'])
        if pos is not None and books[pos]['version'] > a.version:
            die('发布版本不能低于清单中的版本')
        if any(item['id'] != b['id'] and item.get('file') == Path(a.out).name for item in books):
            die('输出文件名已被另一本书使用')

    with open(a.out, "w", encoding="utf-8") as f:
        if a.compress:
            import base64
            import zlib
            raw = json.dumps(b, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            f.write("SZR1:" + base64.b64encode(zlib.compress(raw, 9)).decode("ascii"))
        else:
            json.dump(b, f, ensure_ascii=False, indent=1)

    print(f"✓ {a.out}")
    print(f"  《{b['title']}》v{b['version']} · {b['updatedAt']}")
    print(f"  {len(b['chapters'])} 章 · {len(b['characters'])} 人 · {len(b['relations'])} 条关系")
    if a.compress:
        import os
        print(f"  压缩文本 {os.path.getsize(a.out)} 字节，可直接粘贴")

    if a.index:
        import hashlib
        import os
        raw = open(a.out, "rb").read()
        entry = {
            "id": b["id"],
            "version": b["version"],
            "file": os.path.basename(a.out),
            "sha256": hashlib.sha256(raw).hexdigest(),
            "bytes": len(raw),
            "updatedAt": b["updatedAt"],
            "notes": a.notes,
        }
        if pos is None:
            books.append(entry)
        else:
            books[pos] = entry
        tmp = index.with_suffix(index.suffix + '.tmp')
        tmp.write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + '\n', encoding='utf-8')
        tmp.replace(index)
        print(f"✓ {a.index}（sha256 {entry['sha256'][:12]}…）")


if __name__ == "__main__":
    main()
