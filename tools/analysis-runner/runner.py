"""容器内协议。准备和读取进程为 1000，用户脚本为 1001，二者无共享可写代码。"""
import json
import csv
import io
import os
import re
from pathlib import Path
import signal
import stat
import sys
import tempfile
from contextlib import ExitStack

MAX_XLSX = 8 * 1024 * 1024


class UnsafeSpreadsheet(ValueError):
    pass


def prepare():
    # 即使节点消失、管道未及时关闭，PID 1 也会退出并触发 Docker 自动回收。
    signal.signal(signal.SIGALRM, lambda *_: os._exit(124))
    signal.alarm(630)
    packet = json.loads(sys.stdin.buffer.readline())
    for directory in packet["mounts"]:
        if not os.path.ismount(directory) or not os.statvfs(directory).f_flag & os.ST_RDONLY:
            raise ValueError()
    if not Path("input/manifest.json").is_file():
        raise ValueError()
    Path("analysis/main.py").write_text(packet["code"], encoding="utf-8")
    del packet
    print("READY", flush=True)
    sys.stdin.buffer.read(1)


def execute():
    import runpy
    import traceback
    # 调试输出和异常文本可能含原始记录。只保留有限错误类型和本脚本行号。
    status = os.dup(1)
    with open(os.devnull, "wb") as sink:
        os.dup2(sink.fileno(), 1)
        os.dup2(sink.fileno(), 2)
    try:
        runpy.run_path("analysis/main.py", run_name="__main__")
        result = "OK"
    except BaseException as exc:
        line = exc.lineno if isinstance(exc, SyntaxError) else 0
        for frame in traceback.extract_tb(exc.__traceback__):
            if frame.filename == "analysis/main.py":
                line = frame.lineno
        result = f"{type(exc).__name__}:{line or 0}"
    os.write(status, result.encode("ascii", "replace"))


def open_regular(name, limit):
    fd = os.open("output/" + name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    source = os.fdopen(fd, "rb")
    info = os.fstat(fd)
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= limit:
        source.close()
        raise ValueError()
    return source, info.st_size


def workbook(data, result):
    # 只提取可见表的普通值，重新生成文件，不透传外链、宏、嵌入对象或公式。
    from openpyxl import Workbook, load_workbook
    from zipfile import ZipFile
    with ZipFile(data) as archive:
        if len(archive.filelist) > 128 or sum(f.file_size for f in archive.filelist) > 64 * 1024**2:
            raise ValueError()
    source = load_workbook(data, read_only=True, keep_links=False)
    target = Workbook(write_only=True)
    note = target.create_sheet("数据范围说明")
    note.append(["仅基于本次接口返回的记录，未验证全量覆盖。"])
    for item in json.loads(Path("input/manifest.json").read_bytes())["datasets"]:
        note.append([item["name"], item["endpointCode"], item["fetchedAt"], item.get("recordCount", "未知"),
                     "已截断" if item.get("truncated") else "仅本批"])
    remaining = 300000
    if not 1 <= len(source.worksheets) <= 16:
        raise ValueError()
    for sheet in source.worksheets:
        if sheet.sheet_state != "visible":
            raise ValueError()
        out = target.create_sheet(sheet.title)
        sheet.reset_dimensions()
        for row in sheet.rows:
            remaining -= max(1, len(row))
            if remaining < 0 or len(row) > 256:
                raise ValueError()
            values = []
            for cell in row:
                value = cell.value
                if cell.data_type == "f" or isinstance(value, str) and value.lstrip().startswith(("=", "+", "-", "@")):
                    raise UnsafeSpreadsheet()
                values.append(value)
            out.append(values)
    target.save(result)
    source.close()
    size = result.tell()
    if not 0 < size <= MAX_XLSX:
        raise ValueError()
    result.seek(0)
    return size


def collect(files):
    names = sorted(os.listdir("output"))
    if "result.json" not in names:
        raise ValueError()
    names.remove("result.json")
    if (not files and names) or (files and not names) or len(names) > 32:
        raise ValueError()
    for name in names:
        if (len(name) > 150 or not name or not name[0].isalnum()
                or any(not (c.isalnum() or c in " ._-") for c in name)
                or not name.lower().endswith((".xlsx", ".csv"))):
            raise ValueError()
    # 用户进程不能在核验时继续写入。结果和 Excel 均不接受链接或设备文件。
    for process in Path("/proc").glob("[0-9]*"):
        if process.stat().st_uid == 1001:
            raise ValueError()
    with ExitStack() as stack:
        source, summary_size = open_regular("result.json", 256 * 1024**2)
        stack.enter_context(source)
        header = json.dumps({"summaryBytes": summary_size, "fileCount": len(names)}).encode()
        out = sys.stdout.buffer
        out.write(len(header).to_bytes(4, "big"))
        out.write(header)
        while block := source.read(65536):
            out.write(block)
        for name in names:
            excel = name.lower().endswith(".xlsx")
            original, size = open_regular(name, MAX_XLSX if excel else 256 * 1024**2)
            with original:
                if excel:
                    with tempfile.TemporaryFile(dir="/tmp") as clean:
                        size = workbook(original, clean)
                        write_file(out, name, clean, size)
                else:
                    # 不改写 CSV；阻止电子表格执行公式或命令。
                    csv.field_size_limit(16 * 1024**2)
                    text = io.TextIOWrapper(original, encoding="utf-8-sig", newline="")
                    try:
                        for row in csv.reader(text, strict=True):
                            if any(unsafe_csv_cell(cell) for cell in row):
                                raise UnsafeSpreadsheet()
                    finally:
                        text.detach()
                    original.seek(0)
                    write_file(out, name, original, size)


def write_file(out, name, source, size):
    header = json.dumps({"name": name, "size": size}, ensure_ascii=False).encode("utf-8")
    out.write(len(header).to_bytes(4, "big"))
    out.write(header)
    while block := source.read(65536):
        out.write(block)


def unsafe_csv_cell(cell):
    value = cell.lstrip()
    if not value.startswith(("=", "+", "-", "@")):
        return False
    # 负数与带正号的数值是常见业务数据，允许原样交付。
    return not re.fullmatch(r"[+-](?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?", value)


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
    elif sys.argv[1] == "execute":
        execute()
    elif sys.argv[1] == "collect":
        try:
            collect(sys.argv[2] == "files")
        except UnsafeSpreadsheet:
            print("UnsafeSpreadsheet", file=sys.stderr)
            sys.exit(1)
        except BaseException:
            print("InvalidOutput", file=sys.stderr)
            sys.exit(1)
