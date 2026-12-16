# Build: docker compose build api   (context: apps/api)
FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre
# Security updates published after the base image was built, and no Pebble service manager: the
# container runs one java process, and Pebble's Go binary carried standard-library advisories.
RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get upgrade -y --no-install-recommends \
    && rm -rf /var/lib/apt/lists/* /usr/bin/pebble \
    && useradd --system --uid 10001 carebridge \
    && mkdir -p /data/documents && chown carebridge /data/documents && chmod 700 /data/documents
WORKDIR /app
COPY --from=build /src/target/carebridge-api-*.jar app.jar
USER carebridge
# Content-addressed note storage (FileSystemDocumentStorage); mount a volume here.
ENV CAREBRIDGE_DOCUMENT_DIR=/data/documents
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
