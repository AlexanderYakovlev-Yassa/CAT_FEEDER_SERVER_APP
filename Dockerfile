# Multi-stage Dockerfile for Cat Feeder Server

# Stage 1: Build the application
FROM maven:3.9-eclipse-temurin-21-alpine AS build

WORKDIR /app

# Git metadata passed from CI as build arguments
ARG GIT_BRANCH=unknown
ARG GIT_COMMIT=unknown
ARG GIT_COMMIT_TIME=unknown

# Copy pom.xml and download dependencies (for better caching)
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source code and build (run all unit tests; skip DB-dependent Spring context test)
COPY src ./src
RUN mvn clean package -Dtest='!FeederServerApplicationTests'

# Overwrite git.properties with values from build args
RUN mkdir -p target/classes && \
    printf 'git.branch=%s\ngit.commit.id.abbrev=%s\ngit.commit.time=%s\n' \
    "${GIT_BRANCH}" "${GIT_COMMIT}" "${GIT_COMMIT_TIME}" \
    > target/classes/git.properties && \
    # Re-package the JAR with the updated git.properties
    cd target && \
    jar uf feeder-server-*.jar -C classes git.properties

# Stage 2: Create the runtime image
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Create a non-root user to run the application
RUN addgroup -S spring && adduser -S spring -G spring

# Install FFmpeg (required for IP camera recording via RTSP)
RUN apk add --no-cache ffmpeg

# Copy the built JAR from build stage
COPY --from=build /app/target/feeder-server-*.jar app.jar

# Create the default camera recordings directory and give the app user access.
# The actual path is configured via CAM_0_STORAGE_PATH / camera.cameras[N].storage-path.
# Mount a host volume or named volume over /var/cam-recordings in production.
RUN mkdir -p /var/cam-recordings && \
    chown -R spring:spring /app /var/cam-recordings

# Switch to non-root user
USER spring:spring

# Expose the application port
EXPOSE 8080

# Health check
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
  CMD wget --no-verbose --tries=1 --spider http://localhost:8080/feeder-service/api/actuator/health || exit 1

# Set JVM options for containerized environment
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=50.0"

# Activate the production Spring profile
ENV SPRING_PROFILES_ACTIVE=prod

# Run the application
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -Djava.security.egd=file:/dev/./urandom -jar app.jar"]

