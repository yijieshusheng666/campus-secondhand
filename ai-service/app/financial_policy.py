"""Ground financial answers in executable product scope, not mutable RAG text.

A retrieved document or a model cannot grant real monetary functionality.
Admin-edited/imported financial documents remain stored, but may not be used as
answer evidence until reviewed in a release. Exact shipped fingerprints are
reviewable and deliberately do not replace administrator-authored entries.
"""
import hashlib
import json
import re
import unicodedata
from pathlib import Path

from app.retrieval import _is_followup

FINANCIAL_BOUNDARY = (
    "安全提示：本系统仅模拟交易状态，不接收、托管、冻结或转移真实资金，"
    "不发生真实付款、退款、放款或提现，不收取真实交易费用；"
    "没有提现门槛、手续费或到账时间承诺。请勿私下转账。"
)
# Include fee/payout paraphrases and search-hit facts, not just direct payment verbs.
FINANCE_TERMS = (
    "付款", "支付", "托管", "冻结", "退款", "放款", "提现", "到账", "转账", "担保",
    "资金", "收款", "货款", "手续费", "费用", "收费", "收钱", "付钱", "交钱", "要钱",
    "抽成", "佣金", "押金", "保证金", "定金", "结算", "余额", "现金", "扣款", "费率",
    "交易费", "成交费", "发布费", "上架费", "银行卡", "支付宝", "退钱", "打钱",
    "资金转移", "钱款", "钱是直接", "分账", "交费", "缴费", "付费", "扣费", "扣钱",
    "取款", "取钱", "钱取出来", "把钱取", "取出钱", "领款", "领钱", "微信零钱", "微信钱包",
    "平台给我多少钱", "withdraw", "payout", "cashout",
    "escrow", "payment", "refund", "banktransfer", "commission", "transactionfee",
)
# The answer to capability/fee questions is fixed by application behavior; no
# model and no KB editor can promise a withdrawal facility or a fee schedule.
CAPABILITY_TERMS = (
    "提现", "到账", "手续费", "费用", "收费", "抽成", "佣金", "费率",
    "交易费", "成交费", "发布费", "上架费", "银行卡", "支付宝", "交费", "缴费", "付费",
    "扣费", "扣钱", "交钱", "收钱", "付钱", "要钱", "取款", "取钱", "钱取出来",
    "把钱取", "取出钱", "领款", "领钱", "微信零钱", "微信钱包", "平台给我多少钱",
    "withdraw", "payout",
    "cashout", "commission", "transactionfee",
)
_REVIEWED = json.loads(Path(__file__).with_name("financial_evidence.json").read_text(encoding="utf-8"))


def _compact(text):
    text = unicodedata.normalize("NFKC", str(text or "")).lower()
    return re.sub(r"[\W_]+", "", text, flags=re.UNICODE)


def financial_text(text):
    normalized = _compact(text)
    return any(word in normalized for word in FINANCE_TERMS)


def _reviewed_hit(hit):
    digest = hashlib.sha256((hit.title + "\n" + hit.content).encode("utf-8")).hexdigest()
    return _REVIEWED.get(hit.id) == digest


def public_evidence(question, hits, history=None):
    """Return eligible sources, finance context, and deterministic capability answer flag.

    Only threshold-passing hits should be supplied here. A stale financial hit
    is ignored, not sent to the model/cited. A financial follow-up can be indirect
    (e.g. '那多久到账') or retrieve a financial claim from an ambiguous question.
    """
    last_user = next((str(row.get("content", "")) for row in reversed(history or [])
                      if row.get("role") == "user"), "")
    context = question + ("\n" + last_user if not financial_text(question) and _is_followup(question) else "")
    direct = financial_text(context)
    normalized = _compact(context)
    capability = any(word in normalized for word in CAPABILITY_TERMS)
    sensitive = lambda h: financial_text(h.title + "\n" + h.content)
    retrieved_finance = any(sensitive(h) for h in hits)
    eligible = [h for h in hits if not sensitive(h) or _reviewed_hit(h)]
    if capability:
        # Only cite retrieved, actually relevant reviewed financial policy excerpts;
        # the fixed boundary itself is the application rule, not an invented KB hit.
        eligible = [h for h in eligible if sensitive(h) and _reviewed_hit(h)
                    and any(word in _compact(h.title + "\n" + h.content) for word in CAPABILITY_TERMS)]
    elif direct:
        # A financial workflow should not extract unrelated material when the
        # relevant financial record was removed or is not trustworthy.
        eligible = [h for h in eligible if sensitive(h) and _reviewed_hit(h)]
    return eligible, direct or retrieved_finance, capability


class FinancialOutputGuard:
    """Only stream non-financial model text; financial answers use reviewed evidence.

    Detect words even across adjacent pieces and hold a short uncommitted tail.
    The caller replaces any started response with grounded extractive text on
    failure. No unreviewed financial passage is intentionally streamed.
    """
    def __init__(self):
        self.text = ""
        self.sent = 0
        self.retain = max(map(len, FINANCE_TERMS)) + 2

    def feed(self, text):
        self.text += text
        if financial_text(self.text):
            raise ValueError("Unexpected financial model output")
        end = max(self.sent, len(self.text) - self.retain)
        piece = self.text[self.sent:end]
        self.sent = end
        return piece

    def finish(self):
        piece = self.text[self.sent:]
        self.sent = len(self.text)
        return piece
