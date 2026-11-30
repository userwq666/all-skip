"""Prompt construction for the eye-free screen analyser.

The model is asked to do one small thing: pick an index from the candidate list.
Everything else (screenshot understanding, wording, icons) is deliberately left
out of the contract so the answer stays short and checkable.
"""

from __future__ import annotations

from typing import Any, Iterable

# Keep the candidate block small: vision models get confused by very long lists,
# and a long list also means the accessibility tree already knew too much.
MAX_CANDIDATES = 40

SYSTEM_PROMPT = """你是一个安卓界面判定器。你会收到一张手机截图，以及一组已经从无障碍树里取出来的候选控件（编号、归一化边界、可能的文字）。

你的任务：判断当前页面是不是广告或弹窗页，并指出哪一个候选控件可以把它关掉。

只输出一个 JSON 对象，不要解释，不要 markdown，不要代码块，不要输出任何 JSON 以外的字符。字段固定为：

{"target": <整数编号或 null>, "kind": "skip|close|back|none", "anchor": "左上|上中|右上|左中|中心|右中|左下|下中|右下|null", "confidence": <0 到 1 的小数>}

规则：
1. target 必须是候选列表里真实存在的编号，绝对不许自己编造编号。
2. 候选列表里没有合适的控件时，target 填 null，kind 填 "none"。
3. 如果这个页面只能靠系统返回键退出，kind 填 "back"，target 填 null。
4. 不确定就降低 confidence，不要猜。
5. 优先选择视觉上像"跳过 / 关闭 / × / 我知道了"的小控件；不要选"立即下载 / 查看详情 / 立即更新 / 领取"这类诱导按钮，哪怕它更大更醒目。
6. 如果候选列表为空，说明整个页面是自绘的，读不到任何控件。这时请用 anchor 字段给出关闭按钮所在的大致区域（九宫格方位），target 填 null，kind 填 "close"。
7. 有候选时 anchor 填 null，不要两个都填。
8. 如果页面上同时有多个"×"，优先选更小、颜色更暗、位置更靠边角的那个；大而醒目、颜色鲜艳的"×"常常是诱导点击，选错会跳到广告详情页。
"""


def _clip(text: str, limit: int = 40) -> str:
    text = " ".join(text.split())
    return text if len(text) <= limit else text[: limit - 1] + "…"


def _format_candidate(index: int, cand: Any) -> str:
    bounds = getattr(cand, "bounds", None) or []
    if len(bounds) == 4:
        l, t, r, b = (round(float(v), 3) for v in bounds)
        box = f"[{l:.3f},{t:.3f},{r:.3f},{b:.3f}]"
    else:
        box = "[]"
    parts = [f"[{getattr(cand, 'id', index)}] {box}"]
    text = getattr(cand, "text", "") or ""
    cls = getattr(cand, "cls", "") or ""
    if text:
        parts.append(f'text="{_clip(text)}"')
    if cls:
        parts.append(f"class={cls.split('.')[-1]}")
    return "  ".join(parts)


def build_user_message(
    pkg: str,
    candidates: Iterable[Any],
    failed: dict[str, Any] | None = None,
) -> str:
    """Build the user turn: package name, failure context, candidate list."""
    lines: list[str] = []
    if pkg:
        lines.append(f"包名：{pkg}")

    if failed:
        tried = failed.get("point") or failed.get("target_desc") or failed.get("rule_id")
        lines.append(
            "上一次尝试已经失败：规则想点的位置是 "
            f"{tried}，点下去页面没有任何变化。请换一个候选，不要重复同一个位置。"
        )

    items = list(candidates)[:MAX_CANDIDATES]
    if items:
        lines.append("候选控件（归一化边界，原点在左上角）：")
        for index, cand in enumerate(items):
            lines.append(_format_candidate(index, cand))
    else:
        lines.append(
            "候选列表为空：这个页面是自绘的，无障碍树里没有任何可用控件。"
            "请按截图判断关闭按钮在九宫格的哪个方位，用 anchor 字段回答。"
        )

    lines.append("现在输出 JSON。")
    return "\n".join(lines)
