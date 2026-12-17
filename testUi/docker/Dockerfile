# Linux + Xvfb environment for `make test-ui`: JDK, X server, fonts, the IDE's native GUI libraries,
# and x11vnc/ffmpeg for the opt-in live view and recording
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
      openjdk-21-jdk-headless git ca-certificates curl unzip procps \
      xvfb xauth fontconfig fonts-dejavu-core x11vnc ffmpeg x11-utils \
      libxext6 libxrender1 libxtst6 libxi6 libxrandr2 libxcomposite1 libxdamage1 libxkbcommon0 \
      libfreetype6 libnss3 libgbm1 libdrm2 libasound2t64 libatk-bridge2.0-0t64 libcups2t64 libgtk-3-0t64 \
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
