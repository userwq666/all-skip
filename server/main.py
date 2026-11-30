from __future__ import annotations

import json
import os
import time
from typing import Any

import httpx
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

from prompt import SYSTEM_PROMPT, build_user_message


def _load_dotenv(path: str = ".env") -> None:
    try:
        with open(path, encoding="utf-8") as handle:
            for raw_line in handle:
                line = raw_line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                key, _, value = line.partition("=")
                os.environ.setdefault(key.strip(), value.strip().strip('"').strip("'"))
    except FileNotFoundError:
        pass


_load_dotenv()

MODEL_BASE_URL = os.environ.get("MODEL_BASE_URL", "").rstrip("/")
MODEL_KEY = os.environ.get("MODEL_KEY", "")
MODEL_NAME = os.environ.get("MODEL_NAME", "")
SERVICE_TOKEN = os.environ.get("SERVICE_TOKEN", "")
MIN_CONFIDENCE = float(os.environ.get("MIN_CONFIDENCE", "0.75"))
# Coarse nine-cell anchors are accepted at a lower confidence: the region is large and
# the user still confirms, so a miss costs one retry instead of a wrong tap.
MIN_ANCHOR_CONFIDENCE = float(os.environ.get("MIN_ANCHOR_CONFIDENCE", "0.4"))
MODEL_TIMEOUT = float(os.environ.get("MODEL_TIMEOUT", "60"))

# Reasoning models spend tokens on hidden reasoning before emitting an answer, so a
# small budget silently yields an empty string instead of an error. Keep this generous.
MAX_TOKENS = int(os.environ.get("MAX_TOKENS", "1024"))

KINDS = {"skip", "close", "back", "none"}

app = FastAPI(title="a11y-skip vision fallback", version="0.1.0")


class Candidate(BaseModel):
    id: int
    bounds: list[float] = Field(default_factory=list)  # normalized [l, t, r, b]
    text: str = ""
    cls: str = ""


class AnalyzeRequest(BaseModel):
    image: str  # base64 jpeg, without the data: prefix
    pkg: str = ""
    screen: list[int] = Field(default_factory=list)  # [width, height]
    candidates: list[Candidate] = Field(default_factory=list)
    failed: dict[str, Any] | None = None


class AnalyzeResponse(BaseModel):
    ok: bool
    target: int | None = None
    bounds: list[float] | None = None
    kind: str | None = None
    anchor: str | None = None
    confidence: float = 0.0
    reason: str | None = None
    # Raw model output on failure, so a rejected answer can be diagnosed without
    # re-running the request and hoping.
    detail: str | None = None
    elapsed_ms: int = 0


def _ms(started: float) -> int:
    return int((time.perf_counter() - started) * 1000)


@app.get("/health")
def health() -> dict[str, Any]:
    return {
        "ok": True,
        "model": MODEL_NAME,
        "configured": bool(MODEL_BASE_URL and MODEL_KEY and MODEL_NAME),
        "min_confidence": MIN_CONFIDENCE,
    }


def sniff_mime(image_b64: str) -> str:
    """Name the image format by its magic bytes, not by wishful thinking.

    Declaring a PNG as image/jpeg is the kind of mismatch some providers accept and
    silently degrade on: the answer comes back hedged instead of failing outright, which
    is much harder to debug than a 400.
    """
    head = image_b64[:16]
    if head.startswith("iVBORw0KGgo"):
        return "image/png"
    if head.startswith("/9j/"):
        return "image/jpeg"
    if head.startswith("R0lGOD"):
        return "image/gif"
    if head.startswith("UklGR"):
        return "image/webp"
    return "image/png"


def first_json_object(text: str) -> dict[str, Any] | None:
    """Return the first balanced JSON object inside a possibly chatty reply."""
    start = text.find("{")
    while start != -1:
        depth = 0
        in_string = False
        escaped = False
        for i in range(start, len(text)):
            ch = text[i]
            if in_string:
                if escaped:
                    escaped = False
                elif ch == "\\":
                    escaped = True
                elif ch == '"':
                    in_string = False
                continue
            if ch == '"':
                in_string = True
            elif ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    try:
                        obj = json.loads(text[start : i + 1])
                    except json.JSONDecodeError:
                        break
                    if isinstance(obj, dict):
                        return obj
                    break
        start = text.find("{", start + 1)
    return None


def parse_anchor(value: str) -> tuple[int, int] | None:
    """Turn loose position words into a nine-cell (column, row).

    Models answer "top right", "upper right" and "right top" for the same place.
    Enumerating every phrasing would be brittle; parsing the words is not.
    """
    text = (value or "").strip().lower()
    if not text:
        return None

    if "左" in text or "left" in text:
        col = 0
    elif "右" in text or "right" in text:
        col = 2
    elif "中" in text or "center" in text or "middle" in text:
        col = 1
    else:
        return None

    if "上" in text or "top" in text or "upper" in text:
        row = 0
    elif "下" in text or "bottom" in text or "lower" in text:
        row = 2
    elif "中" in text or "center" in text or "middle" in text:
        row = 1
    else:
        return None

    return col, row


def anchor_bounds(col: int, row: int) -> list[float]:
    """A small rectangle near the corner the model named, not the centre of the ninth.

    Close buttons sit in the corner of their region. Tapping the middle of "top right"
    lands in empty space about half the time, which looks exactly like a failed detection
    even when the model was right.
    """
    xs = (0.10, 0.50, 0.90)
    ys = (0.05, 0.50, 0.95)
    x, y = xs[col], ys[row]
    margin = 0.03
    return [round(x - margin, 4), round(y - margin, 4), round(x + margin, 4), round(y + margin, 4)]


def sanitize(raw: dict[str, Any], candidates: list[Candidate]) -> AnalyzeResponse:
    kind = str(raw.get("kind", "")).strip().lower()
    if kind not in KINDS:
        return AnalyzeResponse(ok=False, reason="bad_kind")

    try:
        confidence = float(raw.get("confidence", 0.0))
    except (TypeError, ValueError):
        return AnalyzeResponse(ok=False, reason="bad_confidence")

    # Self-drawn pages expose no candidates at all; the answer is a coarse anchor.
    # Anchors get a lower bar on purpose: picking one of nine screen regions is inherently
    # coarse, and the user confirms before anything is tapped. Numbered candidates must
    # clear the strict threshold because a wrong index is a precise wrong tap.
    cell = parse_anchor(str(raw.get("anchor") or "")) if not candidates else None
    if cell is not None:
        if confidence < MIN_ANCHOR_CONFIDENCE:
            return AnalyzeResponse(ok=False, reason="low_confidence", confidence=confidence)
        return AnalyzeResponse(
            ok=True,
            kind=kind,
            anchor=f"{cell[0]},{cell[1]}",
            bounds=anchor_bounds(cell[0], cell[1]),
            confidence=confidence,
        )

    if confidence < MIN_CONFIDENCE:
        return AnalyzeResponse(ok=False, reason="low_confidence", confidence=confidence)

    if kind == "none":
        return AnalyzeResponse(ok=False, reason="model_says_none", confidence=confidence)

    if kind == "back":
        return AnalyzeResponse(ok=True, kind="back", confidence=confidence)

    target = raw.get("target")
    if isinstance(target, str) and target.strip().isdigit():
        target = int(target.strip())
    if not isinstance(target, int) or isinstance(target, bool):
        return AnalyzeResponse(ok=False, reason="target_not_int", confidence=confidence)

    match = next((c for c in candidates if c.id == target), None)
    if match is None:
        return AnalyzeResponse(ok=False, reason="target_out_of_range", confidence=confidence)

    return AnalyzeResponse(
        ok=True, target=target, bounds=match.bounds, kind=kind, confidence=confidence
    )


async def call_model(req: AnalyzeRequest) -> str:
    body = {
        "model": MODEL_NAME,
        "temperature": 0,
        "max_tokens": MAX_TOKENS,
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {
                "role": "user",
                "content": [
                    {
                        "type": "text",
                        "text": build_user_message(req.pkg, req.candidates, req.failed),
                    },
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:{sniff_mime(req.image)};base64,{req.image}"},
                    },
                ],
            },
        ],
    }
    headers = {"Authorization": f"Bearer {MODEL_KEY}", "Content-Type": "application/json"}
    async with httpx.AsyncClient(timeout=MODEL_TIMEOUT) as client:
        response = await client.post(
            f"{MODEL_BASE_URL}/chat/completions", json=body, headers=headers
        )
        response.raise_for_status()
        data = response.json()
    return data["choices"][0]["message"]["content"] or ""


@app.post("/analyze", response_model=AnalyzeResponse)
async def analyze(req: AnalyzeRequest, token: str = Header(default="")) -> AnalyzeResponse:
    started = time.perf_counter()

    if SERVICE_TOKEN and token != SERVICE_TOKEN:
        raise HTTPException(status_code=401, detail="bad service token")
    if not (MODEL_BASE_URL and MODEL_KEY and MODEL_NAME):
        return AnalyzeResponse(ok=False, reason="model_not_configured")

    try:
        content = await call_model(req)
    except httpx.TimeoutException:
        return AnalyzeResponse(ok=False, reason="timeout", elapsed_ms=_ms(started))
    except httpx.HTTPStatusError as exc:
        return AnalyzeResponse(
            ok=False, reason=f"http_{exc.response.status_code}", elapsed_ms=_ms(started)
        )
    except Exception as exc:  # noqa: BLE001 - surface the class name, never a stack to the client
        return AnalyzeResponse(
            ok=False, reason=f"error_{type(exc).__name__}", elapsed_ms=_ms(started)
        )

    if not content.strip():
        # Typical of a reasoning model that ran out of budget before answering.
        return AnalyzeResponse(ok=False, reason="empty_content", elapsed_ms=_ms(started))

    raw = first_json_object(content)
    if raw is None:
        return AnalyzeResponse(
            ok=False, reason="unparsable", detail=content.strip()[:200], elapsed_ms=_ms(started)
        )

    result = sanitize(raw, req.candidates)
    result.elapsed_ms = _ms(started)
    if not result.ok:
        result.detail = content.strip()[:200]
    return result


if __name__ == "__main__":
    # 直接运行本文件即可启动服务（PyCharm 里 Script path 指向 main.py 即可）
    import uvicorn

    uvicorn.run(
        "main:app",
        host=os.environ.get("HOST", "0.0.0.0"),
        port=int(os.environ.get("PORT", "8000")),
        reload=False,
    )
