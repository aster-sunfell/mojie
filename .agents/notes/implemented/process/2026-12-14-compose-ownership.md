# 部署演练复用生产 Compose

Status: implemented

## 问题

演练驱动曾独立启动网关。即使演练成功，也可能漏掉生产模板挂载、镜像或端口声明的变化。

## 决策

演练解析[网关 Compose](../../../../deploy/compose.gateway.yaml)和[应用 Compose](../../../../deploy/compose.prod.yaml)。[演练驱动](../../../../ops/mojie_ops/verification.py)提供隔离的名称、端口、密钥及存储。主机配置仍兼容显式旧参数。

## 备选方案

**手写测试网关。** 每轮参数便于调整，但会重复配置，并绕过需要验证的挂载声明。

## 影响

配置变化会立即进入演练。主机需要同时安装 Compose 资源和[运维模块](../../../../ops/README.md)。查看状态仍可离线进行。
