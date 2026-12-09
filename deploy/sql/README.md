# Pay 部署 SQL

本目录包含本地 PostgreSQL [建库脚本](init-local-databases.sql)，以及 9 个 Pay 应用在 [PostgreSQL](postgresql/) 上的独立空 schema 初始化脚本。文件名与部署应用名一致。

常规部署由 Flyway 根据应用的 `spring.flyway.locations` 初始化 schema。需要离线验证或手动建表时，可对单独的空 schema 执行对应脚本。脚本按 Flyway 版本顺序包含应用及其 Framework、Modules 依赖的迁移，执行时不写入 Flyway 历史。生成器只导出 PostgreSQL，并把组件迁移中的 `${taskTablePrefix}`、`${sequenceTablePrefix}` 按 `spring.flyway.placeholders` 的默认值 `loadup_` 展开。

修改初始迁移后，从 Pay 仓库根目录重新生成和校验。生成器默认读取同级 Framework 和 Modules checkout，也可以用 `--framework`、`--modules` 指定对应路径。每个迁移段附有源路径和 SHA-256。

```bash
python3 scripts/export_deploy_sql.py
python3 scripts/export_deploy_sql.py --check
```

## 沙箱基础数据

Flyway 初始化完成后，可恢复支付宝沙箱的商户、合约、额度策略、渠道路由和 Admin 登录。 [清库初始化](sandbox/README.md)
