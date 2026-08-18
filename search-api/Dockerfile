# Build context is the repo root (see docker-compose.yml) so this stage can
# resolve the `common` module dependency via the reactor build.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
COPY common common
COPY search-api search-api
COPY indexer-worker indexer-worker
RUN mvn -q -pl search-api -am package -DskipTests

FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
COPY --from=build /build/search-api/target/search-api.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
