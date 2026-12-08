# syntax=docker/dockerfile:1
# Build from the repository root:  docker build -f receiver-sim/Dockerfile .

FROM eclipse-temurin:21.0.13_9-jdk-alpine AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY dakiya-server/pom.xml dakiya-server/
COPY receiver-sim/pom.xml receiver-sim/
COPY receiver-sim/src receiver-sim/src
RUN --mount=type=cache,target=/root/.m2 \
    sh ./mvnw -B -q -pl receiver-sim -am -DskipTests package \
 && cp receiver-sim/target/receiver-sim-*.jar /app.jar

FROM eclipse-temurin:21.0.13_9-jre-alpine
RUN addgroup -S sim && adduser -S sim -G sim
WORKDIR /app
COPY --from=build /app.jar /app/app.jar
USER sim
EXPOSE 9090
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/app/app.jar"]
