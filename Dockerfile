# syntax=docker/dockerfile:1
# ---------- 构建层：Maven 在容器内编译，无需本地预打包 ----------
FROM maven:3.9-eclipse-temurin-17-alpine AS build
WORKDIR /build
COPY pom.xml .
# 缓存挂载让依赖只在首次构建时下载
RUN --mount=type=cache,target=/root/.m2 mvn -q dependency:go-offline || true
COPY src src
# 测试在 CI 跑（.github/workflows/ci.yml）；镜像构建不编译测试、不拉测试依赖
RUN --mount=type=cache,target=/root/.m2 mvn -q package -Dmaven.test.skip=true

# ---------- 运行层：非 root、无 curl（busybox wget 足够做健康检查） ----------
FROM eclipse-temurin:17-jre-alpine
LABEL org.opencontainers.image.title="ipback" \
      org.opencontainers.image.description="Self-hosted client IP service with full proxy-chain forensics"
RUN addgroup -S -g 1000 app && adduser -S -u 1000 -G app app
WORKDIR /app
COPY --from=build /build/target/ip-back-*.jar app.jar
USER app
EXPOSE 8081
HEALTHCHECK --interval=5s --timeout=3s --start-period=25s --retries=10 \
  CMD sh -c 'wget -q -O /dev/null "http://127.0.0.1:${SERVER_PORT:-8081}/healthz"' || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
