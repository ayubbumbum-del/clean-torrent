"""Human-readable sizes, speeds and times."""


def size(n: float) -> str:
    if n < 1024:
        return f"{int(n)} B"
    for unit in ("KB", "MB", "GB", "TB"):
        n /= 1024
        if n < 1024 or unit == "TB":
            break
    return f"{n:.1f} {unit}" if n < 10 else f"{n:.0f} {unit}"


def speed(n: float) -> str:
    return size(n) + "/s"


def eta(remaining: int, rate: int) -> str:
    if rate <= 0 or remaining <= 0:
        return ""
    s = remaining // rate
    if s < 60:
        return f"{s}s"
    if s < 3600:
        return f"{s // 60}m"
    if s < 86400:
        return f"{s // 3600}h {s % 3600 // 60}m"
    return f"{s // 86400}d"
