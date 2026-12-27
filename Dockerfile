# Image for Kodic, built from the finished fat JAR, so it holds the same kodic.jar as the release. Build it with
# `./gradlew shadowJar` first, then `docker build -t kodic .`. How to run it: docs/deployment.md "Docker".
#
# The base image is not pinned here on purpose: every build picks up the current security updates of Corretto and
# Amazon Linux. The workflows replace this FROM by its digest and label the image with it (release.yml for a release,
# rebuild-image.yml renews the image of the latest release when the digest changes).
FROM amazoncorretto:25-al2023-headless

ARG VERSION=dev

LABEL org.opencontainers.image.title="Kodic" \
      org.opencontainers.image.description="Passkey-only OpenID Connect provider" \
      org.opencontainers.image.source="https://github.com/nexus421/Kodic" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.version="$VERSION"

# Same paths as the systemd install. The data directory belongs to the fixed service user 10001, the JAR to root.
# /opt/kodic is created here because COPY --chmod would give a directory it creates the mode of the file, 0444, and
# the service user could not enter it.
RUN install -d -o 10001 -g 10001 -m 0700 /var/lib/kodic && install -d -m 0755 /opt/kodic
COPY --chmod=0444 build/libs/kodic.jar /opt/kodic/kodic.jar

USER 10001:10001
WORKDIR /var/lib/kodic
EXPOSE 8090

# Like deploy/kodic.service, without perf data the JVM itself writes nothing to /tmp. sqlite-jdbc does: it unpacks its
# native library there and loads it, so a tmpfs on /tmp needs exec. A command (check, recover=<username>, rotate-key)
# goes behind the image name.
ENTRYPOINT ["java", "-Xmx256m", "-XX:+ExitOnOutOfMemoryError", "-XX:-UsePerfData", "-jar", "/opt/kodic/kodic.jar", "config=/etc/kodic/config.json"]
