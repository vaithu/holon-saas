#!/usr/bin/env bash
#
# Builds and installs the Holon Platform 12.0.0 artifacts that holon-saas depends on.
#
# holon-saas compiles against Holon 12.0.0, which is NOT published to Maven Central
# (the latest public Holon release is 6.x). The 12.0.0 sources live in the forks listed
# below, and all of them inherit from com.iyensoft:parent:2.1.0, which is also unpublished.
#
# That parent POM must be resolvable before this script can succeed. Either:
#   1. it is already in your local ~/.m2, or
#   2. it is served by a private repository configured in ~/.m2/settings.xml, or
#   3. you point MAVEN_SETTINGS at a settings.xml that declares that repository.
#
# Usage:
#   ./tools/build-holon-forks.sh            # clone + install everything
#   MAVEN_SETTINGS=/path/settings.xml ./tools/build-holon-forks.sh
#
set -euo pipefail

HOLON_VERSION="12.0.0"
WORK_DIR="${HOLON_WORK_DIR:-$HOME/.holon-forks}"
MAVEN_ARGS=(-B -ntp -DskipTests)

if [[ -n "${MAVEN_SETTINGS:-}" ]]; then
  MAVEN_ARGS+=(--settings "${MAVEN_SETTINGS}")
fi

# repo:branch pairs, in dependency order.
FORKS=(
  "holon-core:upgrade/vaadin-25.3.0-alignment"
  "holon-jpa:appmod/java-upgrade-20260330210004"
  "holon-jdbc:upgrade/vaadin-25.3.0-alignment"
  "holon-datastore-jpa:jakarta-changes"
  "holon-datastore-jdbc:Jakarta-changes"
)

ORG="${HOLON_GIT_ORG:-vaithu}"
mkdir -p "$WORK_DIR"

for entry in "${FORKS[@]}"; do
  repo="${entry%%:*}"
  branch="${entry##*:}"
  dir="$WORK_DIR/$repo"

  if [[ ! -d "$dir/.git" ]]; then
    echo "==> cloning $ORG/$repo @ $branch"
    git clone --depth 1 --branch "$branch" "https://github.com/$ORG/$repo.git" "$dir"
  else
    echo "==> reusing $dir"
  fi

  echo "==> installing $repo"
  # The documentation module needs extra plugins that are irrelevant for consumers.
  if [[ "$repo" == "holon-core" ]]; then
    (cd "$dir" && mvn "${MAVEN_ARGS[@]}" -pl '!documentation' install)
  else
    (cd "$dir" && mvn "${MAVEN_ARGS[@]}" install)
  fi
done

echo
echo "Holon $HOLON_VERSION installed. You can now build holon-saas:"
echo "  mvn -B verify"
