FROM node:22-alpine AS build
WORKDIR /build
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM nginx:1.28-alpine
COPY deploy/nginx/nginx.conf /etc/nginx/nginx.conf
COPY deploy/nginx/docker-http.conf /etc/nginx/conf.d/site.conf
COPY deploy/nginx/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY --from=build /build/dist /usr/share/nginx/html
# No development server or Node runtime in the deployed image.
RUN rm -f /etc/nginx/conf.d/default.conf && mkdir -p /tmp/nginx /etc/nginx/tls && chown -R nginx:nginx /tmp/nginx
USER nginx
EXPOSE 8080 8443
ENTRYPOINT ["nginx", "-g", "daemon off;"]
