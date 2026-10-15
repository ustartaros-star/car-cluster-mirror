#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把 adb 抓回来的日志从 UTF-8 转成 GBK（就地覆盖）。

为什么需要：Android 的 logcat 是 UTF-8，而 Windows 批处理控制台默认 936(GBK)。
直接 type / findstr 一个 UTF-8 的中文日志，中文全是乱码，用中文关键词
findstr 也永远匹配不到。转成 GBK 后：记事本能正常显示，findstr 也能匹配中文。

用法：python logconv.py <文件> [<文件> ...]
     目录也可以，会处理目录下所有 .txt/.log
"""
import os
import sys


def convert(path: str) -> str:
    try:
        with open(path, "rb") as f:
            raw = f.read()
    except OSError as e:
        return f"读取失败: {e}"
    if not raw:
        return "空文件，跳过"

    # 已经有 BOM 就当 UTF-8；否则尝试严格 UTF-8 解码，失败说明已经是 GBK 或二进制
    body = raw
    had_bom = False
    if raw.startswith(b"\xef\xbb\xbf"):
        body = raw[3:]
        had_bom = True
    try:
        text = body.decode("utf-8")
    except UnicodeDecodeError:
        return "已经是 GBK/非 UTF-8，跳过"

    text = text.replace("\r\n", "\n").replace("\r", "\n")
    text = text.replace("\n", "\r\n")
    out = text.encode("gbk", errors="replace")
    with open(path, "wb") as f:
        f.write(out)
    return f"UTF-8{' (BOM)' if had_bom else ''} -> GBK, {len(raw)} -> {len(out)} 字节"


def iter_files(target: str):
    if os.path.isdir(target):
        for name in sorted(os.listdir(target)):
            if name.lower().endswith((".txt", ".log")):
                yield os.path.join(target, name)
    else:
        yield target


def main():
    if len(sys.argv) < 2:
        print("用法: python logconv.py <文件或目录> ...")
        return 1
    rc = 0
    for t in sys.argv[1:]:
        for p in iter_files(t):
            print(f"  {os.path.basename(p):<34} {convert(p)}")
    return rc


if __name__ == "__main__":
    sys.exit(main())
