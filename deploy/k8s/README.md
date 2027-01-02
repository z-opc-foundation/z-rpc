# z-rpc k8s 部署资产

本目录只提供可复现的部署清单：**不代跑、不改生产集群**。镜像构建后按 lead 仓 `006_部署方案/012_镜像供给纪律.md` 导入目标节点 containerd，并经 z-ops 通道发布。

当前清单镜像 tag 为 `z-rpc:20270102-097d02deba`（以下单时的 main sha 生成）；在构建镜像后按最终 main sha 更新 tag 再导入，清单与节点 containerd 标签必须逐字一致。

## 端口（NodePort → 容器）

- `http`: `32119 -> 19090`

## 备注

- 仅部署 `z-rpc-admin` 管控面 19090；示例服务（20880/20890）不随本清单部署。
- 构建：`mvn -B install -DskipTests && mvn -B -f z-rpc-admin/pom.xml package -DskipTests`（`z-rpc-admin` 不在根 reactor 内，需单独打包）。
