from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, Field
from typing import Literal

from app.vision import VisionUnavailable, available, recognize, raw_size, validate_image

router = APIRouter(prefix="/ai", tags=["vision"])

MAX_IMAGE_BYTES = 5 * 1024 * 1024


class VisionRequest(BaseModel):
    """image 传 base64（不含 data URI 前缀），mime 例如 image/jpeg。"""

    image: str = Field(max_length=((MAX_IMAGE_BYTES + 2) // 3) * 4)
    mime: Literal["image/jpeg", "image/png", "image/webp", "image/gif"] = "image/jpeg"


@router.post("/vision")
def vision(req: VisionRequest):
    """图片识别自动发布（A3）。未配置多模态模型时如实返回 available=false。"""
    # Input validity is independent of provider configuration. Magic bytes alone
    # do not prove an image is decodable; verify and load bounded real content.
    size = raw_size(req.image)
    if size == 0:
        raise HTTPException(status_code=400, detail="图片数据无效")
    if size > MAX_IMAGE_BYTES:
        raise HTTPException(status_code=400, detail="图片超过 5MB，请压缩后再试")
    if not validate_image(req.image, req.mime):
        raise HTTPException(status_code=400, detail="图片格式、尺寸或 MIME 不匹配")
    if not available():
        return {
            "available": False,
            "mode": "none",
            "message": "图片识别需要配置多模态模型（VISION_BASE_URL / VISION_API_KEY / VISION_MODEL），"
                       "当前未配置，请手动填写商品信息",
        }

    try:
        result = recognize(req.image, req.mime)
    except VisionUnavailable as exc:
        return {"available": False, "mode": "none", "message": "图片识别暂时不可用"}

    if not any(result.get(key) for key in ("title", "category", "description")):
        return {"available": False, "mode": "none", "message": "模型未返回可靠商品信息，请手动填写"}
    return {"available": True, "mode": "api", **result,
            "message": "已根据图片预填，请核对后再发布"}
