FROM node:22.21.1-bookworm-slim AS build
WORKDIR /app
COPY package*.json ./
RUN npm ci
COPY angular.json tsconfig.json ./
COPY src src
RUN npm run build
FROM nginx:1.28.0-alpine
COPY --from=build /app/dist/brokerage/browser /usr/share/nginx/html
