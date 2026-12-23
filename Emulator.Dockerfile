# Build compose/Dockerfile as glasshaven/compose-android-build:0.1.0 first.
FROM glasshaven/compose-android-build:0.1.0

RUN apt-get update && apt-get install -y --no-install-recommends \
    libasound2t64 libnss3 libx11-6 libxcb1 libxcomposite1 libxcursor1 \
    libxdamage1 libxi6 libxrandr2 libxtst6 libpulse0 libglu1-mesa \
    && rm -rf /var/lib/apt/lists/*
ARG ANDROID_API=36
RUN case "$ANDROID_API" in 30|36) ;; *) exit 1 ;; esac \
    && sdkmanager 'emulator' "system-images;android-${ANDROID_API};google_apis;x86_64"
ENV ANDROID_API=${ANDROID_API}
ENV PATH="/opt/android-sdk/emulator:${PATH}"
ENV ANDROID_AVD_HOME=/tmp/glasshaven-avd
# Mount a tracked compose/scripts/*-emulator.sh harness as /runner.sh.
# No dashboard/Tauri setup entrypoint is part of the standalone test image.
ENTRYPOINT ["/bin/sh"]
