# syntax=docker/dockerfile:1.10

# NOTE: This Dockerfile is intended to be invoked via the `./build` script,
# which sets ALL_JDK_STAGE / FULL_STAGE according to the target architecture.
# The defaults below are for amd64. When building arm64 directly with `docker
# build`, you MUST pass `--build-arg ALL_JDK_STAGE=all-jdk-arm64 --build-arg
# FULL_STAGE=full-arm64` (and `--platform linux/arm64`), or the produced image
# will silently mix amd64 binaries (zulu7, ibm8) into an arm64 image.
ARG LATEST_VERSION
ARG ALL_JDK_STAGE=all-jdk-amd64
ARG FULL_STAGE=full-amd64
FROM amazoncorretto:${LATEST_VERSION} AS corretto-latest

# Intermediate image used to prune cruft from JDKs and squash them all.
FROM ubuntu:resolute AS all-jdk-common
ARG LATEST_VERSION
ARG TARGETARCH

RUN <<-EOT
	set -eux
	apt-get update
	apt-get install -y sudo
	groupadd --gid 1001 non-root-group
	useradd --uid 1001 --gid non-root-group -m non-root-user
	echo "non-root-user ALL=(ALL) NOPASSWD:ALL" > /etc/sudoers.d/non-root-user
	chmod 0440 /etc/sudoers.d/non-root-user
	mkdir -p /home/non-root-user/.config
	chown -R non-root-user:non-root-group /home/non-root-user/.config
	apt-get clean
	rm -rf /var/lib/apt/lists/*
EOT

USER non-root-user
WORKDIR /home/non-root-user

RUN <<-EOT
	set -eux
	sudo apt-get update
	sudo apt-get install -y curl tar apt-transport-https ca-certificates gnupg locales jq git gh yq lsb-release lsof
	sudo locale-gen en_US.UTF-8
	sudo git config --system --add safe.directory "*"

	sudo mkdir -p /tmp/docker-install
	DOCKER_LATEST_VERSION=$(curl -s https://download.docker.com/linux/static/stable/$(uname -m)/ | grep -oP 'docker-\K([0-9]+\.[0-9]+\.[0-9]+)(?=\.tgz)' | sort -V | tail -n 1)
	sudo curl -fsSL "https://download.docker.com/linux/static/stable/$(uname -m)/docker-${DOCKER_LATEST_VERSION}.tgz" | sudo tar -xz -C /tmp/docker-install
	sudo mv /tmp/docker-install/docker/docker /usr/local/bin/
	sudo rm -rf /tmp/docker-install
	sudo mkdir -p /usr/local/lib/docker/cli-plugins
	sudo curl -fsSL "https://github.com/docker/compose/releases/latest/download/docker-compose-linux-$(uname -m)" -o /usr/local/lib/docker/cli-plugins/docker-compose
	sudo chmod +x /usr/local/lib/docker/cli-plugins/docker-compose

	sudo apt-get clean
	sudo rm -rf /var/lib/apt/lists/*
EOT

ENV LANG='en_US.UTF-8' LANGUAGE='en_US:en' LC_ALL='en_US.UTF-8'

COPY --from=amazoncorretto:8 /usr/lib/jvm/java-1.8.0-amazon-corretto /usr/lib/jvm/8
COPY --from=amazoncorretto:11 /usr/lib/jvm/java-11-amazon-corretto /usr/lib/jvm/11
COPY --from=amazoncorretto:17 /usr/lib/jvm/java-17-amazon-corretto /usr/lib/jvm/17
COPY --from=amazoncorretto:21 /usr/lib/jvm/java-21-amazon-corretto /usr/lib/jvm/21
COPY --from=amazoncorretto:25 /usr/lib/jvm/java-25-amazon-corretto /usr/lib/jvm/25
COPY --from=corretto-latest /usr/lib/jvm/java-${LATEST_VERSION}-amazon-corretto /usr/lib/jvm/${LATEST_VERSION}
# Java 28 TODO: remove following line after GA
COPY --from=openjdk:28-ea-jdk-bookworm /usr/local/openjdk-28 /usr/lib/jvm/28

COPY --from=azul/zulu-openjdk:8 /usr/lib/jvm/zulu8 /usr/lib/jvm/zulu8
COPY --from=azul/zulu-openjdk:11 /usr/lib/jvm/zulu11 /usr/lib/jvm/zulu11

COPY --from=ibm-semeru-runtimes:open-8-jdk-resolute /opt/java/openjdk /usr/lib/jvm/semeru8
COPY --from=ibm-semeru-runtimes:open-11-jdk-resolute /opt/java/openjdk /usr/lib/jvm/semeru11
COPY --from=ibm-semeru-runtimes:open-17-jdk-resolute /opt/java/openjdk /usr/lib/jvm/semeru17

COPY --from=ghcr.io/graalvm/native-image-community:17-ol9 /usr/lib64/graalvm/graalvm-community-java17 /usr/lib/jvm/graalvm17
COPY --from=ghcr.io/graalvm/native-image-community:21-ol9 /usr/lib64/graalvm/graalvm-community-java21 /usr/lib/jvm/graalvm21
COPY --from=ghcr.io/graalvm/native-image-community:25-ol10 /usr/lib64/graalvm/graalvm-community-java25 /usr/lib/jvm/graalvm25

# See:
# 1. Oracle docimention about script friendly download: https://docs.oracle.com/en-us/iaas/jms/doc/script-friendly-download.html
# 2. DataDog and Oracle Partnership: https://datadoghq.atlassian.net/wiki/spaces/APMINT/pages/2710931486/Oracle+Partner+Network
# Note:
# 1. Token can be created here: https://cloud.oracle.com/?tenant=ddsbxplayground&domain=datadog&region=us-ashburn-1
# 2. Once created, token should be added to GitHub protected environment by repository administrator.
RUN --mount=type=secret,id=oracle_java8_token,uid=1001,gid=1001,mode=0400 <<-EOT
	# No -x: tracing would print the token, and only GitHub masks it in logs.
	set -eu
	case "${TARGETARCH}" in
		amd64) ORACLE_JAVA8_PACKAGE="jdk-8-linux-x64_bin.tar.gz" ;;
		arm64) ORACLE_JAVA8_PACKAGE="jdk-8-linux-aarch64_bin.tar.gz" ;;
		*) echo "Unsupported TARGETARCH for Oracle Java 8: ${TARGETARCH}" >&2; exit 1 ;;
	esac
	sudo mkdir -p /usr/lib/jvm/oracle8
	ORACLE_JAVA8_TOKEN="$(cat /run/secrets/oracle_java8_token)"
	sudo curl -L --fail -H "token:${ORACLE_JAVA8_TOKEN}" "https://java.oraclecloud.com/java/8/latest/${ORACLE_JAVA8_PACKAGE}" | sudo tar -xvzf - -C /usr/lib/jvm/oracle8 --strip-components 1
	unset ORACLE_JAVA8_TOKEN
EOT

# Remove cruft from JDKs that is not used in the build process.
RUN <<-EOT
	sudo rm -rf \
		/usr/lib/jvm/*/lib/src.zip \
		/usr/lib/jvm/*/demo \
		/usr/lib/jvm/*/sample \
		/usr/lib/jvm/graalvm*/lib/installer
EOT

FROM all-jdk-common AS all-jdk-arm64

FROM --platform=linux/amd64 azul/zulu-openjdk:7 AS zulu7-amd64
FROM --platform=linux/amd64 ibmjava:8-sdk AS ibm8-amd64
FROM all-jdk-common AS all-jdk-amd64
COPY --from=zulu7-amd64 /usr/lib/jvm/zulu7 /usr/lib/jvm/7
COPY --from=ibm8-amd64 /opt/ibm/java /usr/lib/jvm/ibm8

RUN <<-EOT
	sudo rm -rf \
		/usr/lib/jvm/*/lib/src.zip \
		/usr/lib/jvm/*/demo \
		/usr/lib/jvm/*/sample
EOT

FROM ${ALL_JDK_STAGE} AS all-jdk

FROM scratch AS default-jdk
ARG LATEST_VERSION

COPY --from=all-jdk /usr/lib/jvm/8 /usr/lib/jvm/8
COPY --from=all-jdk /usr/lib/jvm/11 /usr/lib/jvm/11
COPY --from=all-jdk /usr/lib/jvm/17 /usr/lib/jvm/17
COPY --from=all-jdk /usr/lib/jvm/21 /usr/lib/jvm/21
COPY --from=all-jdk /usr/lib/jvm/25 /usr/lib/jvm/25
COPY --from=all-jdk /usr/lib/jvm/${LATEST_VERSION} /usr/lib/jvm/${LATEST_VERSION}
# Java 28 TODO: remove following line after GA
COPY --from=all-jdk /usr/lib/jvm/28 /usr/lib/jvm/28

# Base image with minimum requirements to build the project.
# Based on the latest Ubuntu LTS image.
FROM ubuntu:resolute AS base
ARG LATEST_VERSION
ARG DATADOG_CI_VERSION=5.17.0
ARG TARGETARCH
ENV LATEST_VERSION=${LATEST_VERSION}

# https://docs.github.com/en/packages/learn-github-packages/connecting-a-repository-to-a-package
LABEL org.opencontainers.image.source=https://github.com/DataDog/dd-trace-java-docker-build

RUN <<-EOT
	set -eux
	apt-get update
	apt-get install -y sudo
	groupadd --gid 1001 non-root-group
	useradd --uid 1001 --gid non-root-group -m non-root-user
	echo "non-root-user ALL=(ALL) NOPASSWD:ALL" > /etc/sudoers.d/non-root-user
	chmod 0440 /etc/sudoers.d/non-root-user
	mkdir -p /home/non-root-user/.config
	chown -R non-root-user:non-root-group /home/non-root-user/.config
	apt-get clean
	rm -rf /var/lib/apt/lists/*
EOT

USER non-root-user
WORKDIR /home/non-root-user

RUN <<-EOT
	set -eux
	sudo apt-get update
	sudo apt-get install -y curl tar apt-transport-https ca-certificates gnupg socat less debian-goodies autossh ca-certificates-java python3-pip locales jq git gh yq lsb-release lsof unzip parallel xsltproc
	sudo locale-gen en_US.UTF-8
	sudo git config --system --add safe.directory "*"
	
	sudo mkdir -p /tmp/docker-install
	DOCKER_LATEST_VERSION=$(curl -s https://download.docker.com/linux/static/stable/$(uname -m)/ | grep -oP 'docker-\K([0-9]+\.[0-9]+\.[0-9]+)(?=\.tgz)' | sort -V | tail -n 1)
	sudo curl -fsSL "https://download.docker.com/linux/static/stable/$(uname -m)/docker-${DOCKER_LATEST_VERSION}.tgz" | sudo tar -xz -C /tmp/docker-install
	sudo mv /tmp/docker-install/docker/docker /usr/local/bin/
	sudo rm -rf /tmp/docker-install
	sudo mkdir -p /usr/local/lib/docker/cli-plugins
	sudo curl -fsSL "https://github.com/docker/compose/releases/latest/download/docker-compose-linux-$(uname -m)" -o /usr/local/lib/docker/cli-plugins/docker-compose
	sudo chmod +x /usr/local/lib/docker/cli-plugins/docker-compose
	
	sudo apt-get clean
	sudo rm -rf /var/lib/apt/lists/*
EOT

ENV LANG='en_US.UTF-8' LANGUAGE='en_US:en' LC_ALL='en_US.UTF-8'

COPY --from=default-jdk /usr/lib/jvm /usr/lib/jvm

# Corretto's truststore symlinks point outside the copied JDK directories.
COPY --from=corretto-latest /etc/pki/ca-trust/extracted/java/cacerts /etc/pki/java/cacerts

# Install the following tools
# - awscli: AWS CLI
# - datadog-ci: Datadog CI tool
# - vault: tool for managing secrets: https://datadoghq.atlassian.net/wiki/spaces/RUNTIME/pages/2701559033/Vault
RUN <<-EOT
	set -eux
	sudo apt-get update
	sudo pip3 install --break-system-packages awscli
	sudo pip3 cache purge

	case "${TARGETARCH}" in
		amd64)
			DATADOG_CI_ARCH="x64"
			VAULT_ARCH="amd64"
			;;
		arm64)
			DATADOG_CI_ARCH="arm64"
			VAULT_ARCH="arm64"
			;;
		*) echo "Unsupported TARGETARCH for tooling: ${TARGETARCH}" >&2; exit 1 ;;
	esac

	# datadog-ci
	sudo curl -L --fail "https://github.com/DataDog/datadog-ci/releases/download/v${DATADOG_CI_VERSION}/datadog-ci_linux-${DATADOG_CI_ARCH}" --output "/usr/local/bin/datadog-ci"
	sudo chmod +x /usr/local/bin/datadog-ci

	# vault installation inspired by https://github.com/DataDog/datadog-agent-buildimages/blob/main/agent-deploy/Dockerfile
	VAULT_VERSION=1.20.4
	case "${VAULT_VERSION}:${VAULT_ARCH}" in
		1.20.4:amd64) VAULT_SHA256=fc5fb5d01d192f1216b139fb5c6af17e3af742aaeffc289fd861920ec55f2c9c ;;
		1.20.4:arm64) VAULT_SHA256=d1e9548efd89e772b6be9dc37914579cabd86362779b7239d2d769cfb601d835 ;;
		*) echo "Unsupported Vault version or architecture: ${VAULT_VERSION}/${VAULT_ARCH}" >&2; exit 1 ;;
	esac
	curl -fsSL "https://releases.hashicorp.com/vault/${VAULT_VERSION}/vault_${VAULT_VERSION}_linux_${VAULT_ARCH}.zip" -o vault.zip
	echo "${VAULT_SHA256}  vault.zip" | sha256sum -c -
	unzip vault.zip
	sudo mv vault /usr/local/bin/vault
	chmod +x /usr/local/bin/vault
	rm vault.zip

	sudo apt-get clean
	sudo rm -rf /var/lib/apt/lists/*
EOT

# IBM specific env variables
ENV IBM_JAVA_OPTIONS="-XX:+UseContainerSupport"

# Set some odd looking variables, since their default values are wrong and it is unclear how they are used.
ENV JAVA_DEBIAN_VERSION=unused
ENV JAVA_VERSION=unused

# Set up environment variables to point to all jvms we have.
ENV JAVA_8_HOME=/usr/lib/jvm/8
ENV JAVA_11_HOME=/usr/lib/jvm/11
ENV JAVA_17_HOME=/usr/lib/jvm/17
ENV JAVA_21_HOME=/usr/lib/jvm/21
ENV JAVA_25_HOME=/usr/lib/jvm/25
ENV JAVA_${LATEST_VERSION}_HOME=/usr/lib/jvm/${LATEST_VERSION}
# Java 28 TODO: remove following line after GA
ENV JAVA_28_HOME=/usr/lib/jvm/28

ENV JAVA_HOME=${JAVA_8_HOME}
ENV PATH=${JAVA_HOME}/bin:${PATH}

FROM base AS variant
ARG VARIANT_LOWER
ARG VARIANT_UPPER

USER non-root-user
WORKDIR /home/non-root-user

COPY --from=all-jdk /usr/lib/jvm/${VARIANT_LOWER} /usr/lib/jvm/${VARIANT_LOWER}
ENV JAVA_${VARIANT_UPPER}_HOME=/usr/lib/jvm/${VARIANT_LOWER}
ENV JAVA_${VARIANT_LOWER}_HOME=/usr/lib/jvm/${VARIANT_LOWER}

# Full image for debugging, contains all JDKs.
FROM base AS full-common

USER non-root-user
WORKDIR /home/non-root-user

COPY --from=all-jdk /usr/lib/jvm/zulu8 /usr/lib/jvm/zulu8
COPY --from=all-jdk /usr/lib/jvm/zulu11 /usr/lib/jvm/zulu11
COPY --from=all-jdk /usr/lib/jvm/oracle8 /usr/lib/jvm/oracle8
COPY --from=all-jdk /usr/lib/jvm/semeru8 /usr/lib/jvm/semeru8
COPY --from=all-jdk /usr/lib/jvm/semeru11 /usr/lib/jvm/semeru11
COPY --from=all-jdk /usr/lib/jvm/semeru17 /usr/lib/jvm/semeru17
COPY --from=all-jdk /usr/lib/jvm/graalvm17 /usr/lib/jvm/graalvm17
COPY --from=all-jdk /usr/lib/jvm/graalvm21 /usr/lib/jvm/graalvm21
COPY --from=all-jdk /usr/lib/jvm/graalvm25 /usr/lib/jvm/graalvm25

ENV JAVA_ZULU8_HOME=/usr/lib/jvm/zulu8
ENV JAVA_ZULU11_HOME=/usr/lib/jvm/zulu11

ENV JAVA_ORACLE8_HOME=/usr/lib/jvm/oracle8

# Temporarily set these aliases for backwards compatibility.
ENV JAVA_IBM11_HOME=/usr/lib/jvm/semeru11
ENV JAVA_IBM17_HOME=/usr/lib/jvm/semeru17

ENV JAVA_SEMERU8_HOME=/usr/lib/jvm/semeru8
ENV JAVA_SEMERU11_HOME=/usr/lib/jvm/semeru11
ENV JAVA_SEMERU17_HOME=/usr/lib/jvm/semeru17

ENV JAVA_GRAALVM17_HOME=/usr/lib/jvm/graalvm17
ENV JAVA_GRAALVM21_HOME=/usr/lib/jvm/graalvm21
ENV JAVA_GRAALVM25_HOME=/usr/lib/jvm/graalvm25

FROM full-common AS full-arm64

FROM full-common AS full-amd64

COPY --from=all-jdk /usr/lib/jvm/7 /usr/lib/jvm/7
COPY --from=all-jdk /usr/lib/jvm/ibm8 /usr/lib/jvm/ibm8

ENV JAVA_7_HOME=/usr/lib/jvm/7
ENV JAVA_ZULU7_HOME=/usr/lib/jvm/7
ENV JAVA_IBM8_HOME=/usr/lib/jvm/ibm8

FROM ${FULL_STAGE} AS full
