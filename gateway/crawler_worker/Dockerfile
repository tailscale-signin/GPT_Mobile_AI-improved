# The local installer builds each approved profile separately.
FROM node:22-bookworm-slim@sha256:c88745c2d38bc82ba20d2bdfdb18423b1d2b8968dbcfc6dbae140044ed14b31e AS reader
WORKDIR /reader
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund

FROM python:3.12-slim-bookworm@sha256:632b142d1919e68b62ff253ce73cec78dc0ea7ae7809f096f50e36311ac3d0b2 AS pillow-builder
RUN apt-get update && apt-get install -y --no-install-recommends build-essential libjpeg62-turbo-dev zlib1g-dev libfreetype6-dev libwebp-dev libtiff-dev liblcms2-dev libopenjp2-7-dev \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY pillow-build.lock build_pillow.py ./
RUN pip install --require-hashes --only-binary=:all: -r pillow-build.lock \
    && CC=gcc CXX=g++ python build_pillow.py --wheel-dir /wheels --install

FROM python:3.12-slim-bookworm@sha256:632b142d1919e68b62ff253ce73cec78dc0ea7ae7809f096f50e36311ac3d0b2 AS base
WORKDIR /app
COPY worker.py NOTICE.md ./
ENV HOME=/tmp HF_HUB_OFFLINE=1 OMP_NUM_THREADS=1 OPENBLAS_NUM_THREADS=1 \
    LITELLM_LOCAL_MODEL_COST_MAP=True CRAWL4_AI_BASE_DIRECTORY=/tmp \
    CRAWLEE_STORAGE_DIR=/tmp/crawlee CRAWLEE_PURGE_ON_START=true
ENTRYPOINT ["python", "-I", "-B", "/app/worker.py"]

FROM base AS documents
COPY --from=pillow-builder /wheels/ /wheels/
COPY documents.lock ./
RUN apt-get update && apt-get install -y --no-install-recommends poppler-utils tesseract-ocr tesseract-ocr-eng libgomp1 libjpeg62-turbo libfreetype6 libwebp7 libwebpdemux2 libwebpmux3 libtiff6 liblcms2-2 libopenjp2-7 \
    && rm -rf /var/lib/apt/lists/* \
    && pip install --no-deps --no-cache-dir /wheels/*.whl && rm -rf /wheels \
    && pip install --require-hashes --no-cache-dir --only-binary=:all: -r documents.lock \
    && pip check && pip freeze --all > /app/versions.lock
USER 65534:65534

FROM base AS browser
COPY browser.lock ./
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/browsers
RUN pip install --require-hashes --no-cache-dir --only-binary=:all: -r browser.lock \
    && pip check && pip freeze --all > /app/versions.lock \
    && python -m playwright install --with-deps --only-shell chromium \
    && rm -rf /var/lib/apt/lists/*
USER 65534:65534

FROM base AS core
COPY --from=reader /usr/local/bin/node /usr/local/bin/node
COPY --from=reader /reader/node_modules ./node_modules
COPY --from=reader /reader/package-lock.json ./
COPY --from=pillow-builder /wheels/ /wheels/
COPY core.lock article.cjs ./
RUN apt-get update && apt-get install -y --no-install-recommends libstdc++6 libgomp1 libjpeg62-turbo libfreetype6 libwebp7 libwebpdemux2 libwebpmux3 libtiff6 liblcms2-2 libopenjp2-7 \
    && rm -rf /var/lib/apt/lists/* \
    && pip install --no-deps --no-cache-dir /wheels/*.whl && rm -rf /wheels \
    && pip install --require-hashes --no-cache-dir --only-binary=:all: -r core.lock \
    && pip check && pip freeze --all > /app/versions.lock
USER 65534:65534
