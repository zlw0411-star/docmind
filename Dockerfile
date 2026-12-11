# Stage 1: Build Spring AI 1.0 JAR
FROM maven:3.9.9-eclipse-temurin-17-alpine AS builder
WORKDIR /build
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B -DskipTests package

# Stage 2: Minimal JRE 17 runtime (tuned for 2C2G servers via JAVA_OPTS)
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
ENV TZ=Asia/Shanghai
ENV JAVA_OPTS="-Xms160m -Xmx320m -XX:+UseSerialGC -Djdk.httpclient.keepalive.timeout=15 -Djava.security.egd=file:/dev/./urandom"
COPY --from=builder /build/target/*.jar app.jar
RUN mkdir -p /app/data
VOLUME ["/app/data"]
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
