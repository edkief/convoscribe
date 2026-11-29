# The sync server image. Build context is server/ (see .k8s-build.yaml):
#   docker build -t convoscribe-server server
# Configuration is environment variables only; see README.md.

ARG NODE_IMAGE=node:24-alpine
# sherpa-onnx's browser ASR runtime for the Record page (#164), prebuilt by
# `bash scripts/build-images.sh --push sherpa-wasm`; print the reference with
# --print-sherpa-wasm-image. Its version is SHERPA_WASM_VERSION in
# src/app/(web)/_components/record/asr-catalog.ts.
ARG SHERPA_WASM_IMAGE=registry.kieffer.me/convoscribe-sherpa-wasm:1.13.8-emsdk4.0.23

FROM ${SHERPA_WASM_IMAGE} AS sherpa-wasm

FROM ${NODE_IMAGE} AS build
# Keep in step with "packageManager" in package.json.
RUN npm install --global --silent pnpm@12.15.0
WORKDIR /app
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml .npmrc ./
RUN pnpm install --frozen-lockfile
COPY . .
# The same gate as scripts/server-gate.sh: no image from a failing tree.
RUN pnpm check && pnpm build

FROM ${NODE_IMAGE}
WORKDIR /app
ENV NODE_ENV=production \
    HOSTNAME=0.0.0.0 \
    PORT=3000 \
    NODE_OPTIONS=--import=/app/http-timeouts.mjs
COPY --from=build --chown=node:node /app/.next/standalone ./
COPY --from=build --chown=node:node /app/.next/static ./.next/static
# Static files the standalone server serves from public/: the service worker
# (#177), and the speech runtime from its own image.
COPY --from=build --chown=node:node /app/public ./public
COPY --from=sherpa-wasm --chown=node:node /sherpa-onnx-wasm/ ./public/sherpa-onnx/1.13.8/
# Applied on startup by src/instrumentation.ts.
COPY --from=build --chown=node:node /app/drizzle ./drizzle
# Lets long recordings upload to /api/ai/v1/asr (#93); see the file.
COPY --from=build --chown=node:node /app/http-timeouts.mjs ./
USER node
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1:3000/api/health || exit 1
CMD ["node", "server.js"]
