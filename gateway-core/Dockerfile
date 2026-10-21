# ========== 构建阶段 ==========
FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /app

# 先拷贝 pom 文件，利用 Docker 层缓存
COPY pom.xml .
COPY gateway-common/pom.xml gateway-common/
COPY gateway-core/pom.xml gateway-core/

# 下载依赖（这一层会被缓存，除非 pom.xml 变化）
RUN mvn dependency:go-offline -B

# 拷贝源码并编译
COPY gateway-common/ gateway-common/
COPY gateway-core/ gateway-core/
RUN mvn package -pl gateway-common,gateway-core -am -DskipTests -B

# ========== 运行阶段 ==========
FROM eclipse-temurin:17-jre
WORKDIR /app

COPY --from=builder /app/gateway-core/target/gateway-core-1.0-SNAPSHOT.jar app.jar

EXPOSE 8080

# OTEL_AGENT_OPTS 用于可选挂载 OpenTelemetry javaagent：
#   -javaagent:/otel/opentelemetry-javaagent.jar
# 未提供时为空串，网关以内置的 no-op 埋点运行，不受影响。
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS:-} ${OTEL_AGENT_OPTS:-} -jar app.jar"]
