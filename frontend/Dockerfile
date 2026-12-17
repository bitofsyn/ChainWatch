FROM node:25-alpine AS build
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY . .
RUN npm run build

FROM nginx:1.30-alpine

# 기반 이미지에 아직 들어가지 않은 OS 보안 패치를 적용한다. 이 층은 캐시되므로,
# 보안 점검(Trivy)이 OS 패키지 취약점을 찾으면 날짜를 바꿔 다시 받는다.
ARG OS_PATCH_DATE=2026-12-17
RUN echo "OS patches: $OS_PATCH_DATE" && apk upgrade --no-cache

COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html

# root 로 실행하지 않는다. Docker 는 컨테이너 안에서 일반 사용자도 80 포트를 열 수 있게 한다.
RUN sed -i -e 's#^pid .*#pid /tmp/nginx.pid;#' -e '/^user /d' /etc/nginx/nginx.conf \
    && chown -R nginx:nginx /var/cache/nginx
USER nginx

EXPOSE 80

# nginx는 IPv4(listen 80)만 바인딩하므로 localhost(::1 우선 해석) 대신 127.0.0.1을 쓴다.
HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1/ || exit 1
