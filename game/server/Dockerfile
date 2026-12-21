# Runtime image for the Pixel Grid room server.
# CI builds the fat jar first with `sbt server/assembly` (see .github/workflows/deploy-fly.yml).
FROM eclipse-temurin:21-jre

WORKDIR /app
COPY game/server/target/pixel-grid-server.jar /app/pixel-grid-server.jar

ENV SCALA_PORT=8080
# The deploy workflow passes the tested commit SHA as a build argument; /healthz reports it.
ARG PIXEL_GRID_BUILD=unknown
ENV PIXEL_GRID_BUILD=$PIXEL_GRID_BUILD
EXPOSE 8080

# The Fly machine is 256 MB; keep heap and metaspace inside that limit.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:MaxMetaspaceSize=96m", "-XX:+UseSerialGC", "-jar", "/app/pixel-grid-server.jar"]
