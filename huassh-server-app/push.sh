#!/bin/bash

# https://cr.console.aliyun.com/cn-hangzhou/instance/credentials

# Ensure the script exits if any command fails
set -e

# Define variables for the registry and image
ALIYUN_REGISTRY="${ALIYUN_REGISTRY:-registry.cn-hangzhou.aliyuncs.com}"
NAMESPACE="${NAMESPACE:-system}"
IMAGE_NAME="${IMAGE_NAME:-huassh-server-app}"
IMAGE_TAG="${IMAGE_TAG:-1.0}"

# CI 可直接注入环境变量；本地开发从忽略目录补充缺失的账号或密码。
if [ -z "${ALIYUN_USERNAME:-}" ] || [ -z "${ALIYUN_PASSWORD:-}" ]; then
  config_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/.local-config"
  if [ -f "$config_dir/aliyun.env" ]; then
    selected_user="${ALIYUN_USERNAME:-}"
    selected_password="${ALIYUN_PASSWORD:-}"
    source "$config_dir/aliyun.env"
    ALIYUN_USERNAME="${selected_user:-${ALIYUN_USERNAME:-}}"
    ALIYUN_PASSWORD="${selected_password:-${ALIYUN_PASSWORD:-}}"
    unset selected_user selected_password
  fi
fi
: "${ALIYUN_USERNAME:?请设置 ALIYUN_USERNAME 或配置 .local-config/aliyun.env}"
: "${ALIYUN_PASSWORD:?请设置 ALIYUN_PASSWORD 或配置 .local-config/aliyun.env}"

# Login to Aliyun Docker Registry
echo "Logging into Aliyun Docker Registry..."
printf '%s' "${ALIYUN_PASSWORD}" | docker login --username="${ALIYUN_USERNAME}" --password-stdin "$ALIYUN_REGISTRY"

# Tag the Docker image
echo "Tagging the Docker image..."
docker tag ${NAMESPACE}/${IMAGE_NAME}:${IMAGE_TAG} ${ALIYUN_REGISTRY}/${NAMESPACE}/${IMAGE_NAME}:${IMAGE_TAG}

# Push the Docker image to Aliyun
echo "Pushing the Docker image to Aliyun..."
docker push ${ALIYUN_REGISTRY}/${NAMESPACE}/${IMAGE_NAME}:${IMAGE_TAG}

echo "Docker image pushed successfully! "

echo "检出地址：docker pull ${ALIYUN_REGISTRY}/${NAMESPACE}/${IMAGE_NAME}:${IMAGE_TAG}"
echo "标签设置：docker tag ${ALIYUN_REGISTRY}/${NAMESPACE}/${IMAGE_NAME}:${IMAGE_TAG} ${NAMESPACE}/${IMAGE_NAME}:${IMAGE_TAG}"

# Logout from Aliyun Docker Registry
echo "Logging out from Aliyun Docker Registry..."
docker logout $ALIYUN_REGISTRY
