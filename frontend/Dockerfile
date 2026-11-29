FROM node:24-alpine AS build
WORKDIR /app
COPY frontend/package*.json ./
RUN npm install --registry=https://registry.npmmirror.com
COPY frontend/ .
# 备案联系邮箱（开源仓库不带真实值，自部署时经 compose build args / .env 注入）
ARG VITE_BAIAN_CONTACT_EMAIL=
ENV VITE_BAIAN_CONTACT_EMAIL=$VITE_BAIAN_CONTACT_EMAIL
RUN npm run build

FROM nginx:alpine
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80 443
