# Linux + Xvfb environment for `make test-ui`: JDK, the IDE's packages from apt-packages.txt, and
# x11vnc/ffmpeg for the opt-in live view and recording
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
COPY apt-packages.txt /tmp/apt-packages.txt
RUN apt-get update && apt-get install -y --no-install-recommends \
      openjdk-21-jdk-headless git ca-certificates curl unzip procps x11vnc ffmpeg x11-utils \
      $(grep -v '^#' /tmp/apt-packages.txt) \
    && rm -rf /var/lib/apt/lists/*
COPY entrypoint.sh /usr/local/bin/e2e-entrypoint
ARG UID=501
ARG GID=20
RUN groupadd -f -g ${GID} -o dev && useradd -m -u ${UID} -g ${GID} -o dev
USER dev
ENV GRADLE_USER_HOME=/home/dev/.gradle
# lets the tests launch an IDE (they refuse to on a real desktop)
ENV E2E_IN_CONTAINER=1
RUN mkdir -p /home/dev/.gradle
ENTRYPOINT ["/usr/local/bin/e2e-entrypoint"]
