"""容器内协议。准备和读取进程为 1000，用户脚本为 1001，二者无共享可写代码。"""
import base64
import io
import json
import os
from pathlib import Path
import signal
import stat
import sys

MAX_XLSX = 8 * 1024 * 1024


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


def read_regular(name, limit):
    fd = os.open("output/" + name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as source:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size > limit:
            raise ValueError()
        data = source.read(limit + 1)
        if not data or len(data) > limit:
            raise ValueError()
        return data


def workbook():
    # 只提取可见表的普通值，重新生成文件，不透传外链、宏、嵌入对象或公式。
    from openpyxl import Workbook, load_workbook
    from zipfile import ZipFile
    data = io.BytesIO(read_regular("report.xlsx", MAX_XLSX))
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
                    raise ValueError()
                values.append(value)
            out.append(values)
    result = io.BytesIO()
    target.save(result)
    if result.tell() > MAX_XLSX:
        raise ValueError()
    return base64.b64encode(result.getvalue()).decode("ascii")


def collect(excel):
    expected = {"result.json", "report.xlsx"} if excel else {"result.json"}
    if set(os.listdir("output")) != expected:
        raise ValueError()
    # 用户进程不能在核验时继续写入。结果和 Excel 均不接受链接或设备文件。
    for process in Path("/proc").glob("[0-9]*"):
        if process.stat().st_uid == 1001:
            raise ValueError()
    fd = os.open("output/result.json", os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as source:
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or not 0 < info.st_size <= 256 * 1024**2:
            raise ValueError()
        header = json.dumps({"xlsx": workbook() if excel else None}).encode()
        out = sys.stdout.buffer
        out.write(len(header).to_bytes(4, "big"))
        out.write(header)
        while block := source.read(65536):
            out.write(block)


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
    elif sys.argv[1] == "execute":
        execute()
    elif sys.argv[1] == "collect":
        collect(sys.argv[2] == "xlsx")
