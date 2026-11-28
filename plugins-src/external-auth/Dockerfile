# syntax=docker/dockerfile:1.7

# ---- ZenithProxy release this image is built around -------------------------
# ZENITH_MC_VERSION must match the `mc` property in gradle.properties: the
# plugin jar is compiled against that version and declares it in its metadata.
# ZENITH_VERSION is the numeric part of a `+java.<mc>` release tag, e.g. 3.8.0:
#   https://github.com/rfresh2/ZenithProxy/releases
ARG ZENITH_VERSION=3.8.0
ARG ZENITH_MC_VERSION=26.3.0

# ---- Stage 1: build the plugin from this repository -------------------------
# Build on the native platform so cross-building the runtime image does not run
# Gradle under QEMU. The resulting jar is platform independent.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS plugin-build

WORKDIR /src
COPY . .
# The Maven hosts occasionally drop a TLS handshake on a fresh dependency
# download. Retry the whole build; the Gradle cache mount makes retries cheap.
RUN --mount=type=cache,target=/root/.gradle \
    chmod +x gradlew \
 && for attempt in 1 2 3; do \
        echo "Gradle build attempt ${attempt}/3"; \
        if ./gradlew --no-daemon --console=plain build; then \
            break; \
        fi; \
        if [ "${attempt}" = "3" ]; then \
            echo "Gradle build failed after 3 attempts" >&2; \
            exit 1; \
        fi; \
        sleep 10; \
    done
RUN mkdir -p /out \
 && cp build/libs/ZenithProxyExternalAuth-*.jar /out/ZenithProxyExternalAuth.jar

# ---- Stage 2: runtime ------------------------------------------------------
# The `java` release channel is required for plugins. The official Alpine image
# is also Java-based; the launcher binary below is the official Alpine one.
FROM --platform=$TARGETPLATFORM eclipse-temurin:25-jre-alpine-3.23

ARG TARGETARCH
ARG ZENITH_VERSION
ARG ZENITH_MC_VERSION
ARG ZENITH_LAUNCHER_TAG=launcher-v3
# SHA-256 of ZenithProxy.jar for ZENITH_VERSION. Bump it when bumping the
# version, or pass an empty value to skip verification.
ARG ZENITH_JAR_SHA256=217d17fd14025d11be2c7321ae6b0baf7213ee47ad435ce9180e2921d602ceba

LABEL org.opencontainers.image.title="ZenithProxy + ZenithProxyExternalAuth" \
      org.opencontainers.image.description="ZenithProxy (java channel) with the external-auth plugin bundled and pre-seeded" \
      org.opencontainers.image.source="https://git.ws01.ltd/ws01/ZenithProxyExternalAuth" \
      org.opencontainers.image.licenses="AGPL-3.0"

# bash: required by the official launcher
# curl/unzip: used while building the image, and handy for debugging
RUN apk add --no-cache bash curl unzip

# The launcher binary. Its SHA-1 is published in launcher-v3/hashes.txt.
# The image's own files live outside /opt/ZenithProxy so that they survive an
# empty bind mount; the entrypoint copies them into the runtime directory.
RUN set -eux; \
    case "$TARGETARCH" in \
        amd64) launcher_arch=amd64; launcher_sha1=3a78f3a20236e01f7c9e5a2de79175c892466561 ;; \
        arm64) launcher_arch=aarch64; launcher_sha1=bb328122cf2ae99de5ed1546fccd036ea80a1e5b ;; \
        *) echo "unsupported TARGETARCH: $TARGETARCH" >&2; exit 1 ;; \
    esac; \
    mkdir -p /opt/zenith; \
    curl -fsSL --retry 3 -o /tmp/zenith-launcher.zip \
        "https://github.com/rfresh2/ZenithProxy/releases/download/${ZENITH_LAUNCHER_TAG}/ZenithProxy-launcher-alpine-${launcher_arch}.zip"; \
    unzip -q /tmp/zenith-launcher.zip -d /opt/zenith; \
    echo "${launcher_sha1}  /opt/zenith/launch" | sha1sum -c -; \
    chmod 0755 /opt/zenith/launch; \
    rm -f /tmp/zenith-launcher.zip

# Pre-bake the proxy jar instead of downloading it on first container start.
# The launcher discovers it at <workdir>/launcher/ZenithProxy.jar.
RUN set -eux; \
    mkdir -p /opt/zenith/launcher; \
    curl -fsSL --retry 3 -o /opt/zenith/launcher/ZenithProxy.jar \
        "https://github.com/rfresh2/ZenithProxy/releases/download/${ZENITH_VERSION}%2Bjava.${ZENITH_MC_VERSION}/ZenithProxy.jar"; \
    if [ -n "$ZENITH_JAR_SHA256" ]; then \
        echo "${ZENITH_JAR_SHA256}  /opt/zenith/launcher/ZenithProxy.jar" | sha256sum -c -; \
    fi

# launch_config.json is what makes the baked jar authoritative: the launcher
# skips its download/update check when the local version matches.
COPY docker/launch_config.json /tmp/launch_config.json
RUN sed -e "s/@ZENITH_VERSION@/${ZENITH_VERSION}/g" \
        -e "s/@ZENITH_MC_VERSION@/${ZENITH_MC_VERSION}/g" \
        /tmp/launch_config.json > /opt/zenith/launch_config.json \
 && rm -f /tmp/launch_config.json

COPY --from=plugin-build /out/ZenithProxyExternalAuth.jar /opt/zenith/plugins/ZenithProxyExternalAuth.jar
COPY docker/entrypoint.sh /usr/local/bin/zenith-entrypoint
COPY docker/NOTICE /opt/zenith/NOTICE
COPY LICENSE /opt/zenith/LICENSE

RUN chmod 0755 /usr/local/bin/zenith-entrypoint \
 && chmod 0644 /opt/zenith/NOTICE /opt/zenith/LICENSE \
 && mkdir -p /opt/ZenithProxy

WORKDIR /opt/ZenithProxy
VOLUME ["/opt/ZenithProxy"]
EXPOSE 25565

# Force the plugin-capable channel. ZENITH_MC_VERSION is what `--unattended`
# uses when it has to create config.json; launch_config.json is already pinned.
ENV ZENITH_PLATFORM=java \
    ZENITH_MC_VERSION=${ZENITH_MC_VERSION} \
    ZP_BUNDLED_MC_VERSION=${ZENITH_MC_VERSION}

ENTRYPOINT ["/usr/local/bin/zenith-entrypoint"]
# --env-config turns ZENITH_CONFIG_client_server_address etc. into config.json
# updates on every start; see docs/docker.md.
CMD ["--unattended", "--env-config"]
