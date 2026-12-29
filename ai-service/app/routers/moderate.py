from fastapi import APIRouter
from pydantic import BaseModel, Field

from app.llm import llm
from app.prompts import prompt_data
from app.moderation import LEVEL_BLOCK, LEVEL_OK, LEVEL_WARN, moderate

router = APIRouter(prefix="/ai", tags=["moderate"])


class ModerateRequest(BaseModel):
    title: str = Field(default="", max_length=100)
    description: str = Field(default="", max_length=2000)


@router.post("/moderate")
def moderate_content(req: ModerateRequest):
    """内容风控：规则层永远可用，配了 LLM 再叠加一次模型判断。"""
    result = moderate(req.title, req.description)
    mode = "rule"
    review_required = result["level"] != LEVEL_OK or not llm.available()

    if llm.available():
        try:
            verdict = _llm_check(req.title, req.description)
            mode = "api"
            review_required = verdict != LEVEL_OK or result["level"] != LEVEL_OK
            if verdict == LEVEL_BLOCK and result["level"] != LEVEL_BLOCK:
                result["level"] = LEVEL_BLOCK
                result["message"] = "模型判断这段描述可能涉及违规内容，请修改后再发布"
            elif verdict == LEVEL_WARN and result["level"] == LEVEL_OK:
                result["level"] = LEVEL_WARN
                result["message"] = "模型判断这段描述可能有风险，请检查后再发布"
        except Exception:
            review_required = True
            if result["level"] == LEVEL_OK:
                result["level"] = LEVEL_WARN
                result["message"] = "模型审核暂不可用，需人工审核"

    return {**result, "mode": mode, "reviewRequired": review_required}


def _llm_check(title: str, description: str) -> str:
    """严格等级协议，模棱两可的答复必须转人工审核。"""
    from app.prompts import MODERATE_QA
    answer = llm.generate(MODERATE_QA.format(title=prompt_data(title), description=prompt_data(description)), purpose="moderate")
    lowered = answer.strip().lower()
    if lowered in {LEVEL_BLOCK, LEVEL_WARN, LEVEL_OK}:
        return lowered
    return LEVEL_WARN
