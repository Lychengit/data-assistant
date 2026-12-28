"""容器内协议。准备和读取进程为 1000，用户脚本为 1001，二者无共享可写代码。"""
import json
import os
from pathlib import Path
import signal
import stat
import sys
from contextlib import ExitStack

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


def open_regular(name, limit=None):
    fd = os.open("output/" + name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    source = os.fdopen(fd, "rb")
    info = os.fstat(fd)
    if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1 or info.st_size <= 0 or (limit is not None and info.st_size > limit):
        source.close()
        raise ValueError()
    return source, info.st_size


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
            original, size = open_regular(name)
            with original:
                write_file(out, name, original, size)


def write_file(out, name, source, size):
    header = json.dumps({"name": name, "size": size}, ensure_ascii=False).encode("utf-8")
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
        try:
            collect(sys.argv[2] == "files")
        except BaseException:
            print("InvalidOutput", file=sys.stderr)
            sys.exit(1)
