# syntax=docker/dockerfile:1.7

FROM maven:3.10.0-eclipse-temurin-27 AS builder
WORKDIR /app

# 构建走阿里云 Maven 镜像：容器里从 Maven Central 拉 Spring AI 全家桶非常慢
COPY scripts/maven-aliyun-settings.xml /root/.m2/settings.xml
COPY pom.xml .
COPY src src
# 缓存挂到 /root/.m2/repository（不要挂 /root/.m2，否则会把上面的 settings.xml 盖掉）
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -B --no-transfer-progress -Dmaven.wagon.http.retryHandler.count=3 package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app

# 健康检查需要 curl；运行时镜像默认不保证包含它
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# 以非 root 用户运行，并预先创建 H2 数据目录与文件工具工作目录
RUN groupadd --system kbqa \
    && useradd --system --gid kbqa --home-dir /app kbqa \
    && mkdir -p /app/data /app/workspace \
    && chown -R kbqa:kbqa /app

COPY --from=builder --chown=kbqa:kbqa /app/target/*.jar app.jar
USER kbqa
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
