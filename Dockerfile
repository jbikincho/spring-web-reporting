FROM eclipse-temurin:25-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY report-server/pom.xml report-server/
RUN ./mvnw -B -q dependency:go-offline
COPY report-server/src report-server/src
# Tests need Docker, so they run in CI and not while the image is built.
RUN ./mvnw -B -q package -DskipTests

FROM eclipse-temurin:25-jre
# curl is used by the health check in docker-compose.yml.
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
RUN useradd --system --no-create-home report
WORKDIR /app
COPY --from=build /build/report-server/target/report-server.jar app.jar
USER report
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
