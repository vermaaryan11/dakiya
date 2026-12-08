# syntax=docker/dockerfile:1
# Build from the repository root:  docker build -f dakiya-server/Dockerfile .

# ---- Stage 1: build the jar with the Maven wrapper ----
FROM eclipse-temurin:21.0.13_9-jdk-alpine AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY dakiya-server/pom.xml dakiya-server/
COPY receiver-sim/pom.xml receiver-sim/
COPY dakiya-server/src dakiya-server/src
RUN --mount=type=cache,target=/root/.m2 \
    sh ./mvnw -B -q -pl dakiya-server -am -DskipTests package \
 && cp dakiya-server/target/dakiya-server-*.jar /app.jar

# ---- Stage 2: small runtime image, non-root user ----
FROM eclipse-temurin:21.0.13_9-jre-alpine
RUN addgroup -S dakiya && adduser -S dakiya -G dakiya
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER dakiya
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/app.jar"]
