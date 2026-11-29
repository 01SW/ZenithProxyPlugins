#!/bin/sh
# Entrypoint for the bundled ZenithProxy image.
#
# The image keeps its immutable payload in /opt/zenith. /opt/ZenithProxy is the
# mutable runtime directory and is normally a named volume or a bind mount, so
# the first start (and any start with an empty directory) has to seed it.
set -eu

ZP_HOME="${ZP_HOME:-/opt/ZenithProxy}"
ZP_BOOTSTRAP="${ZP_BOOTSTRAP:-/opt/zenith}"

log() {
    printf '[zenith-entrypoint] %s\n' "$*" >&2
}

# Plugins are only supported on the java release channel, whatever the caller
# put in the environment.
if [ "${ZENITH_PLATFORM:-java}" != "java" ]; then
    log "WARNING: ZENITH_PLATFORM=${ZENITH_PLATFORM} requested; this image only supports java (plugins), forcing java"
fi
export ZENITH_PLATFORM=java

if [ -n "${ZENITH_MC_VERSION:-}" ] \
    && [ -n "${ZP_BUNDLED_MC_VERSION:-}" ] \
    && [ "$ZENITH_MC_VERSION" != "$ZP_BUNDLED_MC_VERSION" ]; then
    log "WARNING: ZENITH_MC_VERSION=${ZENITH_MC_VERSION} differs from the bundled ${ZP_BUNDLED_MC_VERSION}; the bundled plugin declares mcVersions=${ZP_BUNDLED_MC_VERSION} and may be skipped"
fi

# The official launcher's --unattended mode requires Discord credentials or an
# explicit opt-out. Default to the opt-out so a bare `docker run` works.
if [ -z "${ZENITH_DISCORD_DISABLED:-}" ] && [ -z "${ZENITH_DISCORD_TOKEN:-}" ]; then
    log "no Discord credentials supplied; setting ZENITH_DISCORD_DISABLED=true"
    export ZENITH_DISCORD_DISABLED=true
fi

# Friendly aliases for the target-server settings. They let `docker run --env-file`
# use MC_SERVER_* directly; an explicit ZENITH_CONFIG_* value always wins.
if [ -z "${ZENITH_CONFIG_client_server_address:-}" ] && [ -n "${MC_SERVER_ADDRESS:-}" ]; then
    export ZENITH_CONFIG_client_server_address="$MC_SERVER_ADDRESS"
fi
if [ -z "${ZENITH_CONFIG_client_server_port:-}" ] && [ -n "${MC_SERVER_PORT:-}" ]; then
    export ZENITH_CONFIG_client_server_port="$MC_SERVER_PORT"
fi
if [ -z "${ZENITH_CONFIG_client_autoConnect:-}" ] && [ -n "${MC_AUTO_CONNECT:-}" ]; then
    export ZENITH_CONFIG_client_autoConnect="$MC_AUTO_CONNECT"
fi

mkdir -p "$ZP_HOME/plugins" \
    "$ZP_HOME/config/external-auth" \
    "$ZP_HOME/config/raid-support" \
    "$ZP_HOME/config/food-restock" \
    "$ZP_HOME/launcher"

# Copy a file only when the destination is missing or empty. Existing files are
# treated as user state (including launcher/proxy updates).
seed_file() {
    src=$1
    dst=$2
    mode=$3
    if [ ! -s "$dst" ]; then
        log "restoring $(basename "$dst") from the image"
        cp "$src" "$dst"
        chmod "$mode" "$dst"
    fi
}

if [ ! -x "$ZP_HOME/launch" ]; then
    log "restoring launch from the image"
    cp "$ZP_BOOTSTRAP/launch" "$ZP_HOME/launch"
    chmod 0755 "$ZP_HOME/launch"
fi
seed_file "$ZP_BOOTSTRAP/launcher/ZenithProxy.jar" "$ZP_HOME/launcher/ZenithProxy.jar" 0644
seed_file "$ZP_BOOTSTRAP/launch_config.json" "$ZP_HOME/launch_config.json" 0644

# Keep the bundled plugin in sync with the image. Compare contents so a plain
# restart is a no-op, while `docker compose up` after a rebuild upgrades it.
if [ "${ZP_PLUGIN_AUTOSYNC:-true}" = "true" ]; then
    for src in "$ZP_BOOTSTRAP"/plugins/*.jar; do
        [ -f "$src" ] || continue
        base=$(basename "$src")
        dst="$ZP_HOME/plugins/$base"
        # Older images used versioned filenames. Remove those copies first:
        # two jars with the same plugin id would otherwise race for the id.
        case "$base" in
            ZenithProxyExternalAuth.jar) rm -f "$ZP_HOME/plugins/ZenithProxyExternalAuth-"*.jar 2>/dev/null || true ;;
            RaidSupport.jar)              rm -f "$ZP_HOME/plugins/RaidSupport-"*.jar 2>/dev/null || true ;;
            FoodRestock.jar)              rm -f "$ZP_HOME/plugins/FoodRestock-"*.jar 2>/dev/null || true ;;
        esac
        if ! cmp -s "$src" "$dst"; then
            log "installing bundled plugin $base"
            cp "$src" "$dst"
            chmod 0644 "$dst"
        fi
    done
fi

# Optional runtime switch for the launcher/proxy updater. The image defaults to
# pinned versions; use ZP_AUTO_UPDATE=true only if you accept upstream changes
# to the plugin API within the same MC channel.
if [ -n "${ZP_AUTO_UPDATE:-}" ]; then
    case "$ZP_AUTO_UPDATE" in
        1|true|TRUE|yes|YES|on|ON) auto_update=true ;;
        0|false|FALSE|no|NO|off|OFF) auto_update=false ;;
        *)
            log "ERROR: invalid ZP_AUTO_UPDATE='${ZP_AUTO_UPDATE}' (expected true/false)"
            exit 64
            ;;
    esac
    if [ -f "$ZP_HOME/launch_config.json" ]; then
        sed -i -E "s/(\"auto_update\"[[:space:]]*:[[:space:]]*)(true|false)/\1${auto_update}/" "$ZP_HOME/launch_config.json"
        sed -i -E "s/(\"auto_update_launcher\"[[:space:]]*:[[:space:]]*)(true|false)/\1${auto_update}/" "$ZP_HOME/launch_config.json"
        log "auto-update set to ${auto_update}"
    fi
fi

# Do not print values here; the password lives in ZP_EXT_AUTH_PASSWORD.
if [ -z "${ZP_EXT_AUTH_API_URL:-}" ] && [ -z "${ZP_EXT_AUTH_USERNAME:-}" ]; then
    log "note: ZP_EXT_AUTH_API_URL/ZP_EXT_AUTH_USERNAME are not set; the plugin will load but will not take over authentication"
fi

if [ -z "${ZP_RAID_STASH_X:-}" ] || [ -z "${ZP_FOOD_STASH_X:-}" ]; then
    log "note: ZP_RAID_STASH_*/ZP_FOOD_STASH_* not fully set; edit config/ inside $ZP_HOME or set the env vars"
fi

cd "$ZP_HOME"
exec ./launch "$@"
