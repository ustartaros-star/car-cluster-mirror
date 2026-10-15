#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把 .bat 统一成 cmd 能正确解析的格式：GBK(cp936) 编码 + CRLF 行尾。

为什么需要它（真实踩过的坑）：
  1) 行尾必须是 CRLF —— 纯 LF 的 .bat 会被 cmd 报「命令语法不正确」。
  2) 编码必须是 GBK —— 若用 UTF-8(无 BOM) 且脚本里有 chcp 936，
     cmd 重读批处理时会按当前代码页解码多字节字符，把 rem/echo 行
     从字符中间截断，报出 '底去掉' is not recognized 之类的怪错。
  3) GBK 不支持的符号（✅❌⚠★✔≥ 等）会被替换成 ASCII 等价物，
     否则转换会抛 UnicodeEncodeError。

用法：
  python to_gbk_bat.py <文件或目录> [<文件或目录> ...]
  不带参数时默认处理本文件所在目录下所有 .bat
"""
import os
import sys

# GBK 覆盖不了的符号 -> ASCII 等价物（批处理里本来就是给控制台看的）
REPLACEMENTS = {
    "✅": "[OK]",
    "❌": "[X]",
    "⚠": "[!]",
    "⚠️": "[!]",
    "★": "*",
    "☆": "*",
    "✔": "[v]",
    "✓": "[v]",
    "✗": "[x]",
    "≥": ">=",
    "≤": "<=",
    "→": "->",
    "←": "<-",
    "•": "-",
    "—": "--",
    "…": "...",
    "“": '"',
    "”": '"',
    "‘": "'",
    "’": "'",
}


def sanitize(text: str) -> str:
    for bad, good in REPLACEMENTS.items():
        text = text.replace(bad, good)
    return text


def convert(path: str) -> tuple:
    with open(path, "rb") as f:
        raw = f.read()

    # 先判断源编码：能按 UTF-8 解出来就当 UTF-8，否则当 GBK
    try:
        text = raw.decode("utf-8-sig")
        src = "utf-8"
    except UnicodeDecodeError:
        text = raw.decode("gbk", errors="replace")
        src = "gbk"

    text = sanitize(text)

    # 统一行尾：先把 CRLF/CR 都归一成 LF，再全部换成 CRLF
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = text.replace("\n", "\r\n")

    out = text.encode("gbk", errors="replace")

    changed = (out != raw)
    if changed:
        with open(path, "wb") as f:
            f.write(out)
    return src, len(raw), len(out), changed


def iter_bat(target: str):
    if os.path.isdir(target):
        for name in sorted(os.listdir(target)):
            if name.lower().endswith(".bat"):
                yield os.path.join(target, name)
    else:
        yield target


def main():
    targets = sys.argv[1:]
    if not targets:
        targets = [os.path.dirname(os.path.abspath(__file__))]

    for t in targets:
        for path in iter_bat(t):
            src, before, after, changed = convert(path)
            flag = "改写" if changed else "已是 GBK"
            print(f"{flag:>6}  {os.path.basename(path):<24} src={src:<6} {before} -> {after} bytes")


if __name__ == "__main__":
    main()
