# Build from repository root: docker build --platform linux/amd64 -f deploy/altare/Dockerfile .
FROM maven:3.9-eclipse-temurin-17 AS java-build
WORKDIR /src
COPY demo1/pom.xml ./
COPY demo1/src ./src
RUN mvn -B clean verify

FROM node:22-alpine AS web-build
WORKDIR /src
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM python:3.11-slim-bookworm
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PIP_NO_CACHE_DIR=1 TZ=Asia/Shanghai
RUN apt-get update && apt-get install -y --no-install-recommends \
    openjdk-17-jre-headless nginx tini util-linux ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -g 10001 campus && useradd -u 10001 -g campus -M -s /usr/sbin/nologin campus
WORKDIR /opt/secondhand
COPY ai-service/requirements-prod.txt ./
RUN pip install --no-cache-dir -r requirements-prod.txt
COPY ai-service/app ./ai/app
COPY ai-service/data/knowledge/rules.json ai-service/data/knowledge/guides.json ai-service/data/knowledge/faq.json ai-service/data/knowledge/campus.json ai-service/data/knowledge/reference.json ./knowledge-seed/
COPY --from=java-build /src/target/*.jar ./app.jar
COPY --from=web-build /src/dist /usr/share/nginx/html
COPY deploy/nginx/nginx.conf deploy/nginx/docker-http.conf deploy/nginx/security-headers.conf ./nginx-source/
COPY deploy/altare/runtime.py deploy/altare/entrypoint.sh ./
RUN chmod 0555 /opt/secondhand/entrypoint.sh \
    && install -d -m 0700 -o campus -g campus /data /run/secondhand /tmp/nginx
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=8s --start-period=120s --retries=4 \
    CMD curl -fsS http://127.0.0.1:8080/healthz >/dev/null || exit 1
ENTRYPOINT ["/usr/bin/tini", "--"]
CMD ["/opt/secondhand/entrypoint.sh"]
