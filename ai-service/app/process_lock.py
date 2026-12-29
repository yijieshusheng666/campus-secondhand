"""Single-process ownership of persistent index/knowledge volumes."""
import os


class ProcessLock:
    def __init__(self, directory):
        self.path = os.path.join(directory, ".writer.lock")
        self.file = None

    def __enter__(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        self.file = open(self.path, "a+b")
        try:
            self.file.seek(0)
            if os.name == "nt":
                import msvcrt
                if not self.file.read(1):
                    self.file.write(b"0")
                    self.file.flush()
                self.file.seek(0)
                msvcrt.locking(self.file.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(self.file.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            self.file.close()
            raise RuntimeError("AI index is owned by another process; run one worker per volume") from exc
        return self

    def __exit__(self, *_):
        if self.file is not None:
            self.file.close()
