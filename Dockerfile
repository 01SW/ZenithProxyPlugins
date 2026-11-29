# syntax=docker/dockerfile:1.7

# ---- ZenithProxy release this image is built around -------------------------
ARG ZENITH_VERSION=3.8.2
ARG ZENITH_MC_VERSION=26.3.0

# ---- Stage 1: build all plugins from this repository -----------------------
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS plugin-build

WORKDIR /src
COPY . .

# Gradle needs a writable user home. The cache mount keeps retries cheap.
RUN --mount=type=cache,target=/root/.gradle \
    chmod +x scripts/build-all.sh plugins-src/*/gradlew \
 && for attempt in 1 2 3; do \
        echo "Gradle build attempt ${attempt}/3"; \
        if GRADLE_USER_HOME=/root/.gradle scripts/build-all.sh; then \
            break; \
        fi; \
        if [ "${attempt}" = "3" ]; then \
            echo "Gradle build failed after 3 attempts" >&2; \
            exit 1; \
        fi; \
        sleep 10; \
    done

RUN mkdir -p /out \
 && cp plugins-src/external-auth/build/libs/ZenithProxyExternalAuth-*.jar /out/ZenithProxyExternalAuth.jar \
 && cp plugins-src/raid-support/build/libs/RaidSupport-*.jar /out/RaidSupport.jar \
 && cp plugins-src/food-restock/build/libs/FoodRestock-*.jar /out/FoodRestock.jar

# ---- Stage 2: runtime ------------------------------------------------------
FROM --platform=$TARGETPLATFORM eclipse-temurin:25-jre-alpine-3.23

ARG TARGETARCH
ARG ZENITH_VERSION
ARG ZENITH_MC_VERSION
ARG ZENITH_LAUNCHER_TAG=launcher-v3
ARG ZENITH_JAR_SHA256=f18eca7ee9f7fc3dc606f6126cd30a01c077dcd1624b77a25a21d8194e21e20d

LABEL org.opencontainers.image.title="ZenithProxy + ZenithProxyPlugins" \
      org.opencontainers.image.description="ZenithProxy java channel with external-auth, raid-support, and food-restock bundled" \
      org.opencontainers.image.source="https://git.ws01.ltd/ws01/ZenithProxyPlugins" \
      org.opencontainers.image.licenses="AGPL-3.0"

RUN apk add --no-cache bash curl unzip

# Official Alpine launcher for the java channel. SHA-1s are published in
# launcher-v3/hashes.txt by the ZenithProxy project.
RUN set -eux; \
    case "$TARGETARCH" in \
        amd64) launcher_arch=amd64; launcher_sha1=d945add4a354d3967b1bd8d6ad88f83874f32515 ;; \
        arm64) launcher_arch=aarch64; launcher_sha1=b78d7bc76a83e4090b59bbc3ba96234329061498 ;; \
        *) echo "unsupported TARGETARCH: $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    mkdir -p /opt/zenith; \
    curl -fsSL --retry 3 -o /tmp/zenith-launcher.zip \
        "https://github.com/rfresh2/ZenithProxy/releases/download/${ZENITH_LAUNCHER_TAG}/ZenithProxy-launcher-alpine-${launcher_arch}.zip"; \
    unzip -q /tmp/zenith-launcher.zip -d /opt/zenith; \
    echo "${launcher_sha1}  /opt/zenith/launch" | sha1sum -c -; \
    chmod 0755 /opt/zenith/launch; \
    rm -f /tmp/zenith-launcher.zip

# Bake the exact proxy jar so container starts never download it.
RUN set -eux; \
    mkdir -p /opt/zenith/launcher; \
    curl -fsSL --retry 3 -o /opt/zenith/launcher/ZenithProxy.jar \
        "https://github.com/rfresh2/ZenithProxy/releases/download/${ZENITH_VERSION}%2Bjava.${ZENITH_MC_VERSION}/ZenithProxy.jar"; \
    if [ -n "$ZENITH_JAR_SHA256" ]; then \
        echo "${ZENITH_JAR_SHA256}  /opt/zenith/launcher/ZenithProxy.jar" | sha256sum -c -; \
    fi

COPY docker/launch_config.json /tmp/launch_config.json
RUN sed -e "s/@ZENITH_VERSION@/${ZENITH_VERSION}/g" \
        -e "s/@ZENITH_MC_VERSION@/${ZENITH_MC_VERSION}/g" \
        /tmp/launch_config.json > /opt/zenith/launch_config.json \
 && rm -f /tmp/launch_config.json

COPY --from=plugin-build /out/ZenithProxyExternalAuth.jar /opt/zenith/plugins/
COPY --from=plugin-build /out/RaidSupport.jar /opt/zenith/plugins/
COPY --from=plugin-build /out/FoodRestock.jar /opt/zenith/plugins/
COPY docker/entrypoint.sh /usr/local/bin/zenith-entrypoint
COPY docker/NOTICE /opt/zenith/NOTICE
COPY plugins-src/external-auth/LICENSE /opt/zenith/LICENSE

RUN chmod 0755 /usr/local/bin/zenith-entrypoint \
 && chmod 0644 /opt/zenith/NOTICE /opt/zenith/LICENSE \
 && mkdir -p /opt/ZenithProxy

WORKDIR /opt/ZenithProxy
VOLUME ["/opt/ZenithProxy"]
EXPOSE 25565

ENV ZENITH_PLATFORM=java \
    ZENITH_MC_VERSION=${ZENITH_MC_VERSION} \
    ZP_BUNDLED_MC_VERSION=${ZENITH_MC_VERSION}

ENTRYPOINT ["/usr/local/bin/zenith-entrypoint"]
CMD ["--unattended", "--env-config"]
