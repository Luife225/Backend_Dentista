# =========================================================================================
# CORONYX BACKEND — MULTI-STAGE DOCKERFILE OPTIMIZADO PARA NUBE / RAILWAY (Java 21 Alpine)
# Reduce huella de imagen (~210 MB vs ~650 MB Nixpacks) y acota RAM JVM con MaxRAMPercentage.
# =========================================================================================
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -q dependency:go-offline -B

COPY src src
COPY corovoz_python/knowledge.tsv corovoz_python/knowledge.tsv
RUN ./mvnw -q clean package -DskipTests -B

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN addgroup -S coronyx && adduser -S coronyx -G coronyx \
    && mkdir -p /data/storage && chown -R coronyx:coronyx /data /app

COPY --from=build /workspace/target/*.jar /app/app.jar

ENV PORT=8081 \
    CORONYX_STORAGE_PATH=/data/storage \
    COROVOZ_PYTHON_AUTOSTART=false \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=72.0 -XX:+UseG1GC -XX:+UseStringDeduplication -Xss512k -Djava.security.egd=file:/dev/./urandom"

USER coronyx
EXPOSE 8081

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
