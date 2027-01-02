#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
gen_tv_source.py — 为 NAS 视频目录生成 Aura / TVBox 静态 MacCMS JSON 源

功能：
  1. 扫描指定目录，将每个子目录整理为一个专辑（支持扁平专辑模式 & 分类/专辑两级模式）
  2. 自然排序（支持数字、1-50集、第X讲、中文数字等），自动清洗集数标题与特殊符号 (# / $)
  3. 自动调用 NAS 上的 ffmpeg 截取每部专辑首集 20s 处画面并缩放为 300px 宽作为封面
  4. 可选开启 --faststart，自动检测 MP4 的 moov 位置并用 ffmpeg 无损前置（已前置则跳过）

示例（在 NAS 上执行）：
  python3 gen_tv_source.py \
      --dir "/volume1/workspace/videos/鸡娃" \
      --base-url "https://debugly.synology.me:8899/public/videos/鸡娃" \
      --name "鸡娃视频库" \
      --faststart
"""

import argparse
import glob
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import urllib.parse

VIDEO_EXTS = (".mp4", ".mkv", ".avi", ".mov", ".flv", ".m3u8", ".ts", ".webm", ".wmv", ".m4v")
IGNORED_DIR_NAMES = {"@eaDir", "#recycle", "__pycache__", ".git", ".Trash", "Trash"}
IGNORED_DIR_SUFFIXES = ("_covers",)

CN_NUM_MAP = {
    "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
    "五": 5, "六": 6, "七": 7, "八": 8, "九": 9,
}


def cn_to_int(text):
    """将简单中文数字（一 ~ 九十九）转换为整数，便于自然排序。"""
    if not text:
        return None
    if text == "十":
        return 10
    if "十" in text:
        parts = text.split("十", 1)
        tens = CN_NUM_MAP.get(parts[0], 1) if parts[0] else 1
        ones = CN_NUM_MAP.get(parts[1], 0) if parts[1] else 0
        return tens * 10 + ones
    if len(text) == 1 and text in CN_NUM_MAP:
        return CN_NUM_MAP[text]
    return None


def natural_key(s):
    """自然排序键：支持阿拉伯数字、区间(-1-50集)、第N讲以及（一）~（九十九）。"""
    # 优先识别类似 -1-50集 的区间起始号
    m_range = re.search(r"-(\d+)-(\d+)集", s)
    if m_range:
        return (0, int(m_range.group(1)), int(m_range.group(2)), s.lower())

    # 识别 第N讲 / 第N集 / 第N季
    m_lec = re.search(r"第(\d+)[讲集季回章课]", s)
    if m_lec:
        return (1, int(m_lec.group(1)), s.lower())

    # 将括号内中文数字如（一）（十二）替换为数字方便排序
    def _rep_cn(match):
        val = cn_to_int(match.group(1))
        return f"{val:05d}" if val is not None else match.group(0)

    normalized = re.sub(r"[（(]([零〇一二两三四五六七八九十]+)[）)]", _rep_cn, s)
    parts = [int(p) if p.isdigit() else p.lower() for p in re.split(r"(\d+)", normalized)]
    return (2, parts)


def is_ignored_dir(name, cover_dir_name):
    if not name or name.startswith("."):
        return True
    if name in IGNORED_DIR_NAMES or name == cover_dir_name:
        return True
    for suf in IGNORED_DIR_SUFFIXES:
        if name.endswith(suf):
            return True
    return False


def is_video_file(name):
    return not name.startswith(".") and name.lower().endswith(VIDEO_EXTS)


def clean_episode_title(filename):
    """去掉扩展名、常见 B 站后缀，并转义 TVBox 分隔符 # 和 $。"""
    title = re.sub(r"\.[^.]+$", "", filename).strip()
    title = re.sub(r"\s*\(Av\d+,P\d+\)\s*$", "", title).strip()
    title = title.replace("#", "＃").replace("$", "＄")
    return title or "未命名视频"


def clean_line_name(dirname):
    """美化子目录作为线路名，例如 '精选英美原版绘本视频（一）-1-50集' -> '1-50集'。"""
    m = re.search(r"-(\d+-\d+集)$", dirname)
    if m:
        return m.group(1)
    return dirname.replace("#", "＃").replace("$", "＄").strip() or "默认线路"


def encode_base_url(raw_base_url):
    """确保 base_url 的路径部分已完成 UTF-8 百分号编码，且末尾不带 '/'。"""
    parsed = urllib.parse.urlsplit(raw_base_url.strip())
    raw_path = urllib.parse.unquote(parsed.path).rstrip("/")
    encoded_segments = [urllib.parse.quote(seg, safe="") for seg in raw_path.split("/") if seg != ""]
    encoded_path = "/" + "/".join(encoded_segments) if encoded_segments else ""
    return urllib.parse.urlunsplit((parsed.scheme, parsed.netloc, encoded_path, "", ""))


def build_file_url(encoded_base_url, rel_path):
    """将相对路径转为完全编码的 HTTPS/HTTP URL。"""
    parts = [p for p in rel_path.replace("\\", "/").split("/") if p]
    encoded_rel = "/".join(urllib.parse.quote(p, safe="") for p in parts)
    return f"{encoded_base_url}/{encoded_rel}"


def build_play_group(episodes):
    parts = []
    for title, url in episodes:
        safe_url = url.replace("#", "%23").replace("$", "%24")
        parts.append(f"{title}${safe_url}")
    return "#".join(parts)


# ==================== MP4 faststart 检测与 1-pass 极速前置 ====================

FASTSTART_BUF_SIZE = 8 * 1024 * 1024  # 8 MB 顺序读写缓冲，减少 NAS 机械盘寻道


def _parse_top_atoms(f, file_size):
    atoms = []
    offset = 0
    while offset + 8 <= file_size:
        f.seek(offset)
        hdr = f.read(16)
        if len(hdr) < 8:
            raise ValueError("Truncated atom header")
        sz, btype = struct.unpack(">I4s", hdr[:8])
        hdr_len = 8
        if sz == 1:
            if len(hdr) < 16:
                raise ValueError("Truncated 64-bit atom header")
            sz = struct.unpack(">Q", hdr[8:16])[0]
            hdr_len = 16
        elif sz == 0:
            sz = file_size - offset
        if sz < hdr_len or offset + sz > file_size:
            raise ValueError(f"Invalid atom at offset={offset}")
        atoms.append((btype.decode("latin1"), offset, sz, hdr_len))
        offset += sz
    if offset != file_size:
        raise ValueError("Atom total size mismatch")
    return atoms


def _patch_moov_offsets(moov_bytes, ftyp_end, moov_offset, moov_size):
    buf = bytearray(moov_bytes)
    patched = 0
    containers = {b"moov", b"trak", b"mdia", b"minf", b"stbl"}

    def walk(start, end):
        nonlocal patched
        pos = start
        while pos + 8 <= end:
            sz, btype = struct.unpack_from(">I4s", buf, pos)
            hdr = 8
            if sz == 1:
                if pos + 16 > end:
                    raise ValueError("Truncated 64-bit box inside moov")
                sz = struct.unpack_from(">Q", buf, pos + 8)[0]
                hdr = 16
            elif sz == 0:
                sz = end - pos
            if sz < hdr or pos + sz > end:
                raise ValueError(f"Invalid box {btype} inside moov")
            body_start = pos + hdr
            body_end = pos + sz

            if btype == b"cmov":
                raise ValueError("Compressed moov (cmov)")
            elif btype in containers:
                walk(body_start, body_end)
            elif btype == b"stco":
                count = struct.unpack_from(">I", buf, body_start + 4)[0]
                entries_pos = body_start + 8
                if entries_pos + count * 4 > body_end:
                    raise ValueError("stco truncated")
                for i in range(count):
                    p = entries_pos + i * 4
                    off = struct.unpack_from(">I", buf, p)[0]
                    if ftyp_end <= off < moov_offset:
                        new_off = off + moov_size
                        if new_off > 0xFFFFFFFF:
                            raise ValueError("stco 32-bit overflow")
                        struct.pack_into(">I", buf, p, new_off)
                        patched += 1
            elif btype == b"co64":
                count = struct.unpack_from(">I", buf, body_start + 4)[0]
                entries_pos = body_start + 8
                if entries_pos + count * 8 > body_end:
                    raise ValueError("co64 truncated")
                for i in range(count):
                    p = entries_pos + i * 8
                    off = struct.unpack_from(">Q", buf, p)[0]
                    if ftyp_end <= off < moov_offset:
                        struct.pack_into(">Q", buf, p, off + moov_size)
                        patched += 1
            pos += sz

    sz0 = struct.unpack_from(">I", buf, 0)[0]
    hdr0 = 16 if sz0 == 1 else 8
    walk(hdr0, len(buf))
    if patched == 0:
        raise ValueError("No stco/co64 offsets patched")
    return bytes(buf)


def _copy_range(src_f, dst_f, offset, length):
    src_f.seek(offset)
    remaining = length
    while remaining > 0:
        chunk = src_f.read(min(FASTSTART_BUF_SIZE, remaining))
        if not chunk:
            raise IOError("Unexpected EOF while copying")
        dst_f.write(chunk)
        remaining -= len(chunk)


def _faststart_atom_copy(src_path, tmp_path):
    """单遍顺序 I/O 直接前置 moov（零解复用、8MB 大缓冲，比 ffmpeg 两遍快 2~4 倍）。"""
    file_size = os.path.getsize(src_path)
    with open(src_path, "rb") as f:
        atoms = _parse_top_atoms(f, file_size)
    types = [a[0] for a in atoms]
    if "moov" not in types or "mdat" not in types:
        return "skip"
    if types.index("moov") < types.index("mdat"):
        return "skip"
    if atoms[0][0] != "ftyp" or types.count("moov") != 1:
        raise ValueError("Non-standard top-level atom layout")

    ftyp_atom = atoms[0]
    ftyp_end = ftyp_atom[1] + ftyp_atom[2]
    moov_idx = types.index("moov")
    moov_offset, moov_size = atoms[moov_idx][1], atoms[moov_idx][2]

    with open(src_path, "rb") as f:
        f.seek(moov_offset)
        moov_raw = f.read(moov_size)
        if len(moov_raw) != moov_size:
            raise IOError("Failed to read moov")

    patched_moov = _patch_moov_offsets(moov_raw, ftyp_end, moov_offset, moov_size)

    with open(src_path, "rb") as src_f, open(tmp_path, "wb") as dst_f:
        _copy_range(src_f, dst_f, ftyp_atom[1], ftyp_atom[2])
        dst_f.write(patched_moov)
        for i in range(1, moov_idx):
            _copy_range(src_f, dst_f, atoms[i][1], atoms[i][2])
        for i in range(moov_idx + 1, len(atoms)):
            _copy_range(src_f, dst_f, atoms[i][1], atoms[i][2])
        dst_f.flush()

    if os.path.getsize(tmp_path) != file_size:
        raise ValueError("Output size mismatch")
    with open(tmp_path, "rb") as vf:
        new_atoms = _parse_top_atoms(vf, file_size)
    if new_atoms[0][0] != "ftyp" or new_atoms[1][0] != "moov":
        raise ValueError("Verification failed: moov not after ftyp")
    return "ok"


def mp4_needs_faststart(path):
    """
    检查 MP4 顶层 Atom 布局：
    - 返回 True：存在 moov 和 mdat，且 moov 在 mdat 之后（需要 faststart）
    - 返回 False：已经是 faststart，或非标准 MP4（跳过）
    """
    if not path.lower().endswith(".mp4"):
        return False
    try:
        file_size = os.path.getsize(path)
        if file_size < 16:
            return False
        with open(path, "rb") as f:
            atoms = _parse_top_atoms(f, file_size)
        types = [a[0] for a in atoms]
        if "moov" in types and "mdat" in types:
            return types.index("moov") > types.index("mdat")
    except Exception:
        return False
    return False


def ensure_faststart(ffmpeg_bin, path, rel_display):
    """
    将 moov 无损移到文件头，校验通过后原子替换：
    - 优先使用纯 Python 单遍 8MB 大缓冲原子移动（不解复用、仅 1 次读写，NAS 上比 ffmpeg 快 2~4 倍）
    - 遇到压缩 moov 或 32 位偏移溢出等特殊情况自动回退到 ffmpeg
    """
    if not mp4_needs_faststart(path):
        return "skip", ""

    parent, fn = os.path.split(path)
    tmp_path = os.path.join(parent, f".{fn}.faststart.tmp.mp4")
    file_size = os.path.getsize(path)
    t0 = time.time()

    try:
        try:
            st_res = _faststart_atom_copy(path, tmp_path)
            if st_res == "skip":
                return "skip", ""
            method = "fast"
        except Exception as fast_err:
            if os.path.exists(tmp_path):
                try:
                    os.remove(tmp_path)
                except Exception:
                    pass
            if not ffmpeg_bin:
                print(f"  [faststart 失败] {rel_display}: {fast_err}", file=sys.stderr)
                return "error", ""
            # 特殊 MP4（如 stco 溢出 / cmov）回退到 ffmpeg
            cmd = [
                ffmpeg_bin, "-v", "error", "-y",
                "-i", path,
                "-c", "copy",
                "-movflags", "+faststart",
                tmp_path,
            ]
            res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            if res.returncode != 0 or not os.path.exists(tmp_path):
                err = res.stderr.decode("utf-8", errors="replace").strip()
                print(f"  [faststart 失败] {rel_display}: {err}", file=sys.stderr)
                if os.path.exists(tmp_path):
                    os.remove(tmp_path)
                return "error", ""
            if os.path.getsize(tmp_path) == 0 or mp4_needs_faststart(tmp_path):
                print(f"  [faststart 校验未通过] {rel_display}", file=sys.stderr)
                os.remove(tmp_path)
                return "error", ""
            method = "ffmpeg"

        st = os.stat(path)
        try:
            os.utime(tmp_path, (st.st_atime, st.st_mtime))
        except Exception:
            pass
        os.replace(tmp_path, path)
        dt = max(time.time() - t0, 0.001)
        mb = file_size / 1024 / 1024
        return "ok", f"{method}, {mb:.1f} MB, {dt:.1f}s ({mb/dt:.1f} MB/s)"
    except Exception as e:
        print(f"  [faststart 异常] {rel_display}: {e}", file=sys.stderr)
        if os.path.exists(tmp_path):
            try:
                os.remove(tmp_path)
            except Exception:
                pass
        return "error", ""


# ==================== ffmpeg 封面截取 ====================

def resolve_ffmpeg(ffmpeg_arg):
    """优先使用用户指定路径；默认优先查找群晖套件版完整 ffmpeg，再回退到 PATH 中的 ffmpeg。"""
    if ffmpeg_arg and ffmpeg_arg != "ffmpeg":
        if os.sep in ffmpeg_arg:
            return ffmpeg_arg if os.path.exists(ffmpeg_arg) else None
        return shutil.which(ffmpeg_arg)

    candidates = []
    for pattern in (
        "/var/packages/ffmpeg*/target/bin/ffmpeg",
        "/volume*/@appstore/ffmpeg*/bin/ffmpeg",
        "/usr/local/bin/ffmpeg",
    ):
        candidates.extend(sorted(glob.glob(pattern), reverse=True))
    for path in candidates:
        if os.path.isfile(path) and os.access(path, os.X_OK):
            return path
    return shutil.which("ffmpeg")


def generate_cover(ffmpeg_bin, video_path, cover_path, seek_seconds=20, width=640, force=False):
    """截取视频指定秒数画面并按指定宽度等比缩放为高清 JPG 封面。"""
    if not force and os.path.exists(cover_path) and os.path.getsize(cover_path) > 0:
        return True

    os.makedirs(os.path.dirname(cover_path), exist_ok=True)
    # 如果 seek_seconds 超过视频时长无输出，自动回退到 3s / 0s
    attempts = [seek_seconds]
    if seek_seconds > 3:
        attempts.append(3)
    attempts.append(0)

    last_err = ""
    for sec in attempts:
        cmd = [
            ffmpeg_bin, "-v", "error", "-y",
            "-ss", str(sec),
            "-i", video_path,
            "-frames:v", "1",
            "-vf", f"scale={width}:-2:flags=lanczos",
            "-q:v", "2",
            cover_path,
        ]
        res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if res.returncode == 0 and os.path.exists(cover_path) and os.path.getsize(cover_path) > 0:
            return True
        err_text = res.stderr.decode("utf-8", errors="replace").strip()
        if err_text:
            last_err = err_text

    if last_err:
        print(f"  [封面截取失败] {os.path.basename(video_path)}: {last_err}", file=sys.stderr)

    if os.path.exists(cover_path) and os.path.getsize(cover_path) == 0:
        try:
            os.remove(cover_path)
        except Exception:
            pass
    return False


# ==================== 目录扫描与专辑构建 ====================

def collect_videos_recursive(dir_path, cover_dir_name):
    """递归收集目录下的所有视频文件（自然排序），返回绝对路径列表。"""
    results = []
    entries = sorted(os.listdir(dir_path), key=natural_key)
    for name in entries:
        full = os.path.join(dir_path, name)
        if os.path.isdir(full):
            if not is_ignored_dir(name, cover_dir_name):
                results.extend(collect_videos_recursive(full, cover_dir_name))
        elif os.path.isfile(full) and is_video_file(name):
            results.append(full)
    return results


def build_album_lines(album_dir, root_dir, encoded_base_url, cover_dir_name, max_lines=12):
    """
    将一个专辑目录整理为 [(line_name, [(ep_title, ep_url), ...]), ...] 和首集本地路径。
    规则：
      - 若目录下直接是视频文件 -> 单线路「全部视频」
      - 若目录下有 1 ~ max_lines 个含视频的子目录 -> 每个子目录一条线路
      - 若子目录数超过 max_lines（如 30 讲课程） -> 自动按约 10 个子目录一组分线，
        并在每集标题前加上子目录前缀（如 '第1讲 ...'）
    """
    entries = sorted(os.listdir(album_dir), key=natural_key)
    direct_videos = []
    subdirs = []

    for name in entries:
        full = os.path.join(album_dir, name)
        if os.path.isdir(full):
            if not is_ignored_dir(name, cover_dir_name):
                vids = collect_videos_recursive(full, cover_dir_name)
                if vids:
                    subdirs.append((name, vids))
        elif os.path.isfile(full) and is_video_file(name):
            direct_videos.append(full)

    lines = []
    first_video_path = None

    if direct_videos:
        first_video_path = direct_videos[0]
        eps = []
        for vp in direct_videos:
            rel = os.path.relpath(vp, root_dir)
            eps.append((clean_episode_title(os.path.basename(vp)), build_file_url(encoded_base_url, rel)))
        lines.append(("全部视频" if not subdirs else "未分组", eps))

    if subdirs:
        if first_video_path is None:
            first_video_path = subdirs[0][1][0]

        if len(subdirs) <= max_lines:
            for dname, vids in subdirs:
                eps = []
                for vp in vids:
                    rel = os.path.relpath(vp, root_dir)
                    eps.append((clean_episode_title(os.path.basename(vp)), build_file_url(encoded_base_url, rel)))
                lines.append((clean_line_name(dname), eps))
        else:
            # 子目录过多时自动分组（每组最多 10 个子目录，保持 TV 遥控器易选）
            group_size = max(1, (len(subdirs) + 3) // 4) if len(subdirs) <= 40 else 10
            for start in range(0, len(subdirs), group_size):
                chunk = subdirs[start:start + group_size]
                # 尝试提取类似 "第1讲" ~ "第10讲" 的简洁分组名
                m_first = re.search(r"第(\d+)[讲集课章]", chunk[0][0])
                m_last = re.search(r"第(\d+)[讲集课章]", chunk[-1][0])
                if m_first and m_last:
                    unit = chunk[0][0][m_first.end() - 1]
                    line_name = f"第{m_first.group(1)}-{m_last.group(1)}{unit}"
                else:
                    line_name = f"分组{start // group_size + 1}({start + 1}-{start + len(chunk)})"

                eps = []
                for dname, vids in chunk:
                    m_prefix = re.match(r"(第\d+[讲集课章])", dname)
                    prefix = m_prefix.group(1) if m_prefix else clean_line_name(dname)
                    for vp in vids:
                        rel = os.path.relpath(vp, root_dir)
                        ep_base = clean_episode_title(os.path.basename(vp))
                        ep_title = ep_base if ep_base.startswith(prefix) else f"{prefix} {ep_base}"
                        eps.append((ep_title, build_file_url(encoded_base_url, rel)))
                lines.append((line_name, eps))

    return lines, first_video_path


def main():
    parser = argparse.ArgumentParser(
        description="将 NAS 视频目录生成 Aura / TVBox 静态 JSON 源（自动截封面、可选 faststart）"
    )
    parser.add_argument("--dir", "-d", required=True, help="NAS 本地视频根目录路径")
    parser.add_argument("--base-url", "-u", required=True, help="该目录对应的公网/局域网访问基础 URL")
    parser.add_argument("--name", "-n", default="", help="站点显示名称（默认使用目录名）")
    parser.add_argument("--output", "-o", default="", help="输出 JSON 文件路径（默认写到 <dir>/tv_source.json）")
    parser.add_argument(
        "--mode", choices=["albums", "categories"], default="albums",
        help="albums: 一级子目录=专辑（默认）；categories: 一级子目录=分类，二级子目录=专辑"
    )
    parser.add_argument("--cover-dir", default="covers", help="封面保存子目录名（默认 covers）")
    parser.add_argument("--cover-time", type=int, default=20, help="封面截取时间点/秒（默认 20）")
    parser.add_argument("--cover-width", type=int, default=640, help="封面缩放宽度/px，高自适应（默认 640）")
    parser.add_argument("--no-covers", action="store_true", help="跳过自动截取封面")
    parser.add_argument("--force-covers", action="store_true", help="强制重新生成已存在的封面")
    parser.add_argument("--faststart", action="store_true", help="使用 ffmpeg 对目录内未前置 moov 的 MP4 做无损 faststart")
    parser.add_argument("--max-lines", type=int, default=12, help="单个专辑超过该数量子目录时自动合成分组线路（默认 12）")
    parser.add_argument("--ffmpeg", default="ffmpeg", help="ffmpeg 可执行文件路径（默认从 PATH 查找）")
    args = parser.parse_args()

    root_dir = os.path.abspath(args.dir)
    if not os.path.isdir(root_dir):
        print(f"错误：目录不存在 -> {root_dir}", file=sys.stderr)
        sys.exit(1)

    site_name = args.name.strip() or os.path.basename(root_dir)
    out_path = os.path.abspath(args.output) if args.output else os.path.join(root_dir, "tv_source.json")
    cover_dir_name = args.cover_dir.strip("/\\")
    cover_dir_abs = os.path.join(root_dir, cover_dir_name)
    encoded_base_url = encode_base_url(args.base_url)

    ffmpeg_bin = resolve_ffmpeg(args.ffmpeg)
    if ffmpeg_bin:
        print(f"使用 ffmpeg: {ffmpeg_bin}")
    elif not args.no_covers or args.faststart:
        print(f"警告：未找到 ffmpeg ({args.ffmpeg})，将自动跳过封面截取与 faststart。", file=sys.stderr)

    # 1. 可选：先批量做 faststart（纯 Python 单遍原子前置，不强依赖 ffmpeg；特殊文件自动回退 ffmpeg）
    if args.faststart:
        print("=== 步骤 1：检查并执行 MP4 faststart ===")
        all_mp4s = []
        for dp, dns, fns in os.walk(root_dir):
            dns[:] = [d for d in dns if not is_ignored_dir(d, cover_dir_name)]
            for fn in sorted(fns, key=natural_key):
                if not fn.startswith(".") and fn.lower().endswith(".mp4"):
                    all_mp4s.append(os.path.join(dp, fn))
        ok_cnt = skip_cnt = err_cnt = 0
        for idx, mp4_path in enumerate(all_mp4s, 1):
            rel = os.path.relpath(mp4_path, root_dir)
            st, info = ensure_faststart(ffmpeg_bin, mp4_path, rel)
            if st == "ok":
                ok_cnt += 1
                print(f"  [{idx}/{len(all_mp4s)}] faststart OK ({info}): {rel}", flush=True)
            elif st == "skip":
                skip_cnt += 1
            else:
                err_cnt += 1
        print(f"faststart 完成：转换 {ok_cnt} 个，跳过 {skip_cnt} 个，失败 {err_cnt} 个。\n")

    # 2. 收集分类与专辑
    categories = []
    album_entries = []  # (type_id, type_name, album_name, album_dir)

    top_dirs = [
        d for d in sorted(os.listdir(root_dir), key=natural_key)
        if os.path.isdir(os.path.join(root_dir, d)) and not is_ignored_dir(d, cover_dir_name)
    ]

    if args.mode == "categories":
        for cat_idx, cat_name in enumerate(top_dirs, 1):
            cat_id = str(cat_idx)
            cat_dir = os.path.join(root_dir, cat_name)
            sub_albums = [
                d for d in sorted(os.listdir(cat_dir), key=natural_key)
                if os.path.isdir(os.path.join(cat_dir, d)) and not is_ignored_dir(d, cover_dir_name)
            ]
            if sub_albums:
                categories.append({"type_id": cat_id, "type_pid": "0", "type_name": cat_name})
                for alb_name in sub_albums:
                    album_entries.append((cat_id, cat_name, alb_name, os.path.join(cat_dir, alb_name)))
            else:
                # 若分类目录下直接放视频，也兜底当成一个专辑
                if collect_videos_recursive(cat_dir, cover_dir_name):
                    categories.append({"type_id": cat_id, "type_pid": "0", "type_name": cat_name})
                    album_entries.append((cat_id, cat_name, cat_name, cat_dir))
    else:
        categories.append({"type_id": "1", "type_pid": "0", "type_name": site_name})
        for alb_name in top_dirs:
            album_entries.append(("1", site_name, alb_name, os.path.join(root_dir, alb_name)))

    # 3. 构建 vod_list 并截取封面
    print("=== 步骤 2：扫描专辑并生成封面 ===")
    vod_list = []
    vod_id = 1

    for type_id, type_name, album_name, album_dir in album_entries:
        lines, first_video = build_album_lines(
            album_dir, root_dir, encoded_base_url, cover_dir_name, max_lines=args.max_lines
        )
        if not lines:
            continue

        total_eps = sum(len(eps) for _, eps in lines)
        vod_pic = ""

        if not args.no_covers and ffmpeg_bin and first_video:
            cover_filename = f"{vod_id}.jpg"
            cover_abs = os.path.join(cover_dir_abs, cover_filename)
            ok = generate_cover(
                ffmpeg_bin, first_video, cover_abs,
                seek_seconds=args.cover_time,
                width=args.cover_width,
                force=args.force_covers,
            )
            if ok:
                vod_pic = build_file_url(encoded_base_url, f"{cover_dir_name}/{cover_filename}")

        line_names = [ln for ln, _ in lines]
        play_from = "$$$".join(line_names)
        play_url = "$$$".join(build_play_group(eps) for _, eps in lines)

        if len(line_names) > 1:
            content = f"{album_name}，包含{'、'.join(line_names)}，共{total_eps}集。"
        else:
            content = f"{album_name}，共{total_eps}集。"

        vod_list.append({
            "vod_id": str(vod_id),
            "vod_name": album_name,
            "type_id": type_id,
            "type_name": type_name,
            "vod_pic": vod_pic,
            "vod_remarks": f"共{total_eps}集",
            "vod_year": "",
            "vod_area": "NAS",
            "vod_content": content,
            "vod_play_from": play_from,
            "vod_play_url": play_url,
        })
        print(f"  [{vod_id}] {album_name} ({type_name}) -> 共{total_eps}集 | 线路: {len(line_names)} | 封面: {'OK' if vod_pic else '无'}")
        vod_id += 1

    output = {
        "code": 1,
        "msg": site_name,
        "page": 1,
        "pagecount": 1,
        "limit": str(len(vod_list)),
        "total": len(vod_list),
        "class": categories,
        "list": vod_list,
    }

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(output, f, ensure_ascii=False, indent=2)

    print(f"\n生成完成：{out_path}（共 {len(vod_list)} 个专辑）")


if __name__ == "__main__":
    main()
