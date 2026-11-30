"""Expected record IDs when verifying current or archived capture bytes."""


def record_names(family, request_schema):
    legacy = {"opening": ("journal-a2", "capture-request"), "traffic": ("journal-ot", "request")}
    old_prefix, request = legacy[family]
    if request_schema == f"{old_prefix}-{request}-v1":
        return lambda record: f"{old_prefix}-{record}-v1"
    if request_schema != f"uv-{family}-{request}-v2":
        raise ValueError(f"Unknown {family} request schema: {request_schema}")

    def current(record):
        prefix = "settled" if family == "traffic" and record in ("public", "private", "truth") else family
        return f"uv-{prefix}-{record}-v2"

    return current
