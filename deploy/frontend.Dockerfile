FROM node:22-alpine AS build
WORKDIR /source
COPY allinonestocks-front/package*.json ./
RUN npm ci --no-audit --no-fund
COPY allinonestocks-front/index.html allinonestocks-front/*.js allinonestocks-front/*.ts allinonestocks-front/tsconfig*.json ./
COPY allinonestocks-front/src ./src
COPY allinonestocks-front/public ./public
RUN npm run build

FROM nginx:1.28-alpine
COPY deploy/nginx.conf /etc/nginx/nginx.conf
COPY --from=build /source/dist /usr/share/nginx/html
USER nginx
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --retries=6 CMD wget -q -O /dev/null http://127.0.0.1:8080/ || exit 1
ENTRYPOINT ["nginx", "-g", "daemon off;"]
