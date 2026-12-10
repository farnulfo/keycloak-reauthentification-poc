FROM node:22.21.1-bookworm-slim AS build
WORKDIR /app
COPY package*.json ./
ARG BUILD_PROXY_HOST
ARG BUILD_PROXY_PORT=8080
ARG BUILD_USE_NPMRC=0
RUN --mount=type=secret,id=npmrc \
    set -e; \
    set --; \
    if [ "$BUILD_USE_NPMRC" = 1 ]; then \
      test -s /run/secrets/npmrc; \
      set -- --userconfig=/run/secrets/npmrc; \
    fi; \
    if [ -n "$BUILD_PROXY_HOST" ]; then \
      proxy="http://${BUILD_PROXY_HOST}:${BUILD_PROXY_PORT}"; \
      set -- "$@" --proxy="$proxy" --https-proxy="$proxy" --loglevel=http; \
    fi; \
    npm ci "$@"
COPY angular.json tsconfig.json ./
COPY src src
RUN npm run build
FROM nginx:1.28.0-alpine
COPY --from=build /app/dist/brokerage/browser /usr/share/nginx/html
