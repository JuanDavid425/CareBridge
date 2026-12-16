# Build: docker build -t carebridge-web apps/web
FROM node:22-slim AS build
WORKDIR /src
RUN npm install -g pnpm@10.12.1
COPY package.json ./
RUN pnpm install --no-frozen-lockfile
COPY . .
RUN pnpm build

FROM nginxinc/nginx-unprivileged:1.29-alpine
# API_URL: the API's private address, e.g. http://carebridge-demo-api:8080 (no trailing slash).
ENV PORT=8080 API_URL=http://api:8080 NGINX_ENVSUBST_FILTER="^(API_URL|PORT)$"
COPY deploy/default.conf.template /etc/nginx/templates/default.conf.template
COPY deploy/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --from=build /src/dist /usr/share/nginx/html
# The base image already runs as nginx (uid 101); stated here so scanners and reviewers see it.
USER 101
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1:${PORT}/healthz || exit 1
