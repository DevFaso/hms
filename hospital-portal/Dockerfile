# Multi-stage Dockerfile for Hospital Portal (Angular)
# Cache-bust 2026-04-29: Railway dev/prod frontend services were replaying
# cached layers from a prior misconfig where they built the backend
# Dockerfile. Updating the first instruction below invalidates BuildKit's
# content-addressable cache for every subsequent layer, forcing a clean
# rebuild against this (correct) frontend Dockerfile.
# Build stage
FROM node:24-alpine@sha256:c20202e30389495313c0525dea9595a486ff2b09dda6bdf40bf95706e2498a54 AS build

WORKDIR /app

# Copy package files first (better layer caching)
COPY package*.json ./

# Install dependencies
RUN npm ci

# Copy source code
COPY . .

# Build for production by default. Per-environment Railway services MUST set
# BUILD_CONFIG as a Service Variable so it is exposed at build time:
#   hms-frontend-dev  → BUILD_CONFIG=dev
#   hms-frontend-prod → BUILD_CONFIG=production (or unset)
# A wrong BUILD_CONFIG ships dev with environment.prod.ts, which routes
# Faro RUM to the prod collector and tags traffic as `production`.
ARG BUILD_CONFIG=production
RUN echo ">>> Building hospital-portal with --configuration=${BUILD_CONFIG}" \
 && npm run build -- --configuration ${BUILD_CONFIG}

# The CSP allows the built index.html's inline scripts by hash, so the hashes
# are taken from THIS build's output (see nginx/security-headers.conf).
RUN node scripts/write-csp-script-hashes.mjs dist/hospital-portal/browser/index.html \
      nginx/security-headers.conf /app/security-headers.conf

# Runtime stage — nginx to serve static files
FROM nginx:alpine@sha256:7fc0fb4af7bf006aeb31aea88069976060f8f0a0a86b667126742cc17f4e31ae

# Remove default nginx config
RUN rm /etc/nginx/conf.d/default.conf

# Copy custom nginx config as a template
COPY nginx.conf /etc/nginx/nginx.conf.template

# Security headers shared by every nginx location (CSP hashes filled in above)
COPY --from=build /app/security-headers.conf /etc/nginx/security-headers.conf

# QA D4800: the edge's client address, opt-in (PORTAL_TRUST_EDGE_REAL_IP=true at start).
RUN mkdir -p /etc/nginx/edge-real-ip.d
COPY nginx/edge-real-ip.conf /etc/nginx/edge-real-ip.conf.optin

# Copy built Angular app
COPY --from=build /app/dist/hospital-portal/browser /usr/share/nginx/html

EXPOSE 80

# At runtime, substitute placeholders in nginx config, then start nginx
CMD ["sh", "-c", "export PORT=${PORT:-80} && export API_BASE_URL=${API_BASE_URL:-http://localhost:8081} && RAW_RESOLVER=$(grep -m1 '^nameserver' /etc/resolv.conf | awk '{print $2}' || echo '8.8.8.8') && if echo \"$RAW_RESOLVER\" | grep -q ':'; then RAW_RESOLVER=\"[$RAW_RESOLVER]\"; fi && export NGINX_RESOLVER=${NGINX_RESOLVER:-$RAW_RESOLVER} && rm -f /etc/nginx/edge-real-ip.d/*.conf && if [ \"${PORTAL_TRUST_EDGE_REAL_IP:-false}\" = true ]; then cp /etc/nginx/edge-real-ip.conf.optin /etc/nginx/edge-real-ip.d/edge-real-ip.conf; fi && sed -e \"s|__PORT__|$PORT|g\" -e \"s|__API_BASE_URL__|$API_BASE_URL|g\" -e \"s|__NGINX_RESOLVER__|$NGINX_RESOLVER|g\" /etc/nginx/nginx.conf.template > /etc/nginx/nginx.conf && echo \"Starting nginx on port $PORT → API=$API_BASE_URL → resolver=$NGINX_RESOLVER → edge real IP=${PORTAL_TRUST_EDGE_REAL_IP:-false}\" && nginx -g 'daemon off;'"]
