# Test-only image: build native-client/Emulator.Dockerfile (API36) first.
FROM glasshaven/compose-android-emulator:api36-0.1.0
USER root
RUN sdkmanager 'system-images;android-36;android-tv;x86_64'
ENV ANDROID_API=36
ENV ANDROID_SYSTEM_IMAGE=android-tv
