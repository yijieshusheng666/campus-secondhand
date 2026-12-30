from fastapi import APIRouter
from pydantic import BaseModel, Field
from typing import Literal

from app import assist
from app.llm import LLMUnavailable, llm
from app.prompts import NEGOTIATE_QA, SUMMARY_QA, build_transcript, prompt_data

router = APIRouter(prefix="/ai", tags=["assist"])


class MessageItem(BaseModel):
    role: Literal["mine", "peer", "user", "assistant", "buyer", "seller"] = "user"
    content: str = Field(max_length=1000)


class SummarizeRequest(BaseModel):
    messages: list[MessageItem] = Field(default_factory=list, max_length=100)
    goodsTitle: str = Field(default="", max_length=200)
    goodsPrice: float | None = Field(default=None, ge=0, allow_inf_nan=False)


class NegotiateRequest(BaseModel):
    goodsTitle: str = Field(default="", max_length=200)
    goodsPrice: float | None = Field(default=None, ge=0, allow_inf_nan=False)
    description: str = Field(default="", max_length=2000)
    tone: str = Field(default="", max_length=100)


@router.post("/summarize")
def summarize(req: SummarizeRequest):
    """对话摘要：规则抽取兜底，配了 LLM 就换成模型总结。"""
    messages = [m.model_dump() for m in req.messages]
    base = assist.summarize(messages, req.goodsTitle, req.goodsPrice)

    if llm.available():
        try:
            goods = (
                f"{req.goodsTitle}（{assist._fmt_price(req.goodsPrice)} 元）"
                if req.goodsTitle
                else "未提供"
            )
            allowed_prices = set(base.get("stats", {}).get("prices", []))
            if req.goodsPrice is not None:
                allowed_prices.add(assist._fmt_price(req.goodsPrice))
            prompt = SUMMARY_QA.format(goods=prompt_data(goods), transcript=prompt_data(build_transcript(messages)))
            prompt += "\n只允许引用已明确出现的货币数字：" + prompt_data("、".join(sorted(allowed_prices)) or "无")
            prompt += "。时间、日期、房间号、数量、型号、成色不是交易价格。不得推测新的金额。"
            generated = llm.generate(prompt, purpose="summarize")
            if generated and set(assist.extract_prices([generated], limit=100)).issubset(allowed_prices):
                return {**base, "summary": generated, "mode": "api"}
            # Keep the deterministic evidence-based summary if generated text
            # invents a monetary amount, instead of overwriting trusted facts.
        except LLMUnavailable:
            pass

    return {**base, "mode": "rule"}


@router.post("/negotiate")
def negotiate(req: NegotiateRequest):
    """议价话术：规则模板兜底，配了 LLM 就换成模型生成。"""
    # Gift logistics are deterministic and need no monetary negotiation model.
    if req.goodsPrice == 0:
        return {"scripts": assist.negotiate_scripts(req.goodsTitle, 0, req.description), "mode": "rule"}
    if llm.available():
        try:
            prompt = NEGOTIATE_QA.format(
                goods=prompt_data(req.goodsTitle or "未提供"),
                price=assist._fmt_price(req.goodsPrice) if req.goodsPrice is not None else "未提供",
                description=prompt_data(req.description or "无"),
            )
            scripts = _parse_scripts(llm.generate(prompt, purpose="negotiate"))
            if scripts:
                return {"scripts": scripts, "mode": "api"}
        except LLMUnavailable:
            pass

    return {
        "scripts": assist.negotiate_scripts(req.goodsTitle, req.goodsPrice, req.description),
        "mode": "rule",
    }


def _parse_scripts(text: str) -> list[dict]:
    """解析「标签：话术」格式的模型输出；解析不出来就放弃，回落到规则话术。"""
    scripts = []
    for line in text.splitlines():
        line = line.strip().lstrip("-•* 0123456789.")
        if "：" in line or ":" in line:
            label, _, content = line.replace("：", ":", 1).partition(":")
            if content.strip():
                scripts.append({"label": label.strip(), "text": content.strip()})
    return scripts[:3]
