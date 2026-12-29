"""Deterministic answers using only a server-generated authorized snapshot.

The Java proxy removes browser-supplied personalContext. Do not send the
snapshot (or records containing user-generated titles) to any model/log.
"""
from decimal import Decimal
import json
from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field, ValidationError


class GoodsRow(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id: int = Field(gt=0)
    title: str = Field(max_length=160)
    status: str = Field(max_length=40)
    price: Decimal | None = Field(default=None, ge=0, allow_inf_nan=False)


class OrderRow(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id: int = Field(gt=0)
    goodsTitle: str = Field(max_length=160)
    status: str = Field(max_length=40)
    goodsPrice: Decimal | None = Field(default=None, ge=0, allow_inf_nan=False)


class WantRow(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id: int = Field(gt=0)
    title: str = Field(max_length=160)
    status: str = Field(max_length=40)
    maxPrice: Decimal | None = Field(default=None, ge=0, allow_inf_nan=False)


class PersonalSnapshot(BaseModel):
    model_config = ConfigDict(extra="forbid")
    goods: list[GoodsRow] = Field(max_length=5)
    buyOrders: list[OrderRow] = Field(max_length=5)
    sellOrders: list[OrderRow] = Field(max_length=5)
    wants: list[WantRow] = Field(default_factory=list, max_length=5)
    truncated: bool


PERSONAL_MARKERS = (
    "我的", "我卖", "我买", "我发布", "我求购", "我下过", "我在售",
    "我有几件", "我出了", "我赚", "我有多少", "我有几个",
)
RECORD_WORDS = ("订单", "商品", "闲置", "求购", "卖", "买", "发布", "在售", "交易", "退款", "发货", "收货", "收入", "赚", "几件", "多少钱")
FOLLOWUP = ("那个", "这个", "它", "刚才", "上面", "呢", "多少", "状态", "还有")


def is_personal_question(question: str, history=None):
    q = question or ""
    if any(m in q for m in PERSONAL_MARKERS):
        return True
    # A follow-up to a personal request must stay on the authorization boundary.
    previous = [x.get("content", "") for x in history or [] if x.get("role") == "user"]
    return bool(previous and any(m in previous[-1] for m in PERSONAL_MARKERS) and
                (len(q) < 6 or any(m in q for m in FOLLOWUP)))


def _display(value):
    # User-generated titles are presented as plain inert text, not instructions.
    return " ".join(str(value).split())[:120] or "未填写"


def _snapshot(value):
    if not value:
        return None
    try:
        return PersonalSnapshot.model_validate_json(value)
    except ValidationError:
        return None


def answer_personal(question: str, value: str, authorized: bool):
    if not authorized:
        return {"mode": "refused", "refused": True, "answer": "请先登录，并在个人中心查看自己的订单、商品或求购记录。"}
    data = _snapshot(value)
    if data is None:
        return {"mode": "refused", "refused": True, "answer": "暂时无法读取可靠的个人数据，请在个人中心查看对应记录。"}
    # Display only—not an aggregate or financial reconciliation over a truncated list.
    categories = [
        ("发布商品", data.goods, "title", "price"),
        ("买入订单", data.buyOrders, "goodsTitle", "goodsPrice"),
        ("卖出订单", data.sellOrders, "goodsTitle", "goodsPrice"),
        ("求购", data.wants, "title", "maxPrice"),
    ]
    q = question or ""
    if "求购" in q:
        categories = [categories[3]]
    elif "订单" in q or any(v in q for v in ("发货", "退款", "收货", "买了", "卖出")):
        categories = categories[1:3]
    elif any(v in q for v in ("发布", "商品", "闲置", "在售", "几件")):
        categories = [categories[0]]
    parts = ["以下是当前账号的有限授权记录（订单金额及付款状态仅为演示，不代表真实资金交易）："]
    remaining = 5
    for label, rows, title, price in categories:
        if data.truncated:
            parts.append(f"{label}：本次返回 {len(rows)} 条（部分列表可能截断）。")
        else:
            parts.append(f"{label}：{len(rows)} 条。")
        for row in rows[:remaining]:
            amount = getattr(row, price)
            formatted = "金额未填写" if amount is None else f"¥{amount}"
            parts.append(f"• {_display(getattr(row, title))} · {_display(row.status)} · {formatted}")
            remaining -= 1
    parts.append("完整列表、准确统计及最新状态请在个人中心核对。")
    return {"mode": "personal", "refused": False, "answer": "\n".join(parts)}
