# 开发时在宿主机运行前后端

Status: implemented

## 问题

本地验证 Java 改动时，重建后端容器可能在编译前就因为拉取运行镜像而阻塞。

## 决策

直接启动 Spring Boot 和 Vite。[开发 Compose](../../../../deploy/compose.yaml)提供 PostgreSQL、SeaweedFS 和 Nginx。[启动脚本](../../../../scripts/start-local-backend.sh)按可用的 SDKMAN 配置选择 JDK。生产保留两个应用镜像。

## 备选方案

**本地全容器化。** 运行环境更统一，但编辑调试要依赖应用镜像，也增加 IDE 调试配置。

## 影响

前后端可以单独重启，开发者需在本地准备 Java 和 Node。版本与端口见[启动说明](../../../../README.md)。
