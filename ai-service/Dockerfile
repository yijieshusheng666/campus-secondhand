# Lightweight CPU-friendly AI service; explicitly opt in to dense embedding dependencies.
FROM python:3.11-slim
ARG ENABLE_DENSE_MODEL=false
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PIP_NO_CACHE_DIR=1 \
    HF_HOME=/app/data/hf TOKENIZERS_PARALLELISM=false EMB_FORCE_TFIDF=true
WORKDIR /app
COPY ai-service/requirements-prod.txt ai-service/requirements.txt ./
RUN pip install --no-cache-dir -r requirements-prod.txt && \
    if [ "$ENABLE_DENSE_MODEL" = "true" ]; then \
      pip install --no-cache-dir torch --index-url https://download.pytorch.org/whl/cpu && \
      pip install --no-cache-dir -r requirements.txt; \
    fi
COPY ai-service/app ./app
COPY ai-service/data/knowledge/rules.json ai-service/data/knowledge/guides.json ai-service/data/knowledge/faq.json ai-service/data/knowledge/campus.json ai-service/data/knowledge/reference.json ./data/knowledge/
RUN mkdir -p /app/data/index /app/data/metrics
EXPOSE 8000
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=4).close()"
# The startup file lock rejects multiple processes using the same index/knowledge volumes.
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--workers", "1", "--limit-concurrency", "24", "--timeout-keep-alive", "5"]
